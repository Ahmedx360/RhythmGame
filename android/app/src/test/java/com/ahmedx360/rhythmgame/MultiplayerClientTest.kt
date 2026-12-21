package com.ahmedx360.rhythmgame

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test


class MultiplayerClientTest {
    private val listener = object : MultiplayerClient.Listener {
        override fun onConnected() = Unit
        override fun onMessage(message: JSONObject) = Unit
        override fun onDisconnected(reason: String) = Unit
    }

    @Test
    fun defaultTransportUsesSecureRenderWebSocket() {
        assertEquals(
            "wss://rhythmgame-matchmaking.onrender.com/v1/ws",
            MultiplayerClient.ENDPOINT
        )
        assertFalse(MultiplayerClient.ENDPOINT.startsWith("ws://"))
    }

    @Test
    fun disconnectedClientRejectsMessagesAndCanBeClosed() {
        val client = MultiplayerClient(listener)
        assertFalse(client.isConnected)
        assertFalse(client.send(JSONObject().put("type", "ready")))
        client.disconnect()
        assertFalse(client.isConnected)
        assertFalse(client.send(JSONObject().put("type", "ready")))
    }
}
