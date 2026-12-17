package com.ahmedx360.rhythmgame

import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Direct TCP connection from an Android player to the room creator's Windows PC. */
class MultiplayerClient(private val listener: Listener) {
    interface Listener {
        fun onConnected()
        fun onMessage(message: JSONObject)
        fun onDisconnected(reason: String)
    }

    private val closed = AtomicBoolean(false)

    // Android forbids socket writes on the UI thread, so every write is queued here.
    // One thread also keeps messages in the order they were sent.
    private val sender = Executors.newSingleThreadExecutor { task ->
        Thread(task, "RhythmGame-Multiplayer-Send").apply { isDaemon = true }
    }

    @Volatile private var socket: Socket? = null
    @Volatile private var writer: BufferedWriter? = null

    val isConnected: Boolean
        get() = !closed.get() && socket?.isConnected == true && socket?.isClosed == false

    fun connect(host: String, port: Int, initialMessage: JSONObject) {
        Thread({
            try {
                val connection = Socket()
                socket = connection
                connection.tcpNoDelay = true
                connection.keepAlive = true
                connection.connect(InetSocketAddress(host.trim(), port), 7_000)
                val input = BufferedReader(InputStreamReader(connection.getInputStream(), Charsets.UTF_8))
                writer = BufferedWriter(OutputStreamWriter(connection.getOutputStream(), Charsets.UTF_8))
                send(initialMessage)
                listener.onConnected()
                while (!closed.get()) {
                    val line = input.readLine() ?: break
                    if (line.length > 1_048_576) {
                        throw IllegalStateException("The room sent an oversized message.")
                    }
                    val message = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    listener.onMessage(message)
                }
                if (!closed.get()) listener.onDisconnected("The room connection was closed.")
            } catch (error: Exception) {
                if (!closed.get()) listener.onDisconnected(error.message ?: "Could not connect to the room.")
            } finally {
                disconnect()
            }
        }, "RhythmGame-Multiplayer").apply { isDaemon = true }.start()
    }

    /** Queues [message]. Returns false when there is no open connection. */
    fun send(message: JSONObject): Boolean {
        val target = writer ?: return false
        if (closed.get()) return false
        val line = message.toString()
        return try {
            sender.execute {
                try {
                    target.write(line)
                    target.newLine()
                    target.flush()
                } catch (_: Exception) {
                    // Closing the socket makes the read loop report the disconnect.
                    runCatching { socket?.close() }
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    fun disconnect() {
        if (!closed.compareAndSet(false, true)) return
        val target = writer
        if (target == null) {
            runCatching { socket?.close() }
        } else {
            sender.execute {
                runCatching {
                    target.write(JSONObject().put("type", "leave_room").toString())
                    target.newLine()
                    target.flush()
                }
                runCatching { socket?.close() }
            }
        }
        sender.shutdown()
    }
}
