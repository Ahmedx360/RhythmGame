package com.ahmedx360.rhythmgame

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate

data class AchievementTask(
    val id: String,
    val title: String,
    val description: String,
    val progress: Int,
    val target: Int,
    val gems: Int,
    val xp: Int,
    val claimed: Boolean
) {
    val completed: Boolean get() = progress >= target
}

data class RunRewards(val gems: Int, val xp: Int)

class LocalGameData(context: Context) {
    companion object {
        private const val PREFS = "rhythmgame_local_profile"
        private const val PLAYER = "player_name"
        private const val GEMS = "gems"
        private const val XP = "xp"
        private const val TOTAL_RUNS = "total_runs"
        private const val TOTAL_PERFECT = "total_perfect"
        private const val BEST_COMBO = "best_combo"
        private const val VOLUME = "volume"
        private const val VIBRATE = "vibrate"
        private const val EFFECTS = "effects"
        private const val HD_GRAPHICS = "hd_graphics"
        private const val SHAKE_SLASH = "shake_slash"
        private const val THEME = "theme"
        private const val CHART_BUBBLE_SPACING = "chart_bubble_spacing"
        private const val BUBBLE_SIZE = "bubble_size"
        private const val FAVORITES = "favorites"
        private const val DAILY_DATE = "daily_date"
        private const val DAILY_RUNS = "daily_runs"
        private const val DAILY_FIVE_STAR = "daily_five_star"
        private const val DAILY_X8 = "daily_x8"
        private const val DAILY_PERFECT = "daily_perfect"
        private const val MISSION_EASY = "mission_easy"
        private const val MISSION_NORMAL = "mission_normal"
        private const val MISSION_HARD = "mission_hard"
        private const val MISSION_FIVE_STAR_DIFFICULTIES = "mission_five_star_difficulties"
        private const val MISSION_X8 = "mission_x8"
        private const val MISSION_TEN_SONGS = "mission_ten_songs"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun playerName(): String = prefs.getString(PLAYER, "Player") ?: "Player"

    fun setPlayerName(value: String) {
        val clean = value.trim().replace(Regex("\\s+"), " ").take(16)
        prefs.edit().putString(PLAYER, clean.ifBlank { "Player" }).apply()
    }

    fun gems(): Int = prefs.getInt(GEMS, 0).coerceAtLeast(0)
    fun xp(): Int = prefs.getInt(XP, 0).coerceAtLeast(0)
    fun level(): Int = xp() / 1000 + 1
    fun levelProgress(): Int = xp() % 1000
    fun totalRuns(): Int = prefs.getInt(TOTAL_RUNS, 0).coerceAtLeast(0)
    fun totalPerfectRuns(): Int = prefs.getInt(TOTAL_PERFECT, 0).coerceAtLeast(0)
    fun bestCombo(): Int = prefs.getInt(BEST_COMBO, 0).coerceAtLeast(0)
    fun volume(): Int = prefs.getInt(VOLUME, 85).coerceIn(0, 100)
    fun setVolume(value: Int) = prefs.edit().putInt(VOLUME, value.coerceIn(0, 100)).apply()
    fun vibrateEnabled(): Boolean = prefs.getBoolean(VIBRATE, false)
    fun effectsEnabled(): Boolean = prefs.getBoolean(EFFECTS, true)
    fun hdGraphicsEnabled(): Boolean = prefs.getBoolean(HD_GRAPHICS, true)
    fun shakeSlashEnabled(): Boolean = prefs.getBoolean(SHAKE_SLASH, true)
    fun setVibrateEnabled(value: Boolean) = prefs.edit().putBoolean(VIBRATE, value).apply()
    fun setEffectsEnabled(value: Boolean) = prefs.edit().putBoolean(EFFECTS, value).apply()
    fun setHdGraphicsEnabled(value: Boolean) = prefs.edit().putBoolean(HD_GRAPHICS, value).apply()
    fun setShakeSlashEnabled(value: Boolean) = prefs.edit().putBoolean(SHAKE_SLASH, value).apply()

    fun chartBubbleSpacing(): Float =
        prefs.getFloat(CHART_BUBBLE_SPACING, 2.0f).coerceIn(1.00f, 3.00f)

    fun setChartBubbleSpacing(value: Float) {
        prefs.edit().putFloat(CHART_BUBBLE_SPACING, value.coerceIn(1.00f, 3.00f)).apply()
    }

    fun bubbleSize(): Float = prefs.getFloat(BUBBLE_SIZE, 1.00f).coerceIn(0.50f, 1.00f)

    fun setBubbleSize(value: Float) {
        prefs.edit().putFloat(BUBBLE_SIZE, value.coerceIn(0.50f, 1.00f)).apply()
    }

    fun theme(): GameTheme = GameTheme.fromName(prefs.getString(THEME, GameTheme.GALAXY.name))
    fun setTheme(value: GameTheme) = prefs.edit().putString(THEME, value.name).apply()

    fun favorites(): Set<String> = prefs.getStringSet(FAVORITES, emptySet())?.toSet() ?: emptySet()

    fun isFavorite(key: String): Boolean = favorites().contains(key)

    fun toggleFavorite(key: String): Boolean {
        val values = favorites().toMutableSet()
        val nowFavorite = if (values.contains(key)) {
            values.remove(key)
            false
        } else {
            values.add(key)
            true
        }
        prefs.edit().putStringSet(FAVORITES, values).apply()
        return nowFavorite
    }

    private fun refreshDailyWindow() {
        val today = LocalDate.now().toString()
        if (prefs.getString(DAILY_DATE, null) != today) {
            val claimed = prefs.getStringSet("claimed_achievements", emptySet())
                ?.filterNot { it.startsWith("daily_") }
                ?.toMutableSet() ?: mutableSetOf()
            prefs.edit()
                .putString(DAILY_DATE, today)
                .putStringSet("claimed_achievements", claimed)
                .putInt(DAILY_RUNS, 0)
                .putBoolean(DAILY_FIVE_STAR, false)
                .putBoolean(DAILY_X8, false)
                .putBoolean(DAILY_PERFECT, false)
                .apply()
        }
    }

    fun recordRun(summary: GameRunSummary, difficulty: GameDifficulty): RunRewards {
        refreshDailyWindow()
        val fiveStar = summary.accuracy >= 99.5
        val perfect = summary.accuracy >= 99.99 && summary.misses == 0
        val rewardXp = (80 + summary.score / 2500).coerceIn(80, 250)
        val rewardGems = when {
            fiveStar -> 5
            summary.accuracy >= 90.0 -> 3
            else -> 1
        }
        val editor = prefs.edit()
            .putInt(TOTAL_RUNS, totalRuns() + 1)
            .putInt(TOTAL_PERFECT, totalPerfectRuns() + if (perfect) 1 else 0)
            .putInt(BEST_COMBO, maxOf(bestCombo(), summary.maxCombo))
            .putInt(XP, xp() + rewardXp)
            .putInt(GEMS, gems() + rewardGems)
            .putInt(DAILY_RUNS, prefs.getInt(DAILY_RUNS, 0) + 1)
            .putBoolean(
                DAILY_FIVE_STAR,
                prefs.getBoolean(DAILY_FIVE_STAR, false) || fiveStar
            )
            .putBoolean(
                DAILY_X8,
                prefs.getBoolean(DAILY_X8, false) || summary.maxCombo >= 90
            )
            .putBoolean(
                DAILY_PERFECT,
                prefs.getBoolean(DAILY_PERFECT, false) || perfect
            )

        val missionKey = when (difficulty) {
            GameDifficulty.EASY -> MISSION_EASY
            GameDifficulty.NORMAL -> MISSION_NORMAL
            GameDifficulty.HARD -> MISSION_HARD
        }
        if (fiveStar) {
            val done = prefs.getStringSet(MISSION_FIVE_STAR_DIFFICULTIES, emptySet())
                ?.toMutableSet() ?: mutableSetOf()
            done.add(difficulty.name)
            editor.putStringSet(MISSION_FIVE_STAR_DIFFICULTIES, done)
        }
        if (summary.accuracy >= 99.99 && summary.misses == 0) editor.putBoolean(missionKey, true)
        if (summary.maxCombo >= 90) editor.putBoolean(MISSION_X8, true)
        if (totalRuns() + 1 >= 10) editor.putBoolean(MISSION_TEN_SONGS, true)
        editor.apply()
        return RunRewards(rewardGems, rewardXp)
    }

    fun tasks(daily: Boolean): List<AchievementTask> {
        refreshDailyWindow()
        val claimed = prefs.getStringSet("claimed_achievements", emptySet())?.toSet() ?: emptySet()
        return if (daily) {
            listOf(
                AchievementTask(
                    "daily_five_star", "Achieve 5 stars in a song", "Get a near-perfect hit rate",
                    if (prefs.getBoolean(DAILY_FIVE_STAR, false)) 1 else 0, 1, 5, 30,
                    claimed.contains("daily_five_star")
                ),
                AchievementTask(
                    "daily_finish_3", "Finish 3 songs", "Complete three full songs today",
                    prefs.getInt(DAILY_RUNS, 0), 3, 10, 50, claimed.contains("daily_finish_3")
                ),
                AchievementTask(
                    "daily_x8", "Achieve an x8 combo in a song", "Reach a 90-note combo",
                    if (prefs.getBoolean(DAILY_X8, false)) 1 else 0, 1, 5, 30,
                    claimed.contains("daily_x8")
                ),
                AchievementTask(
                    "daily_100", "Complete the song with 100% hit rate", "No missed notes",
                    if (prefs.getBoolean(DAILY_PERFECT, false)) 1 else 0, 1, 10, 60,
                    claimed.contains("daily_100")
                )
            )
        } else {
            val diffCount = prefs.getStringSet(MISSION_FIVE_STAR_DIFFICULTIES, emptySet())?.size ?: 0
            listOf(
                AchievementTask(
                    "mission_hard", "Clear a song on hard with 100% hit rate", "Finish without a miss",
                    if (prefs.getBoolean(MISSION_HARD, false)) 1 else 0, 1, 30, 150,
                    claimed.contains("mission_hard")
                ),
                AchievementTask(
                    "mission_normal", "Clear a song on normal with 100% hit rate", "Finish without a miss",
                    if (prefs.getBoolean(MISSION_NORMAL, false)) 1 else 0, 1, 20, 100,
                    claimed.contains("mission_normal")
                ),
                AchievementTask(
                    "mission_all_difficulties", "Get 5 stars in all difficulties", "Earn five stars in easy, normal and hard",
                    diffCount, 3, 40, 250, claimed.contains("mission_all_difficulties")
                ),
                AchievementTask(
                    "mission_x8", "Reach an x8 combo", "Build a 90-note combo",
                    if (prefs.getBoolean(MISSION_X8, false)) 1 else 0, 1, 15, 80,
                    claimed.contains("mission_x8")
                ),
                AchievementTask(
                    "mission_ten_songs", "Complete 10 songs", "Build your song collection",
                    totalRuns(), 10, 25, 120, claimed.contains("mission_ten_songs")
                )
            )
        }
    }

    fun claimAchievement(id: String): Boolean {
        val daily = id.startsWith("daily_")
        val task = tasks(daily).firstOrNull { it.id == id } ?: return false
        if (!task.completed || task.claimed) return false
        val claimed = prefs.getStringSet("claimed_achievements", emptySet())?.toMutableSet()
            ?: mutableSetOf()
        claimed.add(id)
        prefs.edit()
            .putStringSet("claimed_achievements", claimed)
            .putInt(GEMS, gems() + task.gems)
            .putInt(XP, xp() + task.xp)
            .apply()
        return true
    }

    fun resetForTests() {
        prefs.edit().clear().commit()
    }
}
