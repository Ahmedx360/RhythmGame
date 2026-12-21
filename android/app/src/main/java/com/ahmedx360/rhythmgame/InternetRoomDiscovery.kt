package com.ahmedx360.rhythmgame

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class OnlineRoom(
    val roomCode: String,
    val hostName: String,
    val playerCount: Int,
    val maxPlayers: Int,
    val phase: String,
    val songTitle: String,
    val difficulty: String
) {
    val canJoin: Boolean
        get() = phase == "lobby" && playerCount < maxPlayers
}

/** Lists rooms created and coordinated entirely by the Render multiplayer service. */
object InternetRoomDiscovery {
    const val DIRECTORY_URL = "https://rhythmgame-matchmaking.onrender.com"

    fun scan(): List<OnlineRoom> {
        val connection = (URL(DIRECTORY_URL.trimEnd('/') + "/v1/rooms")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Render room service returned HTTP " + connection.responseCode)
            }
            val payload = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(payload)
            val rooms = root.optJSONArray("rooms") ?: return emptyList()
            return (0 until rooms.length()).mapNotNull { index ->
                val item = rooms.optJSONObject(index) ?: return@mapNotNull null
                val code = item.optString("room_code")
                if (!code.matches(Regex("[0-9]{6}"))) return@mapNotNull null
                OnlineRoom(
                    roomCode = code,
                    hostName = item.optString("host_name", "HOST"),
                    playerCount = item.optInt("player_count").coerceAtLeast(0),
                    maxPlayers = item.optInt("max_players", 8).coerceIn(1, 8),
                    phase = item.optString("phase", "lobby"),
                    songTitle = item.optString("song_title"),
                    difficulty = item.optString("difficulty", "NORMAL")
                )
            }.sortedWith(compareBy<OnlineRoom> { !it.canJoin }.thenBy { it.hostName.lowercase() })
        } finally {
            connection.disconnect()
        }
    }
}
