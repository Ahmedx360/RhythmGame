package com.ahmedx360.rhythmgame

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class GameRunSummary(
    val score: Int,
    val accuracy: Double,
    val maxCombo: Int,
    val hits: Int,
    val misses: Int
) {
    val grade: String
        get() = when {
            accuracy >= 99.5 -> "S"
            accuracy >= 95.0 -> "A"
            accuracy >= 90.0 -> "B"
            accuracy >= 80.0 -> "C"
            else -> "D"
        }
}

data class LeaderboardEntry(
    val songTitle: String,
    val playerName: String,
    val score: Int,
    val accuracy: Double,
    val maxCombo: Int,
    val grade: String,
    val timestamp: Long
)

/** Pure ranking and JSON helpers so leaderboard behavior can be unit-tested. */
object LeaderboardRanking {
    const val MAX_PER_SONG = 10
    const val MAX_GLOBAL = 50

    private fun normalize(value: String): String =
        value.trim().lowercase(Locale.ROOT)

    private val comparator =
        compareByDescending<LeaderboardEntry> { it.score }
            .thenByDescending { it.accuracy }
            .thenByDescending { it.maxCombo }
            .thenBy { it.timestamp }

    fun ordered(entries: List<LeaderboardEntry>): List<LeaderboardEntry> =
        entries.sortedWith(comparator)

    /** Keep each player's best run for a song, then retain that song's top ten. */
    fun upsert(
        entries: List<LeaderboardEntry>,
        candidate: LeaderboardEntry
    ): List<LeaderboardEntry> {
        val songKey = normalize(candidate.songTitle)
        val playerKey = normalize(candidate.playerName)
        val existingPersonalBest = entries.firstOrNull {
            normalize(it.songTitle) == songKey && normalize(it.playerName) == playerKey
        }

        if (existingPersonalBest != null) {
            val isBetter = comparator.compare(candidate, existingPersonalBest) < 0
            if (!isBetter) return entries
        }

        val withoutOldBest = entries.filterNot {
            normalize(it.songTitle) == songKey && normalize(it.playerName) == playerKey
        }
        val sameSong = ordered(withoutOldBest.filter {
            normalize(it.songTitle) == songKey
        } + candidate).take(MAX_PER_SONG)
        val otherSongs = withoutOldBest.filter {
            normalize(it.songTitle) != songKey
        }
        return ordered(otherSongs + sameSong)
    }

    fun top(
        entries: List<LeaderboardEntry>,
        songTitle: String? = null,
        limit: Int = if (songTitle.isNullOrBlank()) MAX_GLOBAL else MAX_PER_SONG
    ): List<LeaderboardEntry> {
        val filtered = if (songTitle.isNullOrBlank()) {
            entries
        } else {
            entries.filter { normalize(it.songTitle) == normalize(songTitle) }
        }
        return ordered(filtered).take(limit.coerceAtLeast(0))
    }

    fun rank(
        entries: List<LeaderboardEntry>,
        candidate: LeaderboardEntry
    ): Int? {
        val top = top(entries, candidate.songTitle, MAX_PER_SONG)
        return top.indexOfFirst {
            normalize(it.playerName) == normalize(candidate.playerName)
        }.takeIf { it >= 0 }?.plus(1)
    }

    fun encode(entries: List<LeaderboardEntry>): String {
        val array = JSONArray()
        ordered(entries).forEach { entry ->
            array.put(
                JSONObject()
                    .put("songTitle", entry.songTitle)
                    .put("playerName", entry.playerName)
                    .put("score", entry.score)
                    .put("accuracy", entry.accuracy)
                    .put("maxCombo", entry.maxCombo)
                    .put("grade", entry.grade)
                    .put("timestamp", entry.timestamp)
            )
        }
        return array.toString()
    }

    fun decode(raw: String?): List<LeaderboardEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val song = item.optString("songTitle", "").trim()
                    val player = item.optString("playerName", "").trim()
                    if (song.isBlank() || player.isBlank()) continue
                    add(
                        LeaderboardEntry(
                            songTitle = song,
                            playerName = player,
                            score = item.optInt("score", 0).coerceAtLeast(0),
                            accuracy = item.optDouble("accuracy", 0.0)
                                .coerceIn(0.0, 100.0),
                            maxCombo = item.optInt("maxCombo", 0).coerceAtLeast(0),
                            grade = item.optString("grade", "D"),
                            timestamp = item.optLong("timestamp", 0L).coerceAtLeast(0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/** Device-only score storage. No network calls or account are involved. */
class OfflineLeaderboard(context: Context) {
    companion object {
        private const val PREFS = "rhythmgame_offline_records"
        private const val RECORDS = "score_records"
        private const val PLAYER = "player_name"
        private const val DEFAULT_PLAYER = "PLAYER"
    }

    private val preferences: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun playerName(): String =
        preferences.getString(PLAYER, DEFAULT_PLAYER) ?: DEFAULT_PLAYER

    fun setPlayerName(value: String) {
        val cleaned = value.trim().replace(Regex("\\s+"), " ").take(16)
        preferences.edit()
            .putString(PLAYER, cleaned.ifBlank { DEFAULT_PLAYER })
            .apply()
    }

    fun entries(): List<LeaderboardEntry> =
        LeaderboardRanking.decode(preferences.getString(RECORDS, null))

    fun recordRun(songTitle: String, summary: GameRunSummary): Pair<LeaderboardEntry, Int?> {
        val entry = LeaderboardEntry(
            songTitle = songTitle.trim().ifBlank { "Unknown Song" },
            playerName = playerName(),
            score = summary.score.coerceAtLeast(0),
            accuracy = summary.accuracy.coerceIn(0.0, 100.0),
            maxCombo = summary.maxCombo.coerceAtLeast(0),
            grade = summary.grade,
            timestamp = System.currentTimeMillis()
        )
        val updated = LeaderboardRanking.upsert(entries(), entry)
        preferences.edit()
            .putString(RECORDS, LeaderboardRanking.encode(updated))
            .apply()
        return entry to LeaderboardRanking.rank(updated, entry)
    }

    fun clearScores() {
        preferences.edit().remove(RECORDS).apply()
    }
}
