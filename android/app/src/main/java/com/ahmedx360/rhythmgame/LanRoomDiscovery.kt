package com.ahmedx360.rhythmgame

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

data class LanRoom(
    val hostAddress: String,
    val tcpPort: Int,
    val roomCode: String,
    val hostName: String,
    val playerCount: Int,
    val maxPlayers: Int,
    val phase: String,
    val songTitle: String
) {
    val canJoin: Boolean
        get() = phase == "lobby" && playerCount < maxPlayers
}

/** Finds rooms advertised by Windows hosts on the same Wi-Fi/LAN. */
object LanRoomDiscovery {
    private const val DISCOVERY_PORT = 8766
    private const val REQUEST = "RHYTHMGAME_DISCOVER_V1"
    private const val DEFAULT_TCP_PORT = 8765

    fun scan(durationMs: Long = 2_400L): List<LanRoom> {
        val found = linkedMapOf<String, LanRoom>()
        DatagramSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.broadcast = true
            socket.soTimeout = 300
            socket.bind(InetSocketAddress(0))
            val requestBytes = REQUEST.toByteArray(Charsets.UTF_8)
            val broadcast = InetAddress.getByName("255.255.255.255")
            val deadline = System.nanoTime() + durationMs * 1_000_000L
            var nextProbeAt = 0L
            val buffer = ByteArray(2048)

            while (System.nanoTime() < deadline) {
                val now = System.nanoTime()
                if (now >= nextProbeAt) {
                    runCatching {
                        socket.send(DatagramPacket(
                            requestBytes, requestBytes.size, broadcast, DISCOVERY_PORT
                        ))
                    }
                    nextProbeAt = now + 450_000_000L
                }

                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val message = JSONObject(
                        String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    )
                    if (message.optString("type") != "room_found") continue
                    val code = message.optString("room_code")
                    if (!code.matches(Regex("[0-9]{6}"))) continue
                    val room = LanRoom(
                        hostAddress = packet.address.hostAddress ?: continue,
                        tcpPort = message.optInt("tcp_port", DEFAULT_TCP_PORT).coerceIn(1, 65535),
                        roomCode = code,
                        hostName = message.optString("host_name", "HOST"),
                        playerCount = message.optInt("player_count").coerceAtLeast(0),
                        maxPlayers = message.optInt("max_players", 8).coerceAtLeast(1),
                        phase = message.optString("phase", "lobby"),
                        songTitle = message.optString("song_title")
                    )
                    found["${room.hostAddress}:${room.roomCode}"] = room
                } catch (_: SocketTimeoutException) {
                    // Keep probing until the scan window ends.
                } catch (_: Exception) {
                    // Ignore malformed packets from unrelated LAN devices.
                }
            }
        }
        return found.values.sortedWith(
            compareBy<LanRoom> { !it.canJoin }.thenBy { it.hostName.lowercase() }
        )
    }
}
