package com.ahmedx360.rhythmgame

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.DocumentsContract
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.text.InputType
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Switch
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.max

private data class YoutubeEntry(
    val videoId: String,
    val url: String,
    val titleOverride: String? = null,
    val startSeconds: Double = 0.0
) {
    val displayName: String
        get() = titleOverride ?: "YouTube video ($videoId)"
}

private data class LibraryTrack(
    val key: String,
    val title: String,
    val subtitle: String,
    val audio: DocumentFile? = null,
    val chart: DocumentFile? = null,
    val youtube: YoutubeEntry? = null
)

class MainActivity : Activity() {
    companion object {
        private const val PICK_LIBRARY_FOLDER = 4101
        private const val PREFS = "rhythmgame_android"
        private const val LIBRARY_URI = "library_tree_uri"
        private const val DEFAULT_LIBRARY_ASSET_DIR = "default_library"
        private const val DRIVE_SYNC_WORK_NAME = "rhythmgame_drive_library_sync"
        private const val DRIVE_SYNC_COOLDOWN_MS = 60_000L
        private const val TIMING_OFFSET = "timing_offset_seconds"
        private const val COLOR_BACKGROUND = 0xFF100A28.toInt()
        private const val COLOR_TEXT = 0xFFF0ECFF.toInt()
        private const val COLOR_MUTED = 0xFFA094C8.toInt()
        private const val COLOR_ACCENT = 0xFF9868F4.toInt()
    }

    private var libraryTreeUri: Uri? = null
    private var currentArcadePage = "HOME"
    private var currentCollectionTab = 0
    private var currentCollectionMessage: String? = null
    private var driveSyncInProgress = false
    private var pendingForcedDriveSync = false
    private var lastDriveSyncAttemptMs = 0L
    private lateinit var root: LinearLayout
    private var exoPlayer: ExoPlayer? = null
    private var gameView: RhythmGameView? = null
    private var youtubeView: WebView? = null

