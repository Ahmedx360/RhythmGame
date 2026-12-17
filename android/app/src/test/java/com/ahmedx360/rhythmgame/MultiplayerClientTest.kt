package com.ahmedx360.rhythmgame

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MultiplayerClientTest {
    @Test
    fun messagesArriveInOrderAndLeaveIsSentOnDisconnect() {
        ServerSocket(0).use { server ->
            val connected = CountDownLatch(1)
            val client = MultiplayerClient(object : MultiplayerClient.Listener {
                override fun onConnected() = connected.countDown()
                override fun onMessage(message: JSONObject) = Unit
                override fun onDisconnected(reason: String) = Unit
            })
            client.connect("127.0.0.1", server.localPort, JSONObject().put("type", "create_room"))
            server.soTimeout = 5_000
            server.accept().use { peer ->
                peer.soTimeout = 5_000
                assertTrue(connected.await(5, TimeUnit.SECONDS))
                assertTrue(client.send(JSONObject().put("type", "ready")))
                assertTrue(client.send(JSONObject().put("type", "start_battle")))
                client.disconnect()
                assertFalse(client.send(JSONObject().put("type", "ready")))

                val types = peer.getInputStream().bufferedReader().readLines()
                    .map { JSONObject(it).getString("type") }
                assertEquals(listOf("create_room", "ready", "start_battle", "leave_room"), types)
            }
        }
    }
}
