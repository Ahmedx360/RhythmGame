package com.ahmedx360.rhythmgame

import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MultiplayerClientTest {
    @Test
    fun messagesUseTheRenderWebSocketAndLeaveIsSentOnDisconnect() {
        val received = CopyOnWriteArrayList<String>()
        val leaveReceived = CountDownLatch(1)
        val remote = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                received += text
                if (runCatching { JSONObject(text).optString("type") }.getOrNull() == "leave_room") {
                    leaveReceived.countDown()
                }
            }
        }

        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(remote))
            server.start()
            val endpoint = server.url("/v1/ws").toString()
                .replaceFirst("http://", "ws://")
                .replaceFirst("https://", "wss://")
            val connected = CountDownLatch(1)
            val client = MultiplayerClient(object : MultiplayerClient.Listener {
                override fun onConnected() = connected.countDown()
                override fun onMessage(message: JSONObject) = Unit
                override fun onDisconnected(reason: String) = Unit
            }, endpoint)

            client.connect(
                JSONObject()
                    .put("type", "create_room")
                    .put("player_id", "a89d6ad0-a24e-4fc4-8da8-d1f5efc7b38c")
                    .put("player_name", "Host")
            )
            assertTrue(connected.await(5, TimeUnit.SECONDS))
            assertTrue(client.send(JSONObject().put("type", "ready").put("ready", true)))
            assertTrue(client.send(JSONObject().put("type", "start_battle")))
            client.disconnect()
            assertFalse(client.send(JSONObject().put("type", "ready")))
            assertTrue(leaveReceived.await(5, TimeUnit.SECONDS))

            val types = received.map { JSONObject(it).getString("type") }
            assertEquals(listOf("create_room", "ready", "start_battle", "leave_room"), types)
        }
    }
}
