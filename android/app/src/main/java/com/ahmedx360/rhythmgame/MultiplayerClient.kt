package com.ahmedx360.rhythmgame

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Secure WebSocket client for the Render-hosted multiplayer service. No LAN/TCP host fallback. */
class MultiplayerClient(
    private val listener: Listener,
    private val endpoint: String = ENDPOINT
) {
    interface Listener {
        fun onConnected()
        fun onMessage(message: JSONObject)
        fun onDisconnected(reason: String)
    }

    companion object {
        const val ENDPOINT = "wss://rhythmgame-matchmaking.onrender.com/v1/ws"
        private const val MAX_MESSAGE_CHARS = 1_048_576
    }

    private val closed = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var heartbeat: ScheduledExecutorService? = null

    val isConnected: Boolean
        get() = connected.get() && !closed.get()

    fun connect(initialMessage: JSONObject) {
        if (closed.get()) return
        val request = Request.Builder()
            .url(endpoint)
            .header("Origin", "https://rhythmgame.app")
            .build()

        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed.get()) {
                    webSocket.close(1000, "Client closed")
                    return
                }
                socket = webSocket
                if (!webSocket.send(initialMessage.toString())) {
                    failConnection("Could not send the room request to Render.")
                    return
                }
                connected.set(true)
                startHeartbeat()
                listener.onConnected()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > MAX_MESSAGE_CHARS) {
                    failConnection("The multiplayer service sent an oversized message.")
                    return
                }
                val parsed = runCatching { JSONObject(text) }.getOrNull()
                if (parsed != null && !closed.get()) {
                    listener.onMessage(parsed)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connected.set(false)
                stopHeartbeat()
                if (!closed.get()) {
                    listener.onDisconnected(reason.ifBlank { "The Render room connection was closed." })
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connected.set(false)
                stopHeartbeat()
                if (!closed.get()) {
                    val detail = t.message?.takeIf { it.isNotBlank() }
                        ?: response?.message
                        ?: "Could not connect to the Render multiplayer service."
                    listener.onDisconnected(detail)
                }
            }
        })
    }

    /** Queues [message] on the WebSocket. Returns false when the room is disconnected. */
    fun send(message: JSONObject): Boolean {
        val target = socket ?: return false
        if (!isConnected) return false
        return target.send(message.toString())
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        heartbeat = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "RhythmGame-Render-Heartbeat").apply { isDaemon = true }
        }.also { scheduler ->
            scheduler.scheduleAtFixedRate(
                { send(JSONObject().put("type", "ping")) },
                20,
                20,
                TimeUnit.SECONDS
            )
        }
    }

    private fun stopHeartbeat() {
        heartbeat?.shutdownNow()
        heartbeat = null
    }

    private fun failConnection(reason: String) {
        connected.set(false)
        stopHeartbeat()
        socket?.cancel()
        if (!closed.get()) listener.onDisconnected(reason)
    }

    fun disconnect() {
        if (!closed.compareAndSet(false, true)) return
        connected.set(false)
        stopHeartbeat()
        socket?.let { target ->
            target.send(JSONObject().put("type", "leave_room").toString())
            target.close(1000, "Player left room")
        } ?: http.dispatcher.cancelAll()
        http.connectionPool.evictAll()
    }
}