    private var youtubeMode = false
    private var youtubePosition = 0.0
    private var youtubePositionReceivedAt = 0L
    private var youtubePlayerState = -1
    private var youtubeErrorCode = -1
    private var youtubeStartSeconds = 0.0
    private var sessionTitle = ""
    private var sessionFinished = false
    private var timingOffset = 0.0
    private lateinit var arcade: ArcadeUi
    private lateinit var progress: LocalGameData
    private lateinit var pageBody: LinearLayout
    private lateinit var offlineLeaderboard: OfflineLeaderboard
    private var selectedTrack: LibraryTrack? = null
    private var selectedDifficulty = GameDifficulty.NORMAL
    private var playbackSpeed = 1.0f
    private var selectedTheme = GameTheme.GALAXY
    private var searchQuery = ""
    private var lastRewards = RunRewards(0, 0)
    private var runResultShown = false
    private var currentLocalAudio: DocumentFile? = null
    private var currentLocalChart: DocumentFile? = null
    private var currentYoutubeEntry: YoutubeEntry? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var multiplayerClient: MultiplayerClient? = null
    private var multiplayerIsHost = false
    private var multiplayerRoomCode = ""
    private var multiplayerRoomState: JSONObject? = null
    private var multiplayerSongJson: JSONObject? = null
    private var multiplayerPreparedTrack: LibraryTrack? = null
    private var multiplayerPreparedChart: RhythmChart? = null
    private var multiplayerPreparedYoutubeTitle: String? = null
    private var multiplayerPreparedKey = ""
    private var multiplayerValidatingKey = ""
    private var multiplayerReady = false
    private var multiplayerBattleActive = false
    private var multiplayerScheduledStartElapsed = 0L
    private var multiplayerResults: JSONArray? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()
        val preferences = getSharedPreferences(PREFS, MODE_PRIVATE)
        val saved = preferences.getString(LIBRARY_URI, null)
        libraryTreeUri = saved?.let(Uri::parse)
        timingOffset = preferences.getFloat(TIMING_OFFSET, 0f).toDouble()
        offlineLeaderboard = OfflineLeaderboard(this)
        progress = LocalGameData(this)
        offlineLeaderboard.setPlayerName(progress.playerName())
        arcade = ArcadeUi(this, progress)
        playbackSpeed = preferences.getFloat("playback_speed", 1.0f).coerceIn(0.6f, 1.5f)
        selectedTheme = progress.theme()
        buildHome()
        if (libraryTreeUri != null) {
            schedulePeriodicDriveSync()
            syncDriveLibrary(force = false, notify = false)
        }
    }

    private fun applyImmersiveMode() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    private fun makeText(
        value: String,
        size: Float = 15f,
        color: Int = COLOR_TEXT,
        bold: Boolean = false
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(4), dp(7), dp(4), dp(7))
        }
    }

    private fun makeButton(label: String, action: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 16f
            isAllCaps = false
            gravity = Gravity.CENTER
            setTextColor(COLOR_TEXT)
            typeface = android.graphics.Typeface.create(
                "sans-serif-condensed",
                android.graphics.Typeface.BOLD
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF52247E.toInt(), 0xFF211331.toInt())
            ).apply {
                cornerRadius = dp(13).toFloat()
                setStroke(dp(1), 0xFFCB9BFF.toInt())
            }
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minHeight = dp(48)
            setOnClickListener { action() }
        }
    }

    private fun addAction(
        parent: LinearLayout,
        label: String,
        weight: Float = 1f,
        action: () -> Unit
    ) {
        val button = makeButton(label, action)
        val params = LinearLayout.LayoutParams(0, dp(48), weight)
        params.setMargins(dp(3), dp(3), dp(3), dp(3))
        parent.addView(button, params)
    }

    private fun makeColumn(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(14))
        setBackgroundColor(COLOR_BACKGROUND)
    }

    private fun buildHome() {
        currentArcadePage = "HOME"
        releasePlaybackResources()
        val home = arcade.mainMenu(
            onPlay = { buildSongbook(0) },
            onProfile = { buildProfile() },
            onOptions = { buildOptions() },
            onShop = { buildShop(0) },
            onChallenge = { buildChallenge(true) },
            onLeaderboard = { buildLeaderboard() },
            onAchievements = { buildAchievements(true) },
            onMessages = { showMessages() },
            onMultiplayer = { openMultiplayer() }
        )
        setContentView(home)
    }

    private fun buildLibrary(message: String? = null) {
        buildSongbook(0, message)
    }

    private fun releasePlaybackResources() {
        youtubeView?.let {
            it.stopLoading()
            it.removeJavascriptInterface("AndroidRhythmGame")
            it.destroy()
        }
        youtubeView = null
        exoPlayer?.release()
        exoPlayer = null
        gameView = null
        youtubeMode = false
    }

    private fun onRunFinished(summary: GameRunSummary) {
        if (isFinishing || isDestroyed || runResultShown) return
        runResultShown = true
        sessionFinished = true
        exoPlayer?.pause()
        youtubeView?.evaluateJavascript(
            "window.rhythmPlayer && window.rhythmPlayer.pauseVideo();",
            null
        )
        val (entry, rank) = offlineLeaderboard.recordRun(sessionTitle, summary)
        lastRewards = progress.recordRun(summary, selectedDifficulty)
        if (multiplayerBattleActive && multiplayerClient?.isConnected == true) {
            multiplayerClient?.send(
                JSONObject()
                    .put("type", "finish_battle")
                    .put("score", summary.score)
                    .put("accuracy", summary.accuracy)
                    .put("max_combo", summary.maxCombo)
                    .put("hits", summary.hits)
                    .put("misses", summary.misses)
                    .put("grade", summary.grade)
            )
            releasePlaybackResources()
            renderMultiplayerWaiting()
            return
        }
        releasePlaybackResources()
        showResults(entry, rank, lastRewards)
    }

    private fun showResults(
        entry: LeaderboardEntry,
        rank: Int?,
        rewards: RunRewards = lastRewards
    ) {
        openArcadePage("RESULT") { buildHome() }
        val panel = arcade.card(pageBody, 14, true)
        panel.addView(arcade.text(entry.songTitle, 16f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER))
        panel.addView(arcade.text(
            selectedTrack?.subtitle ?: "RHYTHM GAME",
            10f, ArcadeUi.MUTED, false, gravity = Gravity.CENTER
        ))
        panel.addView(arcade.text(
            "%,d".format(entry.score), 36f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ))
        val stars = when {
            entry.accuracy >= 99.5 -> 5
            entry.accuracy >= 95.0 -> 4
            entry.accuracy >= 90.0 -> 3
            entry.accuracy >= 80.0 -> 2
            else -> 1
        }
        panel.addView(arcade.text(
            "★ ".repeat(stars).trimEnd() +
                if (stars < 5) "  " + "☆ ".repeat(5 - stars).trimEnd() else "",
            25f, ArcadeUi.GOLD, true, gravity = Gravity.CENTER
        ))
        if (rank != null) {
            panel.addView(arcade.text(
                "LOCAL SONG RANK  #$rank",
                10f, ArcadeUi.GOLD, true, gravity = Gravity.CENTER
            ))
        }

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(arcade.button("⤨  Random a song", { randomSong() }), LinearLayout.LayoutParams(
            0, dp(42), 1f
        ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        controls.addView(arcade.button("⟳  Replay", { replayLastSong() }), LinearLayout.LayoutParams(
            0, dp(42), 1f
        ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        pageBody.addView(controls)

        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }
        fun addStat(label: String, value: String) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            box.addView(arcade.text(value, 22f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER))
            box.addView(arcade.text(label, 9f, ArcadeUi.MUTED, true, gravity = Gravity.CENTER))
            stats.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        addStat("BEST COMBO", entry.maxCombo.toString())
        addStat("HIT RATE", "%.0f%%".format(entry.accuracy))
        panel.addView(stats)
        panel.addView(arcade.text(
            "${rewards.gems} ♦     ${rewards.xp} XP",
            18f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ))
        panel.addView(arcade.text(
            "PLAYER  ${entry.playerName}     GRADE  ${entry.grade}",
            10f, ArcadeUi.MUTED, true, gravity = Gravity.CENTER
        ))

        val songBar = arcade.card(pageBody, 7, true)
        songBar.orientation = LinearLayout.HORIZONTAL
        songBar.gravity = Gravity.CENTER_VERTICAL
        songBar.addView(arcade.text("♫", 24f, ArcadeUi.WHITE, true),
            LinearLayout.LayoutParams(dp(45), dp(40)))
        songBar.addView(arcade.text(entry.songTitle, 11f, ArcadeUi.WHITE, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        songBar.addView(arcade.text("›", 28f, ArcadeUi.WHITE, true))
        addPairButtons("HOME", { buildHome() }, "SONGBOOK", { buildSongbook(0) })
    }

    private fun replayLastSong() {
        val track = selectedTrack
        if (track != null) startTrack(track) else buildSongbook(0)
    }

    private fun buildLeaderboard(
        onBack: () -> Unit = { buildHome() },
        preferredSong: String? = null
    ) {
        var tab = 0
        val allEntries = offlineLeaderboard.entries()
        fun render() {
            openArcadePage("LEADERBOARD", onBack)
            arcade.addTabs(pageBody, listOf("LOCAL", "MY RECORDS"), tab) {
                tab = it
                render()
            }
            val totalPoints = allEntries.sumOf { it.score.toLong() }
            val profileCard = arcade.card(pageBody, 9, true)
            profileCard.orientation = LinearLayout.HORIZONTAL
            profileCard.gravity = Gravity.CENTER_VERTICAL
            profileCard.addView(arcade.text(
                "●", 28f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
            ), LinearLayout.LayoutParams(dp(45), dp(45)))
            val profileInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            profileInfo.addView(arcade.text(progress.playerName(), 13f, ArcadeUi.WHITE, true))
            profileInfo.addView(arcade.text(
                "Level ${progress.level()}  ·  %,d points".format(totalPoints),
                10f, ArcadeUi.MUTED
            ))
            profileCard.addView(profileInfo, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
            arcade.addSectionTitle(pageBody, if (tab == 0) "LOCAL TOP SCORES" else "PERSONAL BESTS")

            val entries = if (tab == 1) {
                allEntries.filter { it.playerName.equals(progress.playerName(), true) }
            } else allEntries
            val filtered = if (preferredSong.isNullOrBlank()) entries
                else entries.filter { it.songTitle.equals(preferredSong, true) }
            val ranked = LeaderboardRanking.top(filtered, null, 50)
            if (ranked.isEmpty()) {
                val empty = arcade.card(pageBody, 18, true)
                empty.addView(arcade.text("NO SCORES YET", 15f, ArcadeUi.WHITE, true))
                empty.addView(arcade.text(
                    "Finish a song to publish your first local score.",
                    11f, ArcadeUi.MUTED
                ))
            } else {
                ranked.forEachIndexed { index, score ->
                    val card = arcade.card(pageBody, 8, true)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    row.addView(arcade.text(
                        "#${index + 1}", 13f,
                        if (index < 3) ArcadeUi.GOLD else ArcadeUi.MUTED,
                        true
                    ), LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.WRAP_CONTENT))
                    val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    details.addView(arcade.text(score.playerName, 12f, ArcadeUi.WHITE, true))
                    details.addView(arcade.text(
                        "${score.songTitle}  ·  ${score.grade}  ·  %.1f%%".format(score.accuracy),
                        9f, ArcadeUi.MUTED
                    ))
                    row.addView(details, LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    ))
                    row.addView(arcade.text("%,d".format(score.score), 14f, ArcadeUi.WHITE, true))
                    card.addView(row)
                }
            }
        }
        render()
    }

    private fun buildSettings(onBack: () -> Unit = { buildHome() }) {
        buildOptions()
    }

    private fun openArcadePage(title: String, back: () -> Unit) {
        currentArcadePage = title
        val page = arcade.newPage(
            title = title,
            back = back,
            onProfile = { buildProfile() },
            onAchievements = { buildAchievements(true) },
            onShop = { buildShop(0) },
            onMessages = { showMessages() }
        )
        pageBody = page.body
        setContentView(page.root)
    }

    private fun addWideButton(label: String, action: () -> Unit, gold: Boolean = false) {
        pageBody.addView(arcade.button(label, action, gold), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(45)
        ).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
    }

    private fun addPairButtons(
        first: String,
        firstAction: () -> Unit,
        second: String,
        secondAction: () -> Unit,
        goldSecond: Boolean = false
    ) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(arcade.button(first, firstAction), LinearLayout.LayoutParams(
            0, dp(42), 1f
        ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        row.addView(arcade.button(second, secondAction, goldSecond), LinearLayout.LayoutParams(
            0, dp(42), 1f
        ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        pageBody.addView(row)
    }

    private fun loadLibraryTracks(): List<LibraryTrack> {
        val folder = libraryFolder()
        val files = folder?.listFiles()?.filter { it.isFile }.orEmpty()
        val local = files.filter {
            it.name.orEmpty().endsWith(".mp3", true)
        }.mapNotNull { audio ->
            val chart = findLocalChart(audio, files) ?: return@mapNotNull null
            val title = audio.name.orEmpty().removeSuffixIgnoreCase(".mp3")
            LibraryTrack(
                key = "local:" + title.lowercase(),
                title = title,
                subtitle = "LOCAL MP3  ·  CHART READY",
                audio = audio,
                chart = chart
            )
        }

        // Merge the APK's bundled playlist with the Drive/local copy.
        // Later sources override an entry with the same YouTube ID, so Drive
        // can update titles/start times while bundled entries remain available.
        val playlistSources = mutableListOf<Pair<String, String>>()
        readBundledLibraryText("youtube_videos.txt")?.let {
            playlistSources += "APK bundle" to it
        }
        DriveLibraryCache.cachedFile(this, "youtube_videos.txt")?.let { cached ->
            runCatching { cached.readText(Charsets.UTF_8) }
                .onSuccess { playlistSources += "Phone cache" to it }
                .onFailure { showToast("Cached playlist read error: " + (it.message ?: "unknown error")) }
        }
        files.firstOrNull { it.name.equals("youtube_videos.txt", ignoreCase = true) }?.let { remote ->
            runCatching { readDocumentText(remote) }
                .onSuccess { playlistSources += "Google Drive" to it }
                .onFailure { showToast("Drive playlist read error: " + (it.message ?: "unknown error")) }
        }

        val mergedEntries = linkedMapOf<String, YoutubeEntry>()
        playlistSources.forEach { (source, contents) ->
            try {
                parseYoutubePlaylist(contents).forEach { entry ->
                    mergedEntries[entry.videoId] = entry
                }
            } catch (error: Exception) {
                showToast("$source playlist error: " + (error.message ?: "unknown error"))
            }
        }
        val videos = mergedEntries.values.map { entry ->
            val title = entry.titleOverride ?: "YouTube " + entry.videoId.take(6)
            LibraryTrack(
                key = "youtube:" + entry.videoId,
                title = title,
                subtitle = "YOUTUBE VIDEO  ·  CHART LINKED",
                youtube = entry
            )
        }
        return (local + videos).sortedBy { it.title.lowercase() }
    }

    private fun buildSongbook(
        tab: Int = 0,
        message: String? = null,
        requestAutoSync: Boolean = true
    ) {
        currentCollectionTab = tab
        currentCollectionMessage = message
        releasePlaybackResources()
        val tracks = loadLibraryTracks()
        openArcadePage("COLLECTION") { buildHome() }
        arcade.addTabs(pageBody, listOf("FREE", "PURCHASED", "FAVORITE"), tab) {
            buildSongbook(it, message)
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = when (tab) {
            0 -> "SONGS READY TO PLAY"
            1 -> "PURCHASED SONGS"
            else -> "YOUR FAVORITES"
        }
        actions.addView(arcade.text(label, 11f, ArcadeUi.WHITE, true), LinearLayout.LayoutParams(
            0, dp(34), 1f
        ))
        actions.addView(arcade.button("⌕", { promptSongSearch(tab, message) }, compact = true),
            LinearLayout.LayoutParams(dp(40), dp(34)))
        actions.addView(arcade.button("↻", {
            searchQuery = ""
            syncDriveLibrary(force = true, notify = true)
        }, compact = true), LinearLayout.LayoutParams(dp(40), dp(34)).apply {
            setMargins(dp(4), 0, 0, 0)
        })
        pageBody.addView(actions)

        // This uses Android's Storage Access Framework, so Google Drive can
        // grant access to the selected cloud folder without app-stored credentials.
        val connectedFolder = libraryFolder()
        val driveCard = arcade.card(pageBody, 8, true)
        driveCard.addView(arcade.text(
            "GOOGLE DRIVE LIBRARY",
            12f, ArcadeUi.WHITE, true
        ))
        driveCard.addView(arcade.text(
            connectedFolder?.name?.let { "CONNECTED FOLDER  ·  $it" }
                ?: "NOT CONNECTED  ·  Select your Rhythm files folder in Google Drive.",
            9f, ArcadeUi.MUTED
        ))
        driveCard.addView(arcade.text(
            "Choose Google Drive → My Drive → Rhythm files. New playlist/chart files are copied into the phone automatically.",
            9f, ArcadeUi.MUTED
        ))
        driveCard.addView(arcade.text(
            "APK BUNDLE  ·  ${bundledLibraryChartCount()} CHARTS",
            9f, ArcadeUi.GOLD, true
        ))
        driveCard.addView(arcade.text(
            "PHONE CACHE  ·  ${DriveLibraryCache.cachedChartCount(this)} DRIVE CHARTS + PLAYLIST",
            9f, ArcadeUi.MUTED, true
        ))
        driveCard.addView(arcade.button(
            if (connectedFolder == null) "CONNECT GOOGLE DRIVE" else "CHANGE DRIVE FOLDER",
            { chooseLibraryFolder() },
            gold = connectedFolder == null
        ))

        if (!message.isNullOrBlank()) {
            pageBody.addView(arcade.text(message, 11f, 0xFFFFB3C4.toInt()))
        }

        val filtered = when (tab) {
            1 -> emptyList()
            2 -> tracks.filter { progress.isFavorite(it.key) }
            else -> tracks
        }.filter { searchQuery.isBlank() || it.title.contains(searchQuery, true) }

        if (tab == 1 || filtered.isEmpty()) {
            val card = arcade.card(pageBody, 16, true)
            card.addView(arcade.text(
                if (tab == 1) "NO PURCHASED SONGS" else if (tab == 2) "NO FAVORITES YET" else "COLLECTION EMPTY",
                15f, ArcadeUi.WHITE, true
            ))
            card.addView(arcade.text(
                if (tab == 1) "Premium downloads and purchases are not part of this offline edition."
                else "Connect the Google Drive Rhythm files folder above, or select another folder containing MP3/chart pairs and youtube_videos.txt.",
                11f, ArcadeUi.MUTED
            ))
        } else {
            filtered.forEach { track ->
                val card = arcade.card(pageBody, 7, true)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val thumb = TextView(this).apply {
                    text = if (track.youtube != null) "▶" else "♫"
                    textSize = 23f
                    gravity = Gravity.CENTER
                    setTextColor(ArcadeUi.WHITE)
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        if (track.youtube != null) {
                            intArrayOf(0xFF2F5586.toInt(), 0xFF121B30.toInt())
                        } else {
                            intArrayOf(0xFF78459B.toInt(), 0xFF181024.toInt())
                        }
                    ).apply {
                        cornerRadius = dp(5).toFloat()
                        setStroke(dp(1), 0xFF74617D.toInt())
                    }
                }
                row.addView(thumb, LinearLayout.LayoutParams(dp(65), dp(57)).apply {
                    setMargins(dp(2), dp(2), dp(8), dp(2))
                })
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                info.addView(arcade.text(track.title.uppercase(), 12f, ArcadeUi.WHITE, true))
                info.addView(arcade.text(track.subtitle, 9f, ArcadeUi.MUTED))
                info.addView(arcade.text("★★★★★   E  N  H", 9f, ArcadeUi.GOLD, true))
                row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val heart = arcade.text(
                    if (progress.isFavorite(track.key)) "♥" else "♡",
                    23f,
                    if (progress.isFavorite(track.key)) 0xFFED4F70.toInt() else ArcadeUi.MUTED,
                    true,
                    gravity = Gravity.CENTER
                )
                heart.setOnClickListener {
                    progress.toggleFavorite(track.key)
                    buildSongbook(tab, message)
                }
                row.addView(heart, LinearLayout.LayoutParams(dp(32), dp(52)))
                card.addView(row)
                card.setOnClickListener { buildDifficulty(track) }
                thumb.setOnClickListener { buildDifficulty(track) }
                info.setOnClickListener { buildDifficulty(track) }
            }
        }
        pageBody.addView(arcade.text(
            tracks.size.toString() + " TRACKS  ·  OFFLINE COLLECTION",
            9f, ArcadeUi.MUTED, true, gravity = Gravity.CENTER
        ))
        if (requestAutoSync) syncDriveLibrary(force = false, notify = false)
    }

    private fun schedulePeriodicDriveSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<DriveLibrarySyncWorker>(
            6, TimeUnit.HOURS
        ).setConstraints(constraints).build()
        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
            DRIVE_SYNC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun syncDriveLibrary(force: Boolean, notify: Boolean) {
        val uri = libraryTreeUri ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastDriveSyncAttemptMs < DRIVE_SYNC_COOLDOWN_MS) return
        if (driveSyncInProgress) {
            if (force) pendingForcedDriveSync = true
            return
        }

        driveSyncInProgress = true
        lastDriveSyncAttemptMs = now
        Thread {
            val result = runCatching {
                DriveLibraryCache.sync(applicationContext, uri, force)
            }
            runOnUiThread {
                driveSyncInProgress = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { summary ->
                    if (notify) {
                        val playlistStatus = if (summary.playlistFound) {
                            "Playlist synced"
                        } else {
                            "youtube_videos.txt not found"
                        }
                        showToast(
                            "Drive sync complete. Downloaded ${summary.downloadedFiles} file(s); " +
                                "${summary.chartCount} chart(s) on this phone. $playlistStatus."
                        )
                    }
                    if (summary.downloadedFiles > 0 && currentArcadePage == "COLLECTION") {
                        buildSongbook(
                            currentCollectionTab,
                            currentCollectionMessage,
                            requestAutoSync = false
                        )
                    }
                }.onFailure { error ->
                    if (notify) {
                        showToast(
                            "Drive sync failed: ${error.message ?: "Drive unavailable"}. " +
                                "Previously downloaded charts remain on this phone."
                        )
                    }
                }

                if (pendingForcedDriveSync) {
                    pendingForcedDriveSync = false
                    syncDriveLibrary(force = true, notify = true)
                }
            }
        }.start()
    }

    private fun bundledLibraryNames(): List<String> =
        runCatching { assets.list(DEFAULT_LIBRARY_ASSET_DIR)?.toList().orEmpty() }
            .getOrDefault(emptyList())

    private fun bundledLibraryChartCount(): Int =
        bundledLibraryNames().count { it.endsWith(".json", ignoreCase = true) }

    private fun readBundledLibraryText(name: String): String? {
        if (name.isBlank() || name.contains('/') || name.contains('\\')) return null
        return runCatching {
            assets.open("$DEFAULT_LIBRARY_ASSET_DIR/$name").bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }
        }.getOrNull()
    }

    private fun promptSongSearch(tab: Int, message: String?) {
        val input = EditText(this).apply {
            hint = "Search songs"
            setSingleLine(true)
            setText(searchQuery)
            setTextColor(ArcadeUi.WHITE)
            setHintTextColor(ArcadeUi.MUTED)
        }
        AlertDialog.Builder(this)
            .setTitle("Search collection")
            .setView(input)
            .setNegativeButton("Clear") { _, _ ->
                searchQuery = ""
                buildSongbook(tab, message)
            }
            .setNeutralButton("Cancel", null)
            .setPositiveButton("Search") { _, _ ->
                searchQuery = input.text.toString().trim()
                buildSongbook(tab, message)
            }
            .show()
    }

    private fun buildDifficulty(track: LibraryTrack) {
        selectedTrack = track
        openArcadePage("SONGBOOK") { buildSongbook(0) }

        val song = arcade.card(pageBody, 8, true)
        val songRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        songRow.addView(arcade.text(
            if (track.youtube != null) "▶" else "♫",
            25f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ), LinearLayout.LayoutParams(dp(60), dp(50)))
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        details.addView(arcade.text(track.title, 14f, ArcadeUi.WHITE, true))
        details.addView(arcade.text(track.subtitle, 9f, ArcadeUi.MUTED))
        details.addView(arcade.text("★★★★★", 11f, ArcadeUi.GOLD, true))
        songRow.addView(details)
        song.addView(songRow)

        val panel = arcade.card(pageBody, 13, true)
        panel.addView(arcade.text(
            "SELECT A DIFFICULTY", 18f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ))
        val choices = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(42), dp(5), dp(42), dp(4))
        }
        GameDifficulty.entries.forEach { difficulty ->
            choices.addView(arcade.button(
                difficulty.displayName,
                {
                    selectedDifficulty = difficulty
                    buildDifficulty(track)
                },
                gold = selectedDifficulty == difficulty
            ), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
            ).apply { setMargins(0, dp(3), 0, dp(3)) })
        }
        panel.addView(choices)

        val speedHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        speedHeader.addView(arcade.text("SPEED", 11f, ArcadeUi.WHITE, true),
            LinearLayout.LayoutParams(0, dp(28), 1f))
        val speedValue = arcade.text("%.1fx".format(playbackSpeed), 11f, ArcadeUi.WHITE, true)
        speedHeader.addView(speedValue)
        panel.addView(speedHeader)
        val seek = SeekBar(this).apply {
            max = 90
            progress = ((playbackSpeed - 0.6f) * 100f).toInt().coerceIn(0, 90)
            progressTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.PURPLE)
            thumbTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    playbackSpeed = 0.6f + value / 100f
                    speedValue.text = "%.1fx".format(playbackSpeed)
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putFloat("playback_speed", playbackSpeed).apply()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        panel.addView(seek)

        panel.addView(arcade.text("CHANGE THEME", 10f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER))
        val themeScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        GameTheme.entries.forEach { theme ->
            themeRow.addView(arcade.button(
                if (selectedTheme == theme) "✓ " + theme.displayName else theme.displayName,
                {
                    selectedTheme = theme
                    progress.setTheme(theme)
                    buildDifficulty(track)
                },
                gold = selectedTheme == theme,
                compact = true
            ), LinearLayout.LayoutParams(dp(103), dp(40)).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        themeScroll.addView(themeRow)
        panel.addView(themeScroll)

        addPairButtons(
            "LEADERBOARD",
            { buildLeaderboard(onBack = { buildDifficulty(track) }, preferredSong = track.title) },
            "PLAY",
            { startTrack(track) },
            goldSecond = true
        )
    }


    private fun openMultiplayer() {
        if (multiplayerClient?.isConnected == true) {
            if (multiplayerRoomState?.optString("phase") == "results") {
                renderMultiplayerResults()
            } else {
                renderMultiplayerLobby()
            }
            return
        }
        AlertDialog.Builder(this)
            .setTitle("ONLINE MULTIPLAYER")
            .setItems(arrayOf("CREATE ROOM", "FIND ONLINE ROOMS", "JOIN MANUALLY")) { _, which ->
                when (which) {
                    0 -> promptMultiplayerConnection(createRoom = true)
                    1 -> showLanRoomBrowser()
                    else -> promptMultiplayerConnection(createRoom = false)
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }


    private fun showLanRoomBrowser() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(4))
        }
        val status = arcade.text(
            "Loading active rooms from the internet…",
            11f, ArcadeUi.MUTED, false, gravity = Gravity.CENTER
        )
        panel.addView(status)
        val roomList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(roomList)
        val scanButton = Button(this).apply { text = "SCAN AGAIN" }
        panel.addView(scanButton)

        val dialog = AlertDialog.Builder(this)
            .setTitle("FIND ONLINE ROOMS")
            .setView(panel)
            .setNegativeButton("CLOSE", null)
            .setNeutralButton("JOIN MANUALLY", null)
            .create()

        fun scanRooms() {
            scanButton.isEnabled = false
            status.text = "Contacting room directory…"
            roomList.removeAllViews()
            Thread({
                val result = runCatching { InternetRoomDiscovery.scan() }
                runOnUiThread {
                    if (!dialog.isShowing || isFinishing || isDestroyed) return@runOnUiThread
                    scanButton.isEnabled = true
                    roomList.removeAllViews()
                    if (result.isFailure) {
                        status.text = "Room directory unavailable. Check your internet connection and try again."
                    } else {
                        val rooms = result.getOrDefault(emptyList())
                        if (rooms.isEmpty()) {
                            status.text = "No public rooms are available right now."
                        } else {
                            status.text = "FOUND " + rooms.size + " ONLINE ROOM(S)"
                            rooms.forEach { room ->
                            val state = when {
                                room.canJoin -> "OPEN  ·  TAP TO JOIN"
                                room.phase == "playing" -> "IN GAME"
                                room.playerCount >= room.maxPlayers -> "FULL"
                                else -> "UNAVAILABLE"
                            }
                            val songLine = room.songTitle.ifBlank { "Waiting for song selection" }
                            val row = TextView(this).apply {
                                text = room.hostName + "  ·  " + room.playerCount + "/" +
                                    room.maxPlayers + " PLAYERS\n" + songLine + "\n" + state
                                textSize = 12f
                                setTextColor(if (room.canJoin) ArcadeUi.WHITE else ArcadeUi.MUTED)
                                setPadding(dp(12), dp(10), dp(12), dp(10))
                                background = GradientDrawable().apply {
                                    setColor(0xCC17151F.toInt())
                                    cornerRadius = dp(7).toFloat()
                                    setStroke(dp(1), if (room.canJoin) ArcadeUi.PURPLE else 0x553A3945)
                                }
                                isEnabled = room.canJoin
                                setOnClickListener {
                                    if (!room.canJoin) return@setOnClickListener
                                    dialog.dismiss()
                                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                        .putString("multiplayer_host_ip", room.hostAddress)
                                        .apply()
                                    connectMultiplayer(
                                        room.hostAddress, room.tcpPort, false, room.roomCode
                                    )
                                }
                            }
                                roomList.addView(row, LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { setMargins(0, dp(5), 0, dp(5)) })
                            }
                        }
                    }
                }
            }, "RhythmGame-Internet-Room-Scan").apply { isDaemon = true }.start()
        }

        scanButton.setOnClickListener { scanRooms() }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dialog.dismiss()
                promptMultiplayerConnection(createRoom = false)
            }
            scanRooms()
        }
        dialog.show()
    }

    private fun promptMultiplayerConnection(createRoom: Boolean) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(4))
        }
        val address = EditText(this).apply {
            hint = "Windows PC IP address"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString("multiplayer_host_ip", ""))
        }
        val port = EditText(this).apply {
            hint = "TCP port"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            setText("8765")
        }
        val code = EditText(this).apply {
            hint = "Six-digit room code"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            visibility = if (createRoom) View.GONE else View.VISIBLE
        }
        panel.addView(arcade.text("WINDOWS HOST ADDRESS", 10f, ArcadeUi.MUTED, true))
        panel.addView(address)
        panel.addView(arcade.text("PORT", 10f, ArcadeUi.MUTED, true))
        panel.addView(port)
        if (!createRoom) {
            panel.addView(arcade.text("ROOM CODE", 10f, ArcadeUi.MUTED, true))
            panel.addView(code)
        }
        AlertDialog.Builder(this)
            .setTitle(if (createRoom) "CREATE A ROOM" else "JOIN A ROOM")
            .setMessage("Start the RhythmGame Multiplayer Host on your Windows PC first.")
            .setView(panel)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton(if (createRoom) "CREATE" else "JOIN") { _, _ ->
                val host = address.text.toString().trim()
                val portNumber = port.text.toString().toIntOrNull()
                val roomCode = code.text.toString().trim()
                if (host.isBlank() || portNumber == null || portNumber !in 1..65535 ||
                    (!createRoom && !roomCode.matches(Regex("[0-9]{6}")))
                ) {
                    showToast("Enter a valid host address, port, and room code.")
                    return@setPositiveButton
                }
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("multiplayer_host_ip", host)
                    .apply()
                connectMultiplayer(host, portNumber, createRoom, roomCode)
            }
            .show()
    }

    private fun connectMultiplayer(host: String, port: Int, createRoom: Boolean, roomCode: String) {
        multiplayerClient?.disconnect()
        multiplayerIsHost = false
        multiplayerRoomCode = ""
        multiplayerRoomState = null
        multiplayerSongJson = null
        multiplayerPreparedTrack = null
        multiplayerPreparedChart = null
        multiplayerPreparedYoutubeTitle = null
        multiplayerPreparedKey = ""
        multiplayerValidatingKey = ""
        multiplayerReady = false
        multiplayerBattleActive = false
        multiplayerResults = null

        val initial = JSONObject()
            .put("type", if (createRoom) "create_room" else "join_room")
            .put("player_name", progress.playerName())
        if (!createRoom) initial.put("room_code", roomCode)

        lateinit var client: MultiplayerClient
        client = MultiplayerClient(object : MultiplayerClient.Listener {
            override fun onConnected() {
                runOnUiThread { showToast("Connected to multiplayer host.") }
            }

            override fun onMessage(message: JSONObject) {
                runOnUiThread {
                    if (multiplayerClient === client) handleMultiplayerMessage(message)
                }
            }

            override fun onDisconnected(reason: String) {
                runOnUiThread {
                    if (multiplayerClient === client) {
                        multiplayerClient = null
                        multiplayerBattleActive = false
                        multiplayerPreparedTrack = null
                        showToast(reason)
                        if (currentArcadePage.startsWith("MULTIPLAYER")) buildHome()
                    }
                }
            }
        })
        multiplayerClient = client
        openArcadePage("MULTIPLAYER") { leaveMultiplayer() }
        pageBody.addView(arcade.text(
            "CONNECTING TO " + host + ":" + port,
            15f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ))
        pageBody.addView(arcade.text(
            "The room will appear here when the Windows host accepts the connection.",
            10f, ArcadeUi.MUTED, false, gravity = Gravity.CENTER
        ))
        client.connect(host, port, initial)
    }

    private fun handleMultiplayerMessage(message: JSONObject) {
        when (message.optString("type")) {
            "room_created" -> {
                multiplayerIsHost = true
                multiplayerRoomCode = message.optString("room_code")
                showToast("Room created. Share code " + multiplayerRoomCode)
                renderMultiplayerLobby()
            }
            "room_state" -> {
                val previousPhase = multiplayerRoomState?.optString("phase").orEmpty()
                val previousDifficulty = multiplayerRoomState?.optString("difficulty").orEmpty()
                multiplayerRoomState = JSONObject(message.toString())
                multiplayerRoomCode = message.optString("room_code", multiplayerRoomCode)
                val incomingSong = message.optJSONObject("song")
                val incomingKey = incomingSong?.optString("key").orEmpty()
                val oldKey = multiplayerSongJson?.optString("key").orEmpty()
                multiplayerSongJson = incomingSong?.let { JSONObject(it.toString()) }
                if (incomingKey != oldKey) {
                    multiplayerPreparedTrack = null
                    multiplayerPreparedChart = null
                    multiplayerPreparedYoutubeTitle = null
                    multiplayerPreparedKey = ""
                    multiplayerValidatingKey = ""
                    multiplayerReady = false
                    if (incomingSong != null) validateMultiplayerSong(incomingSong)
                } else if (message.optString("phase") == "lobby" &&
                    previousPhase == "results" && incomingKey.isNotBlank()
                ) {
                    // Readiness is per round: the host may prepare automatically,
                    // but guests must explicitly confirm with the Ready button.
                    multiplayerReady = false
                    if (multiplayerIsHost && multiplayerPreparedKey == incomingKey) {
                        multiplayerReady = true
                        multiplayerClient?.send(
                            JSONObject().put("type", "ready").put("ready", true)
                                .put("song_key", incomingKey)
                        )
                    }
                }
                val incomingDifficulty = message.optString("difficulty", selectedDifficulty.name)
                selectedDifficulty = runCatching {
                    GameDifficulty.valueOf(incomingDifficulty)
                }.getOrDefault(selectedDifficulty)
                if (previousDifficulty.isNotBlank() && previousDifficulty != incomingDifficulty &&
                    message.optString("phase") == "lobby" && incomingKey.isNotBlank()
                ) {
                    multiplayerReady = multiplayerIsHost && multiplayerPreparedKey == incomingKey
                    if (multiplayerReady) {
                        multiplayerClient?.send(
                            JSONObject().put("type", "ready").put("ready", true)
                                .put("song_key", incomingKey)
                        )
                    }
                }
                if (message.optString("phase") == "lobby" &&
                    currentArcadePage.startsWith("MULTIPLAYER")
                ) renderMultiplayerLobby()
            }
            "battle_start" -> startMultiplayerBattle(message)
            "battle_results" -> {
                multiplayerBattleActive = false
                multiplayerRoomState?.put("phase", "results")
                multiplayerResults = message.optJSONArray("results")
                renderMultiplayerResults()
            }
            "room_closed" -> {
                multiplayerClient?.disconnect()
                multiplayerClient = null
                multiplayerBattleActive = false
                multiplayerRoomState = null
                showToast(message.optString("message", "The room was closed."))
                buildHome()
            }
            "error" -> showToast(message.optString("message", "Multiplayer error."))
            "pong" -> Unit
        }
    }

    private fun validateMultiplayerSong(song: JSONObject) {
        val key = song.optString("key")
        if (key.isBlank() || multiplayerValidatingKey == key || multiplayerPreparedKey == key) return
        val track = loadLibraryTracks().firstOrNull { it.key == key }
        if (track == null) {
            multiplayerReady = false
            multiplayerPreparedTrack = null
            multiplayerPreparedChart = null
            multiplayerPreparedYoutubeTitle = null
            multiplayerClient?.send(
                JSONObject().put("type", "ready").put("ready", false).put("song_key", key)
            )
            if (currentArcadePage.startsWith("MULTIPLAYER")) renderMultiplayerLobby()
            return
        }

        multiplayerValidatingKey = key
        Thread({
            try {
                var resolvedYoutubeTitle: String? = null
                val chartText = if (track.youtube != null) {
                    resolvedYoutubeTitle = track.youtube.titleOverride ?: promptForTitle(track.youtube)
                    readYoutubeChartText(resolvedYoutubeTitle!!)
                } else {
                    val chartFile = track.chart
                        ?: throw IllegalStateException("The matching chart file is missing.")
                    readDocumentText(chartFile)
                }
                // Keep the parsed chart and title: battle launch must not repeat
                // slow Drive/YouTube lookups after the shared countdown begins.
                val parsedChart = ChartLoader.parse(chartText)
                runOnUiThread {
                    if (multiplayerSongJson?.optString("key") == key &&
                        multiplayerClient?.isConnected == true
                    ) {
                        multiplayerPreparedTrack = track
                        multiplayerPreparedChart = parsedChart
                        multiplayerPreparedYoutubeTitle = resolvedYoutubeTitle
                        multiplayerPreparedKey = key
                        // Host readiness is automatic after local validation.
                        // Guests explicitly opt in using the lobby Ready button.
                        multiplayerReady = multiplayerIsHost
                        if (multiplayerIsHost) {
                            multiplayerClient?.send(
                                JSONObject().put("type", "ready").put("ready", true)
                                    .put("song_key", key)
                            )
                        }
                        if (currentArcadePage.startsWith("MULTIPLAYER")) renderMultiplayerLobby()
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (multiplayerSongJson?.optString("key") == key) {
                        multiplayerPreparedTrack = null
                        multiplayerPreparedChart = null
                        multiplayerPreparedYoutubeTitle = null
                        multiplayerPreparedKey = ""
                        multiplayerReady = false
                        multiplayerClient?.send(
                            JSONObject().put("type", "ready").put("ready", false)
                                .put("song_key", key)
                        )
                        showToast("This song is not ready: " + (error.message ?: "chart unavailable"))
                        if (currentArcadePage.startsWith("MULTIPLAYER")) renderMultiplayerLobby()
                    }
                }
            } finally {
                multiplayerValidatingKey = ""
            }
        }, "RhythmGame-Multiplayer-ChartCheck").apply { isDaemon = true }.start()
    }

    private fun renderMultiplayerLobby() {
        if (multiplayerClient?.isConnected != true) return
        openArcadePage("MULTIPLAYER ROOM") { leaveMultiplayer() }
        val state = multiplayerRoomState
        pageBody.addView(arcade.text(
            if (multiplayerIsHost) "ROOM HOST" else "ROOM PLAYER",
            11f, ArcadeUi.GOLD, true, gravity = Gravity.CENTER
        ))
        pageBody.addView(arcade.text(
            "ROOM CODE  " + multiplayerRoomCode,
            25f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ))
        val hostAddress = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString("multiplayer_host_ip", "").orEmpty()
        pageBody.addView(arcade.text(
            "HOST PC: " + hostAddress + ":8765",
            9f, ArcadeUi.MUTED, false, gravity = Gravity.CENTER
        ))
        val song = multiplayerSongJson
        val songTitle = song?.optString("title").orEmpty()
        val songPanel = arcade.card(pageBody, 10, true)
        songPanel.addView(arcade.text("SELECTED BATTLE SONG", 10f, ArcadeUi.MUTED, true))
        songPanel.addView(arcade.text(
            songTitle.ifBlank { "NO SONG SELECTED" },
            15f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ))
        val songKey = song?.optString("key").orEmpty()
        val chartPrepared = songKey.isNotBlank() && multiplayerPreparedKey == songKey
        val readiness = when {
            song == null -> "Waiting for host to select a song."
            multiplayerValidatingKey == songKey -> "CHECKING LOCAL SONG + CHART…"
            !chartPrepared -> "MATCHING SONG OR CHART NOT FOUND — CHECK YOUR LIBRARY."
            multiplayerReady -> "YOUR DEVICE IS READY"
            multiplayerIsHost -> "HOST READY"
            else -> "SONG + CHART FOUND — PRESS READY WHEN YOU ARE SET."
        }
        songPanel.addView(arcade.text(
            readiness, 10f,
            if (multiplayerReady) ArcadeUi.GOLD else ArcadeUi.MUTED,
            true, gravity = Gravity.CENTER
        ))

        val players = state?.optJSONArray("players") ?: JSONArray()
        arcade.addSectionTitle(pageBody, "PLAYERS  " + players.length() + "/8")
        for (index in 0 until players.length()) {
            val player = players.optJSONObject(index) ?: continue
            val suffix = when {
                player.optBoolean("host") -> "HOST"
                player.optBoolean("ready") -> "READY"
                else -> "NOT READY"
            }
            val card = arcade.card(pageBody, 6, true)
            card.addView(arcade.text(
                player.optString("name") + "   ·   " + suffix,
                12f,
                if (player.optBoolean("ready")) ArcadeUi.GOLD else ArcadeUi.WHITE,
                true
            ))
        }

        if (multiplayerIsHost) {
            addWideButton("SELECT SONG", { chooseMultiplayerSong() }, gold = true)
            addWideButton("DIFFICULTY: " + selectedDifficulty.name, { chooseMultiplayerDifficulty() })
            addWideButton("START BATTLE", {
                multiplayerClient?.send(JSONObject().put("type", "start_battle"))
            })
            pageBody.addView(arcade.text(
                "All players must have the selected song and chart. The battle begins after a shared countdown.",
                9f, ArcadeUi.MUTED
            ))
        } else if (chartPrepared) {
            addWideButton(
                if (multiplayerReady) "NOT READY" else "READY",
                { setMultiplayerReady(!multiplayerReady) },
                gold = !multiplayerReady
            )
        } else if (song != null) {
            pageBody.addView(arcade.text(
                "The Ready button appears after this device finds and checks the matching song and chart.",
                9f, ArcadeUi.MUTED, false, gravity = Gravity.CENTER
            ))
        }
        addWideButton("LEAVE ROOM", { leaveMultiplayer() })
    }

    private fun setMultiplayerReady(ready: Boolean) {
        val key = multiplayerSongJson?.optString("key").orEmpty()
        if (key.isBlank() || multiplayerPreparedKey != key || multiplayerPreparedChart == null) {
            showToast("The selected song and chart are not ready on this device yet.")
            return
        }
        multiplayerReady = ready
        val sent = multiplayerClient?.send(
            JSONObject().put("type", "ready").put("ready", ready).put("song_key", key)
        ) == true
        if (!sent) {
            multiplayerReady = false
            showToast("Could not update readiness. Check the room connection.")
        }
        renderMultiplayerLobby()
    }

    private fun chooseMultiplayerSong() {
        if (!multiplayerIsHost) return
        val tracks = loadLibraryTracks().filter {
            (it.audio != null && it.chart != null) || it.youtube != null
        }
        if (tracks.isEmpty()) {
            showToast("Add playable songs and matching charts to your Collection first.")
            return
        }
        val labels = tracks.map {
            it.title + if (it.youtube != null) "  ·  YOUTUBE" else "  ·  MP3"
        }
        AlertDialog.Builder(this)
            .setTitle("CHOOSE BATTLE SONG")
            .setItems(labels.toTypedArray()) { _, which ->
                val track = tracks[which]
                val song = JSONObject()
                    .put("key", track.key)
                    .put("title", track.title)
                    .put("kind", if (track.youtube != null) "youtube" else "local")
                track.youtube?.let { entry ->
                    song.put("video_id", entry.videoId)
                        .put("url", entry.url)
                        .put("start_seconds", entry.startSeconds)
                }
                // Update the host lobby immediately; the authoritative room_state
                // from the server will confirm or replace this optimistic selection.
                multiplayerSongJson = JSONObject(song.toString())
                multiplayerPreparedTrack = null
                multiplayerPreparedChart = null
                multiplayerPreparedYoutubeTitle = null
                multiplayerPreparedKey = ""
                multiplayerValidatingKey = ""
                multiplayerReady = false
                renderMultiplayerLobby()
                validateMultiplayerSong(song)
                val sent = multiplayerClient?.send(
                    JSONObject().put("type", "select_song")
                        .put("song", song)
                        .put("difficulty", selectedDifficulty.name)
                ) == true
                if (!sent) showToast("Could not send song selection. Check the room connection.")
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun chooseMultiplayerDifficulty() {
        val options = GameDifficulty.entries.map { it.displayName }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("BATTLE DIFFICULTY")
            .setItems(options) { _, which ->
                selectedDifficulty = GameDifficulty.entries[which]
                val song = multiplayerSongJson ?: return@setItems
                val payload = JSONObject()
                    .put("type", "select_song")
                    .put("song", JSONObject(song.toString()))
                    .put("difficulty", selectedDifficulty.name)
                multiplayerClient?.send(payload)
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun startMultiplayerBattle(message: JSONObject) {
        runResultShown = false
        sessionFinished = false
        val track = multiplayerPreparedTrack
        val chart = multiplayerPreparedChart
        val songKey = message.optJSONObject("song")?.optString("key").orEmpty()
        if (track == null || track.key != songKey || chart == null || !multiplayerReady) {
            multiplayerBattleActive = true
            submitMultiplayerFailure()
            return
        }
        selectedDifficulty = runCatching {
            GameDifficulty.valueOf(message.optString("difficulty", "NORMAL"))
        }.getOrDefault(GameDifficulty.NORMAL)
        multiplayerBattleActive = true
        multiplayerResults = null
        multiplayerScheduledStartElapsed = SystemClock.elapsedRealtime() +
            message.optLong("start_delay_ms", 10_000L).coerceIn(4_000L, 30_000L)

        selectedTrack = track
        when {
            track.audio != null && track.chart != null ->
                openLocalSongWithChart(track.audio, track.chart, chart)
            track.youtube != null ->
                openYoutubeEntryWithChart(
                    track.youtube,
                    multiplayerPreparedYoutubeTitle ?: track.title,
                    chart
                )
            else -> submitMultiplayerFailure()
        }
    }


    private fun submitMultiplayerFailure() {
        if (!multiplayerBattleActive || runResultShown) return
        runResultShown = true
        sessionFinished = true
        multiplayerClient?.send(
            JSONObject().put("type", "finish_battle").put("score", 0)
                .put("accuracy", 0).put("max_combo", 0).put("hits", 0)
                .put("misses", 0).put("grade", "D")
        )
        releasePlaybackResources()
        renderMultiplayerWaiting()
    }

    private fun scheduleMultiplayerPlaybackStart() {
        val delay = (multiplayerScheduledStartElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        mainHandler.postDelayed({
            if (!multiplayerBattleActive || isFinishing || isDestroyed) return@postDelayed
            gameView?.onPlaybackResumed()
            if (youtubeMode) {
                youtubeView?.evaluateJavascript(
                    "window.rhythmBattleStartRequested = true; if (window.rhythmPlayer) window.rhythmPlayer.playVideo();",
                    null
                )
            } else {
                exoPlayer?.play()
            }
            refreshPlaybackButton()
        }, delay)
    }

    private fun renderMultiplayerWaiting() {
        openArcadePage("BATTLE COMPLETE") { leaveMultiplayer() }
        pageBody.addView(arcade.text(
            "SCORE SUBMITTED", 18f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ))
        pageBody.addView(arcade.text(
            "Waiting for the other players to finish. The ranking board appears when everyone has submitted a result.",
            11f, ArcadeUi.MUTED, false, gravity = Gravity.CENTER
        ))
        addWideButton("LEAVE ROOM", { leaveMultiplayer() })
    }

    private fun renderMultiplayerResults() {
        openArcadePage("BATTLE RANKING") { leaveMultiplayer() }
        pageBody.addView(arcade.text(
            multiplayerSongJson?.optString("title").orEmpty(),
            14f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ))
        val results = multiplayerResults ?: JSONArray()
        for (index in 0 until results.length()) {
            val result = results.optJSONObject(index) ?: continue
            val card = arcade.card(pageBody, 9, true)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(arcade.text(
                "#" + (index + 1), 18f,
                if (index < 3) ArcadeUi.GOLD else ArcadeUi.MUTED, true
            ), LinearLayout.LayoutParams(dp(42), dp(42)))
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            details.addView(arcade.text(
                result.optString("player_name"), 13f, ArcadeUi.WHITE, true
            ))
            details.addView(arcade.text(
                result.optString("grade") + "  ·  " +
                    "%.1f".format(result.optDouble("accuracy")) +
                    "%  ·  COMBO " + result.optInt("max_combo"),
                9f, ArcadeUi.MUTED
            ))
            row.addView(details, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
            row.addView(arcade.text(
                "%,d".format(result.optInt("score")), 17f, ArcadeUi.WHITE, true
            ))
            card.addView(row)
        }
        if (multiplayerIsHost) {
            addWideButton("RETURN TO ROOM", {
                multiplayerClient?.send(JSONObject().put("type", "return_lobby"))
            }, gold = true)
        } else {
            pageBody.addView(arcade.text(
                "The room host will return everyone to the lobby.",
                10f, ArcadeUi.MUTED, false, gravity = Gravity.CENTER
            ))
        }
        addWideButton("LEAVE ROOM", { leaveMultiplayer() })
    }

    private fun leaveMultiplayer() {
        multiplayerBattleActive = false
        mainHandler.removeCallbacksAndMessages(null)
        multiplayerClient?.disconnect()
        multiplayerClient = null
        multiplayerRoomState = null
        multiplayerSongJson = null
        multiplayerPreparedTrack = null
        multiplayerPreparedChart = null
        multiplayerPreparedYoutubeTitle = null
        multiplayerPreparedKey = ""
        multiplayerValidatingKey = ""
        multiplayerReady = false
        multiplayerIsHost = false
        multiplayerRoomCode = ""
        multiplayerResults = null
        releasePlaybackResources()
        buildHome()
    }

    private fun startTrack(track: LibraryTrack) {
        selectedTrack = track
        when {
            track.audio != null && track.chart != null -> openLocalSong(track.audio, track.chart)
            track.youtube != null -> openYoutubeEntry(track.youtube)
            else -> showToast("This song has no playable chart.")
        }
    }

    private fun buildProfile(tab: Int = 0) {
        openArcadePage("PROFILE") { buildHome() }
        arcade.addTabs(pageBody, listOf("DETAILS", "STATISTICS"), tab) { buildProfile(it) }
        val entries = offlineLeaderboard.entries()
        val points = entries.sumOf { it.score.toLong() }
        val profile = arcade.card(pageBody, 13, true)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(arcade.text("●", 37f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER),
            LinearLayout.LayoutParams(dp(58), dp(58)))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(arcade.text(progress.playerName(), 17f, ArcadeUi.WHITE, true))
        info.addView(arcade.text("%,d Points".format(points), 10f, ArcadeUi.MUTED))
        info.addView(arcade.text(
            "Level " + progress.level() + "  ·  " + progress.levelProgress() + "/1000 XP",
            10f, ArcadeUi.WHITE
        ))
        row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(arcade.button("EDIT", { editPlayerName() }, compact = true))
        profile.addView(row)
        val xp = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = this@MainActivity.progress.levelProgress()
            progressTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.PURPLE)
        }
        profile.addView(xp, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)))
        arcade.addSectionTitle(pageBody, if (tab == 0) "PLAYER INFORMATION" else "STATISTICS")
        val claimedCount = progress.tasks(true).count { it.claimed } +
            progress.tasks(false).count { it.claimed }
        val stats = listOf(
            "GLOBAL RANKING" to "LOCAL ONLY",
            "ACHIEVEMENTS" to "$claimedCount CLAIMED",
            "SONGS PLAYED" to progress.totalRuns().toString(),
            "SONGS IN LIBRARY" to loadLibraryTracks().size.toString(),
            "PERFECT RUNS" to progress.totalPerfectRuns().toString(),
            "BEST COMBO" to progress.bestCombo().toString()
        )
        stats.forEach { (label, value) ->
            val card = arcade.card(pageBody, 8, true)
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            line.addView(arcade.text(label, 11f, ArcadeUi.WHITE, true),
                LinearLayout.LayoutParams(0, dp(30), 1f))
            line.addView(arcade.text(value, 11f, ArcadeUi.WHITE, true))
            card.addView(line)
        }
        if (tab == 1) {
            entries.sortedByDescending { it.score }.take(12).forEach { entry ->
                val card = arcade.card(pageBody, 7, true)
                card.addView(arcade.text(entry.songTitle, 12f, ArcadeUi.WHITE, true))
                card.addView(arcade.text(
                    "%,d  ·  %.1f%%  ·  %s".format(entry.score, entry.accuracy, entry.grade),
                    10f, ArcadeUi.MUTED
                ))
            }
        }
        addWideButton("ACHIEVEMENTS", { buildAchievements(true) })
    }

    private fun editPlayerName() {
        val input = EditText(this).apply {
            setSingleLine(true)
            setText(progress.playerName())
            hint = "Player name"
            setTextColor(ArcadeUi.WHITE)
            setHintTextColor(ArcadeUi.MUTED)
        }
        AlertDialog.Builder(this)
            .setTitle("EDIT PROFILE")
            .setView(input)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("SAVE") { _, _ ->
                val name = input.text.toString().trim()
                progress.setPlayerName(name)
                offlineLeaderboard.setPlayerName(name)
                buildProfile(0)
            }
            .show()
    }

    private fun buildAchievements(daily: Boolean = true) {
        openArcadePage("ACHIEVEMENT") { buildHome() }
        arcade.addTabs(pageBody, listOf("DAILY", "MISSION"), if (daily) 0 else 1) {
            buildAchievements(it == 0)
        }
        progress.tasks(daily).forEach { task ->
            val card = arcade.card(pageBody, 9, true)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(arcade.text("✦", 21f, ArcadeUi.PURPLE, true, gravity = Gravity.CENTER),
                LinearLayout.LayoutParams(dp(42), dp(44)))
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            details.addView(arcade.text(task.title, 11f, ArcadeUi.WHITE, true))
            details.addView(arcade.text(
                task.progress.coerceAtMost(task.target).toString() + " of " + task.target + " Completed",
                9f, ArcadeUi.MUTED
            ))
            row.addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val reward = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            reward.addView(arcade.text("♦ " + task.gems, 10f, ArcadeUi.GOLD, true, gravity = Gravity.CENTER))
            reward.addView(arcade.text("XP " + task.xp, 9f, ArcadeUi.PURPLE, true, gravity = Gravity.CENTER))
            row.addView(reward, LinearLayout.LayoutParams(dp(55), ViewGroup.LayoutParams.WRAP_CONTENT))
            card.addView(row)
            val claimText = when {
                task.claimed -> "COMPLETED"
                task.completed -> "CLAIM REWARD"
                else -> "IN PROGRESS"
            }
            card.addView(arcade.button(
                claimText,
                {
                    if (progress.claimAchievement(task.id)) {
                        showToast("Reward claimed.")
                        buildAchievements(daily)
                    }
                },
                gold = task.completed && !task.claimed,
                compact = true
            ))
        }
    }

    private fun buildChallenge(daily: Boolean = true) {
        openArcadePage("CHALLENGE") { buildHome() }
        arcade.addTabs(pageBody, listOf("DAILY", "MILESTONES"), if (daily) 0 else 1) {
            buildChallenge(it == 0)
        }
        progress.tasks(daily).forEach { task ->
            val card = arcade.card(pageBody, 11, true)
            card.addView(arcade.text(task.title, 13f, ArcadeUi.WHITE, true))
            card.addView(arcade.text(task.description, 10f, ArcadeUi.MUTED))
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = task.target
                progress = task.progress.coerceAtMost(task.target)
                progressTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.PURPLE)
            }
            card.addView(bar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5)
            ).apply { setMargins(0, dp(7), 0, dp(4)) })
            val bottom = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            bottom.addView(arcade.text(
                task.progress.coerceAtMost(task.target).toString() + "/" + task.target,
                10f, ArcadeUi.MUTED, true
            ), LinearLayout.LayoutParams(0, dp(30), 1f))
            bottom.addView(arcade.button(
                when {
                    task.claimed -> "COMPLETED"
                    task.completed -> "CLAIM ♦" + task.gems
                    else -> "IN PROGRESS"
                },
                {
                    if (progress.claimAchievement(task.id)) buildChallenge(daily)
                },
                gold = task.completed && !task.claimed,
                compact = true
            ))
            card.addView(bottom)
        }
    }

    private fun buildOptions() {
        openArcadePage("OPTION") { buildHome() }
        val panel = arcade.card(pageBody, 15, true)
        panel.addView(arcade.text("VOLUME", 13f, ArcadeUi.WHITE, true))
        val volumeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val volumeLabel = arcade.text(progress.volume().toString() + "%", 10f, ArcadeUi.WHITE, true)
        val volume = SeekBar(this).apply {
            max = 100
            progress = this@MainActivity.progress.volume()
            progressTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.PURPLE)
            thumbTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    this@MainActivity.progress.setVolume(value)
                    volumeLabel.text = value.toString() + "%"
                    applyVolume()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        volumeRow.addView(volume, LinearLayout.LayoutParams(0, dp(38), 1f))
        volumeRow.addView(volumeLabel, LinearLayout.LayoutParams(dp(45), dp(38)))
        panel.addView(volumeRow)

        val currentSpacing = progress.chartBubbleSpacing()
        val spacingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val spacingValue = arcade.text("%.0f%%".format(currentSpacing * 100f), 13f, ArcadeUi.WHITE, true)
        val spacingSeek = SeekBar(this).apply {
            max = 200
            progress = ((currentSpacing - 1.00f) * 100f).toInt().coerceIn(0, 200)
            progressTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.PURPLE)
            thumbTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    val spacing = 1.00f + value / 100f
                    this@MainActivity.progress.setChartBubbleSpacing(spacing)
                    gameView?.setChartBubbleSpacing(spacing)
                    spacingValue.text = "%.0f%%".format(spacing * 100f)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        panel.addView(arcade.text("CHART BUBBLE SPACING", 14f, ArcadeUi.WHITE, true))
        spacingRow.addView(spacingSeek, LinearLayout.LayoutParams(0, dp(42), 1f))
        spacingRow.addView(spacingValue, LinearLayout.LayoutParams(dp(52), dp(42)))
        panel.addView(spacingRow)
        panel.addView(arcade.text("TIGHT  ←                              →  WIDE", 11f, ArcadeUi.MUTED))

        val currentBubbleSize = progress.bubbleSize()
        val bubbleSizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bubbleSizeValue = arcade.text(
            "%.0f%%".format(currentBubbleSize * 100f), 13f, ArcadeUi.WHITE, true
        )
        val bubbleSizeSeek = SeekBar(this).apply {
            max = 50
            progress = ((currentBubbleSize - 0.50f) * 100f).toInt().coerceIn(0, 50)
            progressTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.PURPLE)
            thumbTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    val size = 0.50f + value / 100f
                    this@MainActivity.progress.setBubbleSize(size)
                    gameView?.setBubbleSize(size)
                    bubbleSizeValue.text = "%.0f%%".format(size * 100f)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        panel.addView(arcade.text("BUBBLE SIZE", 14f, ArcadeUi.WHITE, true))
        bubbleSizeRow.addView(bubbleSizeSeek, LinearLayout.LayoutParams(0, dp(42), 1f))
        bubbleSizeRow.addView(bubbleSizeValue, LinearLayout.LayoutParams(dp(52), dp(42)))
        panel.addView(bubbleSizeRow)
        panel.addView(arcade.text("SMALLER  ←                              →  MAX", 11f, ArcadeUi.MUTED))

        fun addToggle(label: String, initial: Boolean, changed: (Boolean) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            row.addView(arcade.text(label, 12f, ArcadeUi.WHITE, true),
                LinearLayout.LayoutParams(0, dp(35), 1f))
            row.addView(Switch(this).apply {
                isChecked = initial
                setOnCheckedChangeListener { _, value -> changed(value) }
            })
            panel.addView(row)
        }
        addToggle("VIBRATE", progress.vibrateEnabled()) {
            progress.setVibrateEnabled(it)
            applyCurrentGameOptions()
        }
        addToggle("EFFECT", progress.effectsEnabled()) {
            progress.setEffectsEnabled(it)
            applyCurrentGameOptions()
        }
        addToggle("HD GRAPHIC", progress.hdGraphicsEnabled()) {
            progress.setHdGraphicsEnabled(it)
            applyCurrentGameOptions()
        }
        addToggle("SHAKE/SLASH", progress.shakeSlashEnabled()) {
            progress.setShakeSlashEnabled(it)
            applyCurrentGameOptions()
        }
        val lang = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        lang.addView(arcade.text("LANGUAGE", 12f, ArcadeUi.WHITE, true),
            LinearLayout.LayoutParams(0, dp(36), 1f))
        lang.addView(arcade.text("ENGLISH  ▾", 11f, ArcadeUi.MUTED, true).apply {
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("LANGUAGE")
                    .setMessage("English is the only language currently included.")
                    .setPositiveButton("OK", null).show()
            }
        })
        panel.addView(lang)
        addPairButtons("CALIBRATION", { showCalibrationDialog() }, "TUTORIAL", { showTutorial() })
        addPairButtons("EDIT PROFILE", { buildProfile() }, "ACHIEVEMENT", { buildAchievements(true) })
        pageBody.addView(arcade.text(
            "ANDROID EDITION  ·  OFFLINE SINGLE PLAYER",
            9f, ArcadeUi.MUTED, false, gravity = Gravity.END
        ))
    }

    private fun showCalibrationDialog() {
        val offsetText = TextView(this).apply {
            text = "Timing offset: " + "%+.0f".format(timingOffset * 1000) + " ms"
            textSize = 15f
            setTextColor(ArcadeUi.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val seek = SeekBar(this).apply {
            max = 60
            progress = ((timingOffset + 0.30) * 100).toInt().coerceIn(0, 60)
            progressTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.PURPLE)
            thumbTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    timingOffset = value / 100.0 - 0.30
                    offsetText.text = "Timing offset: " + "%+.0f".format(timingOffset * 1000) + " ms"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), dp(4))
            addView(offsetText)
            addView(seek)
        }
        AlertDialog.Builder(this)
            .setTitle("CALIBRATION")
            .setMessage("Adjust hit timing to match your display and audio output.")
            .setView(content)
            .setNegativeButton("CANCEL", null)
            .setNeutralButton("RESET") { _, _ ->
                timingOffset = 0.0
                saveTimingOffset()
                gameView?.setTimingOffset(timingOffset)
            }
            .setPositiveButton("SAVE") { _, _ ->
                saveTimingOffset()
                gameView?.setTimingOffset(timingOffset)
            }
            .show()
    }

    private fun showTutorial() {
        AlertDialog.Builder(this)
            .setTitle("HOW TO PLAY")
            .setMessage(
                "Choose a song, difficulty and speed. Tap a lane when its bubble reaches the glowing line. " +
                    "Use two or three fingers for chords. Keep a finger down through a hold ribbon. " +
                    "Build a combo for x2 at 10, x4 at 25 and x8 at 50. A miss resets the multiplier."
            )
            .setPositiveButton("GOT IT", null)
            .show()
    }

    private fun buildShop(tab: Int = 0) {
        openArcadePage("SHOP") { buildHome() }
        arcade.addTabs(pageBody, listOf("FEATURE", "CHART", "ITEM"), tab) { buildShop(it) }
        when (tab) {
            0 -> {
                val feature = arcade.card(pageBody, 15, true)
                feature.addView(arcade.text("YOUR MUSIC COLLECTION", 15f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER))
                feature.addView(arcade.text(
                    loadLibraryTracks().size.toString() + " CHARTED TRACKS READY",
                    10f, ArcadeUi.MUTED, true, gravity = Gravity.CENTER
                ))
                feature.addView(arcade.button("OPEN COLLECTION", { buildSongbook(0) }, gold = true))
                arcade.addSectionTitle(pageBody, "FEATURED THEMES")
                addThemeCards(pageBody)
            }
            1 -> {
                arcade.addSectionTitle(pageBody, "CHARTS IN YOUR LIBRARY")
                val tracks = loadLibraryTracks()
                if (tracks.isEmpty()) {
                    val card = arcade.card(pageBody, 15, true)
                    card.addView(arcade.text("NO CHARTS FOUND", 14f, ArcadeUi.WHITE, true))
                    card.addView(arcade.text(
                        "Choose a music folder containing MP3/chart pairs or YouTube entries.",
                        11f, ArcadeUi.MUTED
                    ))
                } else {
                    tracks.forEach { track ->
                        val card = arcade.card(pageBody, 8, true)
                        card.addView(arcade.text(track.title, 12f, ArcadeUi.WHITE, true))
                        card.addView(arcade.text(track.subtitle, 9f, ArcadeUi.MUTED))
                        card.addView(arcade.button("OPEN SONG", { buildDifficulty(track) }, compact = true))
                    }
                }
            }
            else -> {
                arcade.addSectionTitle(pageBody, "THEME COLLECTION")
                addThemeCards(pageBody)
            }
        }
        pageBody.addView(arcade.text(
            "LOCAL CONTENT ONLY · NO PURCHASES OR ONLINE DOWNLOADS",
            9f, ArcadeUi.MUTED, true, gravity = Gravity.CENTER
        ))
    }

    private fun addThemeCards(parent: LinearLayout) {
        GameTheme.entries.forEach { theme ->
            val card = arcade.card(parent, 8, true)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val swatch = View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(theme.accent, theme.backgroundBottom)
                ).apply {
                    cornerRadius = dp(6).toFloat()
                    setStroke(dp(1), 0xFFB6A2C8.toInt())
                }
            }
            row.addView(swatch, LinearLayout.LayoutParams(dp(56), dp(40)))
            row.addView(arcade.text(theme.displayName, 13f, ArcadeUi.WHITE, true),
                LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                    setMargins(dp(10), 0, 0, 0)
                })
            card.addView(row)
            card.addView(arcade.button(
                if (progress.theme() == theme) "EQUIPPED" else "EQUIP FREE",
                {
                    progress.setTheme(theme)
                    selectedTheme = theme
                    applyCurrentGameOptions()
                    buildShop(2)
                },
                gold = progress.theme() != theme,
                compact = true
            ))
        }
    }

    private fun applyVolume() {
        val value = progress.volume() / 100f
        exoPlayer?.volume = value
        youtubeView?.evaluateJavascript(
            "window.rhythmPlayer && window.rhythmPlayer.setVolume(" + progress.volume() + ");",
            null
        )
    }

    private fun applyCurrentGameOptions() {
        gameView?.applyVisualOptions(
            progress.theme(),
            progress.effectsEnabled(),
            progress.hdGraphicsEnabled(),
            progress.vibrateEnabled(),
            progress.shakeSlashEnabled(),
            progress.chartBubbleSpacing(),
            progress.bubbleSize()
        )
        applyVolume()
    }

    private fun saveTimingOffset() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putFloat(TIMING_OFFSET, timingOffset.toFloat())
            .apply()
    }

    private fun randomSong() {
        val tracks = loadLibraryTracks()
        if (tracks.isEmpty()) {
            showToast("Add songs to your collection first.")
            buildSongbook(0)
            return
        }
        val next = tracks.filter { it.key != selectedTrack?.key }.randomOrNull() ?: tracks.random()
        startTrack(next)
    }

    private fun showMessages() {
        AlertDialog.Builder(this)
            .setTitle("MESSAGES")
            .setMessage("No new messages. Online mail and multiplayer invitations are not included.")
            .setPositiveButton("CLOSE", null)
            .show()
    }

    private fun chooseLibraryFolder() {
        AlertDialog.Builder(this)
            .setTitle("Connect Google Drive")
            .setMessage(
                "In the Android folder picker, open Google Drive, then My Drive → Rhythm files, " +
                    "and tap Use this folder. RhythmGame only requests read access. " +
                    "You can refresh the collection later to load updated playlist and chart files."
            )
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("OPEN FOLDER PICKER") { _, _ -> launchLibraryFolderPicker() }
            .show()
    }

    private fun launchLibraryFolderPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
            // Reopen the previously selected cloud folder when changing sources.
            libraryTreeUri?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
        }
        startActivityForResult(intent, PICK_LIBRARY_FOLDER)
    }

    @Deprecated("The Android document-tree picker result is handled here for API 26+.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_LIBRARY_FOLDER || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val readFlag = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (readFlag == 0) {
            showToast("Google Drive did not grant read access. Please select the folder again.")
            return
        }

        val folder = try {
            DocumentFile.fromTreeUri(this, uri)
        } catch (error: Exception) {
            null
        }
        if (folder == null || !folder.isDirectory || !folder.canRead()) {
            showToast("The selected folder cannot be read. Choose the Rhythm files folder itself.")
            return
        }

        val files = try {
            folder.listFiles()
        } catch (error: Exception) {
            showToast("Could not list the selected folder: " + (error.message ?: "access failed"))
            return
        }

        try {
            contentResolver.takePersistableUriPermission(uri, readFlag)
        } catch (error: SecurityException) {
            showToast("Folder access was not persistent. Please select it again.")
            return
        }

        val previousUri = libraryTreeUri
        if (previousUri != null && previousUri != uri) {
            try {
                contentResolver.releasePersistableUriPermission(
                    previousUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // The old provider may already have revoked its grant.
            }
        }

        libraryTreeUri = uri
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(LIBRARY_URI, uri.toString()).apply()

        val hasPlaylist = files.any {
            it.isFile && it.name.equals("youtube_videos.txt", ignoreCase = true)
        }
        val chartCount = files.count {
            it.isFile && it.name.orEmpty().endsWith(".json", ignoreCase = true)
        }
        val folderName = folder.name ?: "selected folder"
        val status = if (hasPlaylist) {
            "Connected to $folderName. Found youtube_videos.txt and $chartCount chart JSON file(s)."
        } else {
            "Connected to $folderName, but youtube_videos.txt was not found. Check that you selected the Rhythm files folder."
        }
        schedulePeriodicDriveSync()
        buildSongbook(0, requestAutoSync = false)
        syncDriveLibrary(force = true, notify = true)
        showToast(status)
    }

    private fun libraryFolder(): DocumentFile? {
        val uri = libraryTreeUri ?: return null
        return DocumentFile.fromTreeUri(this, uri)
    }

    private fun findLocalChart(
        audio: DocumentFile,
        files: List<DocumentFile>
    ): DocumentFile? {
        val name = audio.name ?: return null
        val stem = name.removeSuffixIgnoreCase(".mp3")
        val preferred = "$stem.chart.json"
        val fallback = "$stem.json"
        return files.firstOrNull { it.name.equals(preferred, true) }
            ?: files.firstOrNull { it.name.equals(fallback, true) }
    }

    private fun readDocumentText(file: DocumentFile): String {
        return contentResolver.openInputStream(file.uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } ?: throw IllegalStateException("Could not open ${file.name}.")
    }

    private fun openLocalSong(audio: DocumentFile, chartFile: DocumentFile) {
        try {
            openLocalSongWithChart(audio, chartFile, ChartLoader.parse(readDocumentText(chartFile)))
        } catch (error: Exception) {
            showToast("Could not load song: " + error.message)
            submitMultiplayerFailure()
        }
    }

    private fun openLocalSongWithChart(
        audio: DocumentFile,
        chartFile: DocumentFile,
        chart: RhythmChart
    ) {
        releasePlaybackResources()
        currentLocalAudio = audio
        currentLocalChart = chartFile
        currentYoutubeEntry = null
        runResultShown = false
        sessionFinished = false
        try {
            val player = ExoPlayer.Builder(this).build()
            player.setMediaItem(MediaItem.fromUri(audio.uri))
            player.setPlaybackParameters(PlaybackParameters(playbackSpeed))
            player.volume = progress.volume() / 100f
            player.prepare()
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    showToast("Audio error: " + error.errorCodeName)
                    submitMultiplayerFailure()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        gameView?.finishRun()
                    }
                }
            })
            exoPlayer = player
            timingOffset = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getFloat(TIMING_OFFSET, 0f).toDouble()
            youtubeMode = false
            sessionTitle = audio.name.orEmpty().removeSuffixIgnoreCase(".mp3")
            buildGameScreen(chart, null)
        } catch (error: Exception) {
            showToast("Could not load song: " + error.message)
            submitMultiplayerFailure()
        }
    }

    private fun promptYoutubeUrl() {
        val input = EditText(this).apply {
            hint = "https://youtu.be/VIDEO_ID"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Add a YouTube video")
            .setMessage("The matching chart JSON must be in the selected library folder.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Load") { _, _ ->
                val url = input.text.toString().trim()
                val id = youtubeVideoId(url)
                if (id == null) {
                    showToast("Enter a valid YouTube video URL.")
                } else {
                    openYoutubeEntry(YoutubeEntry(id, url))
                }
            }
            .show()
    }

    private fun youtubeVideoId(rawUrl: String): String? {
        return try {
            val uri = Uri.parse(rawUrl.trim())
            val host = (uri.host ?: "").lowercase()
            val parts = uri.pathSegments
            val candidate = when {
                host == "youtu.be" || host == "www.youtu.be" -> parts.firstOrNull().orEmpty()
                host.endsWith("youtube.com") || host.endsWith("youtube-nocookie.com") -> {
                    if (uri.path == "/watch") uri.getQueryParameter("v").orEmpty()
                    else if (parts.size >= 2 && parts[0] in setOf("embed", "shorts", "live", "v")) {
                        parts[1]
                    } else ""
                }
                else -> ""
            }
            candidate.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseYoutubePlaylist(contents: String): List<YoutubeEntry> {
        val result = mutableListOf<YoutubeEntry>()
        val seen = mutableSetOf<String>()
        contents.lineSequence().forEachIndexed { index, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val fields = line.split("|").map { it.trim() }
            var title: String? = null
            var url = ""
            var start = 0.0
            try {
                when (fields.size) {
                    1 -> url = fields[0]
                    2 -> {
                        if (youtubeVideoId(fields[0]) != null) {
                            url = fields[0]
                            start = fields[1].toDouble()
                        } else {
                            title = fields[0]
                            url = fields[1]
                        }
                    }
                    3 -> {
                        title = fields[0]
                        url = fields[1]
                        start = fields[2].toDouble()
                    }
                    else -> error("Use one, two, or three fields separated by |.")
                }
                val id = youtubeVideoId(url) ?: error("Invalid YouTube URL.")
                require(start.isFinite() && start >= 0.0) {
                    "Start time must be a non-negative number."
                }
                if (!title.isNullOrBlank() && seen.add(id)) {
                    result += YoutubeEntry(id, url, title.trim(), start)
                } else if (title.isNullOrBlank() && seen.add(id)) {
                    result += YoutubeEntry(id, url, null, start)
                }
            } catch (error: Exception) {
                throw IllegalArgumentException("Line ${index + 1}: ${error.message}", error)
            }
        }
        return result
    }

    private fun promptForTitle(entry: YoutubeEntry): String {
        if (!entry.titleOverride.isNullOrBlank()) return entry.titleOverride
        val encoded = URLEncoder.encode(entry.url, "UTF-8")
        val endpoint = URL("https://www.youtube.com/oembed?url=$encoded&format=json")
        val connection = endpoint.openConnection() as HttpURLConnection
        connection.connectTimeout = 6000
        connection.readTimeout = 6000
        connection.setRequestProperty("User-Agent", "RhythmGame-Android/0.1")
        return try {
            connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                JSONObject(it.readText()).optString("title", "")
            }.ifBlank { "YouTube video (${entry.videoId})" }
        } finally {
            connection.disconnect()
        }
    }

    private fun safeChartStem(title: String): String {
        val invalid = "<>:\"/\\|?*"
        val cleaned = title.filter { it >= ' ' && it != '\u007f' && it !in invalid }
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ' ')
            .take(160)
            .trimEnd('.', ' ')
        return cleaned.ifBlank { "YouTube video" }
    }

    private fun readYoutubeChartText(title: String): String {
        val stem = safeChartStem(title)
        val candidates = listOf("$stem.chart.json", "$stem.json")

        // Prefer files imported from Drive, then fall back to the copy packaged
        // inside the APK. This gives a working starter chart library offline.
        candidates.forEach { name ->
            DriveLibraryCache.cachedFile(this, name)?.let {
                return it.readText(Charsets.UTF_8)
            }
        }
        candidates.forEach { name ->
            readBundledLibraryText(name)?.let { return it }
        }

        // Fallback supports first launch before the initial background sync ends.
        val folder = libraryFolder()
            ?: throw IllegalStateException(
                "No local chart is cached for '$title'. Connect Google Drive and sync the library first."
            )
        val files = folder.listFiles().filter { it.isFile }
        val remoteChart = candidates.firstNotNullOfOrNull { expected ->
            files.firstOrNull { it.name.equals(expected, true) }
        } ?: throw IllegalStateException(
            "No chart found for '$title'. Expected ${candidates.joinToString(" or ")}. " +
                "Add a title override to youtube_videos.txt if the chart uses another name."
        )
        return readDocumentText(remoteChart)
    }

    private fun openYoutubeEntry(entry: YoutubeEntry) {
        releasePlaybackResources()
        currentLocalAudio = null
        currentLocalChart = null
        currentYoutubeEntry = entry
        runResultShown = false
        sessionFinished = false
        Toast.makeText(this, "Resolving YouTube title and chart…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val title = try {
                    entry.titleOverride ?: promptForTitle(entry)
                } catch (_: Exception) {
                    entry.titleOverride ?: "YouTube video (${entry.videoId})"
                }
                val chart = ChartLoader.parse(readYoutubeChartText(title))
                runOnUiThread { openYoutubeEntryWithChart(entry, title, chart) }
            } catch (error: Exception) {
                runOnUiThread {
                    showToast(error.message ?: "Could not load the YouTube chart.")
                    submitMultiplayerFailure()
                }
            }
        }.start()
    }

    private fun openYoutubeEntryWithChart(
        entry: YoutubeEntry,
        title: String,
        chart: RhythmChart
    ) {
        releasePlaybackResources()
        currentLocalAudio = null
        currentLocalChart = null
        currentYoutubeEntry = entry
        runResultShown = false
        sessionFinished = false
        youtubeMode = true
        youtubeStartSeconds = entry.startSeconds
        youtubePosition = entry.startSeconds
        youtubePositionReceivedAt = SystemClock.elapsedRealtime()
        youtubePlayerState = -1
        youtubeErrorCode = -1
        timingOffset = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getFloat(TIMING_OFFSET, 0f).toDouble()
        sessionTitle = title
        buildGameScreen(chart, entry)
    }

    private fun buildGameScreen(chart: RhythmChart, entry: YoutubeEntry?) {
        youtubeMode = entry != null
        val stage = FrameLayout(this)
        stage.setBackgroundColor(Color.BLACK)

        val view = RhythmGameView(
            this,
            chart,
            playbackSeconds = { currentPlaybackSeconds() },
            isPlaying = { currentPlaybackIsPlaying() },
            difficulty = selectedDifficulty
        )
        view.setTimingOffset(timingOffset)
        view.applyVisualOptions(
            progress.theme(),
            progress.effectsEnabled(),
            progress.hdGraphicsEnabled(),
            progress.vibrateEnabled(),
            progress.shakeSlashEnabled(),
            progress.chartBubbleSpacing(),
            progress.bubbleSize()
        )
        view.setOnMenuClickListener { showGameMenu() }
        view.setOnRunFinishedListener { summary -> onRunFinished(summary) }
        gameView = view
        var updateYoutubePopupPlacement: (() -> Unit)? = null
        stage.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        if (entry != null) {
            val web = WebView(this)
            youtubeView = web
            val refreshPopupPlacement: () -> Unit = {
                stage.post {
                    if (web.height > 0 && view.height > 0) {
                        val videoLocation = IntArray(2)
                        val gameLocation = IntArray(2)
                        web.getLocationOnScreen(videoLocation)
                        view.getLocationOnScreen(gameLocation)
                        val webBottomInGame = videoLocation[1] + web.height - gameLocation[1]
                        view.setMultiplierPopupSafeTop((webBottomInGame + dp(12)).toFloat())
                    }
                }
            }
            updateYoutubePopupPlacement = refreshPopupPlacement
            stage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                refreshPopupPlacement()
            }
            web.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                refreshPopupPlacement()
            }
            web.setBackgroundColor(Color.BLACK)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.mediaPlaybackRequiresUserGesture = false
            web.settings.cacheMode = WebSettings.LOAD_DEFAULT
            web.webChromeClient = WebChromeClient()
            web.webViewClient = object : WebViewClient() {
                override fun onReceivedError(
                    view: WebView,
                    request: android.webkit.WebResourceRequest,
                    error: android.webkit.WebResourceError
                ) {
                    if (request.isForMainFrame) {
                        showToast("YouTube page failed to load: " + error.description)
                    }
                }
            }
            web.addJavascriptInterface(YoutubeBridge(), "AndroidRhythmGame")

            val videoFrame = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(7).toFloat()
                    setStroke(dp(2), 0xFF8CAFD0.toInt())
                }
                setPadding(dp(3), dp(3), dp(3), dp(3))
                clipToOutline = true
            }
            videoFrame.addView(
                web,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            val videoWidth = (resources.displayMetrics.widthPixels * 0.64f).toInt()
            val videoHeight = (videoWidth * 9f / 16f).toInt()

            // One cabinet surround encloses both the score header and the YouTube screen.
            // The score remains rendered by the game view beneath this transparent frame.
            val cabinetFrame = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    setColor(0x180B1B30)
                    cornerRadius = dp(13).toFloat()
                    setStroke(dp(4), 0xFF829FBD.toInt())
                }
                setPadding(dp(5), dp(5), dp(5), dp(5))
                clipToOutline = true
                elevation = dp(9).toFloat()
            }
            cabinetFrame.addView(
                videoFrame,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    videoHeight,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply {
                    topMargin = dp(40)
                }
            )
            val cabinetWidth = (resources.displayMetrics.widthPixels * 0.68f).toInt()
            val cabinetHeight = videoHeight + dp(48)
            val cabinetParams = FrameLayout.LayoutParams(
                cabinetWidth,
                cabinetHeight,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(14)
            }
            stage.addView(cabinetFrame, cabinetParams)
            cabinetFrame.bringToFront()
            web.loadDataWithBaseURL(
                "https://rhythmgame.app/",
                youtubeHtml(entry.videoId, entry.startSeconds, autoStart = !multiplayerBattleActive),
                "text/html",
                "UTF-8",
                null
            )
        }

        setContentView(stage)
        applyImmersiveMode()
        updateYoutubePopupPlacement?.invoke()
        if (multiplayerBattleActive) {
            scheduleMultiplayerPlaybackStart()
        } else if (entry == null) {
            gameView?.onPlaybackResumed()
            exoPlayer?.play()
        }
        refreshPlaybackButton()
    }

    private fun showGameMenu() {
        if (multiplayerBattleActive) {
            showToast("Pausing is disabled during an online battle.")
            return
        }
        if (currentPlaybackIsPlaying()) togglePlayback()

        var dialog: AlertDialog? = null
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(16))
            background = GradientDrawable().apply {
                setColor(ArcadeUi.PANEL)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(2), ArcadeUi.PURPLE)
            }
            elevation = dp(12).toFloat()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(arcade.text("PAUSED", 23f, ArcadeUi.WHITE, true),
            LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(arcade.button("✕", { dialog?.dismiss() }, compact = true),
            LinearLayout.LayoutParams(dp(48), dp(42)))
        content.addView(header)
        content.addView(View(this).apply {
            setBackgroundColor(0x665E426F)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        content.addView(arcade.text(
            sessionTitle.ifBlank { "RHYTHM GAME" }.uppercase(),
            13f, ArcadeUi.MUTED, true, gravity = Gravity.CENTER
        ).apply {
            setPadding(0, dp(8), 0, dp(5))
        })

        val timingValue = arcade.text(
            "TIMING OFFSET  %+.0f MS".format(timingOffset * 1000.0),
            12f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        )
        content.addView(timingValue, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(36)
        ))
        val timingActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        timingActions.addView(arcade.button("−10 MS", {
            adjustTiming(-0.01)
            timingValue.text = "TIMING OFFSET  %+.0f MS".format(timingOffset * 1000.0)
        }, compact = true), LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            setMargins(dp(3), 0, dp(3), dp(4))
        })
        timingActions.addView(arcade.button("+10 MS", {
            adjustTiming(0.01)
            timingValue.text = "TIMING OFFSET  %+.0f MS".format(timingOffset * 1000.0)
        }, compact = true), LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            setMargins(dp(3), 0, dp(3), dp(4))
        })
        content.addView(timingActions)

        fun addAction(label: String, gold: Boolean = false, action: () -> Unit) {
            content.addView(arcade.button(label, {
                dialog?.dismiss()
                action()
            }, gold = gold), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(49)
            ).apply {
                setMargins(0, dp(4), 0, dp(4))
            })
        }

        addAction("RESUME", gold = true) { togglePlayback() }
        addAction("RESTART SONG") { restartPlayback() }
        addAction("BACK TO COLLECTION") { leaveGame() }
        addAction("MAIN MENU") {
            releasePlaybackResources()
            buildHome()
        }

        val pauseDialog = AlertDialog.Builder(this).setView(content).create()
        dialog = pauseDialog
        pauseDialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
        })
        pauseDialog.show()
        pauseDialog.setCanceledOnTouchOutside(true)
        pauseDialog.window?.setLayout(
            minOf(resources.displayMetrics.widthPixels - dp(32), dp(420)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun currentPlaybackSeconds(): Double {
        if (!youtubeMode) return (exoPlayer?.currentPosition ?: 0L) / 1000.0

        val elapsed = if (youtubePlayerState == 1) {
            ((SystemClock.elapsedRealtime() - youtubePositionReceivedAt) / 1000.0)
                .coerceIn(0.0, 0.20)
        } else {
            0.0
        }
        return max(0.0, youtubePosition + elapsed - youtubeStartSeconds)
    }

    private fun currentPlaybackIsPlaying(): Boolean {
        if (!youtubeMode) return exoPlayer?.isPlaying == true
        val stale = SystemClock.elapsedRealtime() - youtubePositionReceivedAt > 550L
        return youtubePlayerState == 1 && !stale
    }

    private fun togglePlayback() {
        if (!youtubeMode) {
            val player = exoPlayer ?: return
            if (player.isPlaying) {
                gameView?.onPlaybackPaused()
                player.pause()
            } else {
                if (sessionFinished || player.playbackState == Player.STATE_ENDED) {
                    restartPlayback()
                    return
                }
                gameView?.onPlaybackResumed()
                player.play()
            }
        } else {
            if (currentPlaybackIsPlaying()) {
                gameView?.onPlaybackPaused()
                youtubeView?.evaluateJavascript("window.rhythmPlayer && window.rhythmPlayer.pauseVideo();", null)
            } else {
                if (sessionFinished) {
                    restartPlayback()
                    return
                }
                gameView?.onPlaybackResumed()
                youtubeView?.evaluateJavascript("window.rhythmPlayer && window.rhythmPlayer.playVideo();", null)
            }
        }
        refreshPlaybackButton()
    }

    private fun restartPlayback() {
        gameView?.resetRun()
        sessionFinished = false
        if (!youtubeMode) {
            exoPlayer?.seekTo(0)
            exoPlayer?.play()
        } else {
            youtubePosition = youtubeStartSeconds
            youtubePositionReceivedAt = SystemClock.elapsedRealtime()
            youtubeView?.evaluateJavascript(
                "if (window.rhythmPlayer) { window.rhythmPlayer.seekTo(${youtubeStartSeconds}, true); window.rhythmPlayer.playVideo(); }",
                null
            )
        }
        gameView?.onPlaybackResumed()
        refreshPlaybackButton()
    }

    private fun adjustTiming(step: Double) {
        timingOffset = (timingOffset + step).coerceIn(-0.30, 0.30)
        gameView?.setTimingOffset(timingOffset)
        saveTimingOffset()
    }

    private fun refreshPlaybackButton() {
        gameView?.invalidate()
    }

    private fun youtubeHtml(
        videoId: String,
        startSeconds: Double,
        autoStart: Boolean = true
    ): String {
        val idJson = JSONObject.quote(videoId)
        val startJson = startSeconds.toString()
        val speedJson = playbackSpeed.toString()
        val volumeJson = progress.volume().toString()
        val autoStartJson = autoStart.toString()
        return """
            <!doctype html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
              <style>
                html, body, #player { margin:0; padding:0; width:100%; height:100%;
                  overflow:hidden; background:#000; }
              </style>
            </head>
            <body>
              <div id="player"></div>
              <script>
                const VIDEO_ID = __VIDEO_ID__;
                const START_SECONDS = __START_SECONDS__;
                const PLAYBACK_SPEED = __PLAYBACK_SPEED__;
                const INITIAL_VOLUME = __INITIAL_VOLUME__;
                const AUTO_START = __AUTO_START__;
                window.rhythmPlayer = null;
                function sendState() {
                  try {
                    if (!window.rhythmPlayer || !window.AndroidRhythmGame) return;
                    const position = window.rhythmPlayer.getCurrentTime() || 0;
                    const state = window.rhythmPlayer.getPlayerState();
                    window.AndroidRhythmGame.onPlayerState(position, state, -1);
                  } catch (e) {}
                }
                function onYouTubeIframeAPIReady() {
                  window.rhythmPlayer = new YT.Player('player', {
                    width: '100%', height: '100%', videoId: VIDEO_ID,
                    playerVars: {
                      autoplay: AUTO_START ? 1 : 0, controls: 0, disablekb: 1, fs: 0,
                      playsinline: 1, rel: 0, iv_load_policy: 3,
                      enablejsapi: 1, origin: window.location.origin,
                      start: Math.floor(START_SECONDS)
                    },
                    events: {
                      onReady: function(event) {
                        event.target.setVolume(INITIAL_VOLUME);
                        event.target.setPlaybackRate(PLAYBACK_SPEED);
                        event.target.seekTo(START_SECONDS, true);
                        if (AUTO_START || window.rhythmBattleStartRequested) event.target.playVideo();
                        sendState();
                      },
                      onStateChange: function() { sendState(); },
                      onError: function(event) {
                        if (window.AndroidRhythmGame) {
                          window.AndroidRhythmGame.onPlayerState(0, -1, Number(event.data));
                        }
                      },
                      onAutoplayBlocked: function() { sendState(); }
                    }
                  });
                }
                window.onYouTubeIframeAPIReady = onYouTubeIframeAPIReady;
                const api = document.createElement('script');
                api.src = 'https://www.youtube.com/iframe_api';
                document.head.appendChild(api);
                setInterval(sendState, 70);
              </script>
            </body>
            </html>
        """.trimIndent()
            .replace("__VIDEO_ID__", idJson)
            .replace("__START_SECONDS__", startJson)
            .replace("__PLAYBACK_SPEED__", speedJson)
            .replace("__INITIAL_VOLUME__", volumeJson)
            .replace("__AUTO_START__", autoStartJson)
    }

    private inner class YoutubeBridge {
        @JavascriptInterface
        fun onPlayerState(positionSeconds: Double, state: Int, errorCode: Int) {
            runOnUiThread {
                if (!youtubeMode) return@runOnUiThread
                if (positionSeconds.isFinite() && positionSeconds >= 0.0) {
                    youtubePosition = positionSeconds
                }
                youtubePositionReceivedAt = SystemClock.elapsedRealtime()
                youtubePlayerState = state
                youtubeErrorCode = errorCode
                if (state == 0 && !sessionFinished) {
                    sessionFinished = true
                    gameView?.finishRun()
                }
                if (errorCode >= 0) {
                    showToast(when (errorCode) {
                        2 -> "YouTube rejected this video ID."
                        5 -> "YouTube could not decode this video."
                        100 -> "This video is private, deleted or unavailable."
                        101, 150 -> "The video owner does not allow embedding."
                        153 -> "YouTube could not verify the player origin."
                        else -> "YouTube player error $errorCode."
                    })
                    if (multiplayerBattleActive) submitMultiplayerFailure()
                }
                refreshPlaybackButton()
                gameView?.invalidate()
            }
        }
    }

    private fun leaveGame() {
        releasePlaybackResources()
        buildSongbook(0)
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        youtubeView?.onResume()
        refreshPlaybackButton()
        if (!youtubeMode && libraryTreeUri != null) {
            schedulePeriodicDriveSync()
            syncDriveLibrary(force = false, notify = false)
        }
    }

    override fun onPause() {
        if (youtubeMode) {
            youtubeView?.evaluateJavascript("window.rhythmPlayer && window.rhythmPlayer.pauseVideo();", null)
            gameView?.onPlaybackPaused()
        } else if (exoPlayer?.isPlaying == true) {
            gameView?.onPlaybackPaused()
            exoPlayer?.pause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        multiplayerClient?.disconnect()
        multiplayerClient = null
        youtubeView?.let {
            it.stopLoading()
            it.removeJavascriptInterface("AndroidRhythmGame")
            it.destroy()
        }
        youtubeView = null
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }
}

private fun String.removeSuffixIgnoreCase(suffix: String): String {
    return if (endsWith(suffix, ignoreCase = true)) dropLast(suffix.length) else this
}
