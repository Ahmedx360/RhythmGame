package com.ahmedx360.rhythmgame

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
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
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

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
    }

    private var libraryTreeUri: Uri? = null
    private var currentArcadePage = "HOME"
    private var currentCollectionTab = 0
    private var currentCollectionMessage: String? = null
    private var driveSyncInProgress = false
    private var pendingForcedDriveSync = false
    private var lastDriveSyncAttemptMs = 0L
    private lateinit var host: ScreenHost
    private var backAction: (() -> Unit)? = null
    private val openDialogs = mutableSetOf<Dialog>()
    private val libraryExecutor = Executors.newSingleThreadExecutor()
    private var trackCache: List<LibraryTrack>? = null
    private val trackWaiters = mutableListOf<(List<LibraryTrack>) -> Unit>()
    private var tracksLoading = false
    private var tracksStale = true
    @Volatile private var folderName: String? = null
    private var loadRequest = 0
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
        host = ScreenHost(this, arcade)
        setContentView(host.view)
        buildHome()
        refreshTracks()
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

    @Deprecated("Gesture and button back both arrive here up to targetSdk 35.")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            currentArcadePage == "GAME" && multiplayerBattleActive -> confirmLeaveRoom()
            currentArcadePage == "GAME" -> showGameMenu()
            else -> backAction?.invoke() ?: super.onBackPressed()
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    private fun buildHome() {
        currentArcadePage = "HOME"
        backAction = null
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
        host.show("HOME", 0, home)
    }

    private fun releasePlaybackResources() {
        youtubeView?.let {
            it.stopLoading()
            it.removeJavascriptInterface("AndroidRhythmGame")
            (it.parent as? ViewGroup)?.removeView(it)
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
        openArcadePage("RESULT", "Results", depth = 4) { buildHome() }
        val panel = arcade.card(pageBody, 20, true)
        panel.addView(arcade.text(entry.songTitle, 17f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER), arcade.block())
        panel.addView(arcade.text(
            selectedTrack?.subtitle ?: "Rhythm Game", 11f, ArcadeUi.MUTED, gravity = Gravity.CENTER
        ), arcade.block())

        panel.addView(arcade.text(entry.grade, 52f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER).apply {
            background = arcade.gradient(48f, 0xFF7C4DFF.toInt(), 0xFFE356C8.toInt())
        }, LinearLayout.LayoutParams(dp(96), dp(96)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(16)
        })
        val scoreView = arcade.text("0", 40f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER)
        panel.addView(scoreView, arcade.block(top = 8f))
        ValueAnimator.ofInt(0, entry.score).apply {
            duration = 900
            interpolator = DecelerateInterpolator()
            addUpdateListener { scoreView.text = "%,d".format(it.animatedValue as Int) }
            start()
        }
        val stars = when {
            entry.accuracy >= 99.5 -> 5
            entry.accuracy >= 95.0 -> 4
            entry.accuracy >= 90.0 -> 3
            entry.accuracy >= 80.0 -> 2
            else -> 1
        }
        panel.addView(arcade.text(
            "★".repeat(stars) + "☆".repeat(5 - stars), 26f, ArcadeUi.GOLD, gravity = Gravity.CENTER
        ), arcade.block())
        if (rank != null) {
            panel.addView(arcade.text(
                "Local song rank #$rank", 12f, ArcadeUi.GOLD, true, gravity = Gravity.CENTER
            ), arcade.block())
        }

        val stats = arcade.row()
        fun addStat(label: String, value: String) {
            val box = arcade.column().apply {
                background = arcade.rounded(ArcadeUi.SURFACE_HIGH, 16f)
                setPadding(dp(4), dp(10), dp(4), dp(10))
            }
            box.addView(arcade.text(value, 20f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER), arcade.block())
            box.addView(arcade.text(label, 10f, ArcadeUi.MUTED, gravity = Gravity.CENTER), arcade.block())
            stats.addView(box, arcade.weighted(margin = 3f))
        }
        addStat("Best combo", entry.maxCombo.toString())
        addStat("Hit rate", "%.0f%%".format(entry.accuracy))
        addStat("Gems", "+${rewards.gems}")
        addStat("XP", "+${rewards.xp}")
        panel.addView(stats, arcade.block(top = 12f))

        addPairButtons("Random song", { randomSong() }, "Replay", { replayLastSong() }, goldSecond = true)
        addPairButtons("Home", { buildHome() }, "Songbook", { buildSongbook(0) })
    }

    private fun replayLastSong() {
        val track = selectedTrack
        if (track != null) startTrack(track) else buildSongbook(0)
    }

    private fun buildLeaderboard(
        onBack: () -> Unit = { buildHome() },
        preferredSong: String? = null,
        tab: Int = 0
    ) {
        openArcadePage("LEADERBOARD", "Leaderboard", depth = 3, back = onBack)
        arcade.addTabs(pageBody, listOf("Local", "My records"), tab) {
            buildLeaderboard(onBack, preferredSong, it)
        }
        val allEntries = offlineLeaderboard.entries()
        arcade.addSectionTitle(pageBody, preferredSong ?: if (tab == 0) "Top scores" else "Personal bests")
        val entries = if (tab == 1) {
            allEntries.filter { it.playerName.equals(progress.playerName(), true) }
        } else allEntries
        val filtered = if (preferredSong.isNullOrBlank()) entries
            else entries.filter { it.songTitle.equals(preferredSong, true) }
        val ranked = LeaderboardRanking.top(filtered, null, 50)
        if (ranked.isEmpty()) {
            arcade.addEmptyState(pageBody, R.drawable.ic_ranking, "No scores yet",
                "Finish a song to set your first local score.")
            return
        }
        ranked.forEachIndexed { index, score ->
            addRankRow(
                index, score.playerName,
                "${score.songTitle}  ·  ${score.grade}  ·  %.1f%%".format(score.accuracy),
                score.score
            )
        }
    }

    private fun addRankRow(index: Int, name: String, detail: String, score: Int) {
        val card = arcade.card(pageBody, 12, true)
        val row = arcade.row()
        val medal = intArrayOf(0xFFFFC857.toInt(), 0xFFC9D1E0.toInt(), 0xFFD9955B.toInt())
        row.addView(arcade.text(
            "${index + 1}", 13f,
            if (index < 3) ArcadeUi.BACKGROUND else ArcadeUi.MUTED, true, gravity = Gravity.CENTER
        ).apply {
            background = arcade.rounded(if (index < 3) medal[index] else ArcadeUi.SURFACE_HIGH, 17f)
        }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(12) })
        val details = arcade.column()
        details.addView(arcade.text(name, 14f, ArcadeUi.WHITE, true))
        details.addView(arcade.text(detail, 11f, ArcadeUi.MUTED))
        row.addView(details, arcade.weighted())
        row.addView(arcade.text("%,d".format(score), 15f, ArcadeUi.WHITE, true))
        card.addView(row, arcade.block())
    }

    private fun openArcadePage(
        key: String,
        title: String,
        depth: Int,
        shortcuts: Boolean = true,
        back: () -> Unit
    ) {
        currentArcadePage = key
        backAction = back
        val page = arcade.newPage(
            title = title,
            back = back,
            shortcuts = shortcuts,
            onProfile = { buildProfile() },
            onAchievements = { buildAchievements(true) },
            onShop = { buildShop(0) }
        )
        pageBody = page.body
        host.show(key, depth, page.root, page.scroll, page.body)
    }

    private fun addWideButton(label: String, action: () -> Unit, gold: Boolean = false) {
        pageBody.addView(arcade.button(label, action, gold), arcade.block(top = 8f).apply {
            setMargins(dp(4), dp(8), dp(4), 0)
        })
    }

    private fun addPairButtons(
        first: String,
        firstAction: () -> Unit,
        second: String,
        secondAction: () -> Unit,
        goldSecond: Boolean = false
    ) {
        val row = arcade.row()
        row.addView(arcade.button(first, firstAction), arcade.weighted(margin = 4f))
        row.addView(arcade.button(second, secondAction, goldSecond), arcade.weighted(margin = 4f))
        pageBody.addView(row, arcade.block(top = 8f))
    }

    /**
     * Hands the song list to [then] on the UI thread. Listing a Drive folder can take
     * seconds, so it is read on a worker thread and remembered until invalidated.
     */
    private fun withTracks(then: (List<LibraryTrack>) -> Unit) {
        val known = trackCache
        if (known != null) then(known)
        if (known == null) trackWaiters += then
        if (!tracksLoading && (known == null || tracksStale)) refreshTracks()
    }

    private fun refreshTracks() {
        if (tracksLoading) {
            tracksStale = true
            return
        }
        tracksLoading = true
        tracksStale = false
        libraryExecutor.execute {
            val result = runCatching { loadLibraryTracks() }
            runOnUiThread {
                tracksLoading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                val previous = trackCache
                val tracks = result.getOrElse { error ->
                    showToast("Could not read the library: " + (error.message ?: "access failed"))
                    previous.orEmpty()
                }
                trackCache = tracks
                val waiters = trackWaiters.toList()
                trackWaiters.clear()
                waiters.forEach { it(tracks) }
                val changed = previous != null &&
                    previous.map { it.key to it.title } != tracks.map { it.key to it.title }
                if (changed && currentArcadePage == "COLLECTION") {
                    buildSongbook(currentCollectionTab, currentCollectionMessage, requestAutoSync = false)
                }
                if (tracksStale) refreshTracks()
            }
        }
    }

    /** Runs on [libraryExecutor]; never call this from the UI thread. */
    private fun loadLibraryTracks(): List<LibraryTrack> {
        val folder = libraryFolder()
        // Every DocumentFile getter is a separate provider query, so read each name once.
        val files = folder?.listFiles()?.filter { it.isFile }.orEmpty()
            .mapNotNull { file -> file.name?.let { it to file } }
        folderName = folder?.name
        val byName = files.associate { (name, file) -> name.lowercase() to file }
        val local = files.filter { it.first.endsWith(".mp3", true) }.mapNotNull { (name, audio) ->
            val title = name.removeSuffixIgnoreCase(".mp3")
            val stem = title.lowercase()
            val chart = byName["$stem.chart.json"] ?: byName["$stem.json"] ?: return@mapNotNull null
            LibraryTrack(
                key = "local:$stem",
                title = title,
                subtitle = "Local MP3  ·  Chart ready",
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
                .onFailure { postToast("Cached playlist read error: " + (it.message ?: "unknown error")) }
        }
        byName["youtube_videos.txt"]?.let { remote ->
            runCatching { readDocumentText(remote) }
                .onSuccess { playlistSources += "Google Drive" to it }
                .onFailure { postToast("Drive playlist read error: " + (it.message ?: "unknown error")) }
        }

        val mergedEntries = linkedMapOf<String, YoutubeEntry>()
        playlistSources.forEach { (source, contents) ->
            try {
                parseYoutubePlaylist(contents).forEach { entry ->
                    mergedEntries[entry.videoId] = entry
                }
            } catch (error: Exception) {
                postToast("$source playlist error: " + (error.message ?: "unknown error"))
            }
        }
        val videos = mergedEntries.values.map { entry ->
            val title = entry.titleOverride ?: "YouTube " + entry.videoId.take(6)
            LibraryTrack(
                key = "youtube:" + entry.videoId,
                title = title,
                subtitle = "YouTube  ·  Chart linked",
                youtube = entry
            )
        }
        return (local + videos).sortedBy { it.title.lowercase() }
    }

    private fun postToast(message: String) = runOnUiThread { showToast(message) }

    private fun buildSongbook(
        tab: Int = 0,
        message: String? = null,
        requestAutoSync: Boolean = true
    ) {
        currentCollectionTab = tab
        currentCollectionMessage = message
        releasePlaybackResources()
        openArcadePage("COLLECTION", "Songs", depth = 1) { buildHome() }
        arcade.addTabs(pageBody, listOf("Free", "Purchased", "Favorites"), tab) {
            buildSongbook(it, message)
        }

        val actions = arcade.row()
        actions.addView(arcade.button(
            if (searchQuery.isBlank()) "Search songs" else "“$searchQuery”",
            { promptSongSearch(tab, message) }, compact = true
        ), arcade.weighted(margin = 4f))
        if (searchQuery.isNotBlank()) {
            actions.addView(arcade.iconButton(R.drawable.ic_close, "Clear search") {
                searchQuery = ""
                buildSongbook(tab, message)
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
        }
        actions.addView(arcade.iconButton(R.drawable.ic_refresh, "Sync and refresh") {
            tracksStale = true
            syncDriveLibrary(force = true, notify = true)
            refreshTracks()
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        pageBody.addView(actions, arcade.block(bottom = 4f))

        if (!message.isNullOrBlank()) {
            pageBody.addView(arcade.text(message, 12f, ArcadeUi.DANGER))
        }

        val list = arcade.column()
        pageBody.addView(list, arcade.block())
        val spinner = ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(ArcadeUi.PURPLE)
        }
        if (trackCache == null) list.addView(spinner, arcade.block(top = 24f, bottom = 24f))
        val drive = arcade.column()
        pageBody.addView(drive, arcade.block())

        val shown = host.generation
        var filled = false
        withTracks { tracks ->
            if (filled || shown != host.generation || list.parent !== pageBody) return@withTracks
            filled = true
            list.removeAllViews()
            fillSongList(list, tracks, tab, message)
            fillDriveCard(drive)
        }
        if (requestAutoSync) syncDriveLibrary(force = false, notify = false)
    }

    private fun fillSongList(
        list: LinearLayout,
        tracks: List<LibraryTrack>,
        tab: Int,
        message: String?
    ) {
        val filtered = when (tab) {
            1 -> emptyList()
            2 -> tracks.filter { progress.isFavorite(it.key) }
            else -> tracks
        }.filter { searchQuery.isBlank() || it.title.contains(searchQuery, true) }

        if (filtered.isEmpty()) {
            val (title, detail) = when {
                tab == 1 -> "No purchased songs" to "Purchases are not part of this offline edition."
                searchQuery.isNotBlank() -> "No matches" to "Try a different search."
                tab == 2 -> "No favorites yet" to "Tap the heart on a song to keep it here."
                else -> "No songs yet" to
                    "Connect your Google Drive folder below, or pick a folder with MP3 and chart pairs."
            }
            arcade.addEmptyState(list, R.drawable.ic_music, title, detail)
            return
        }
        filtered.forEach { track ->
            val card = arcade.card(list, 12, true)
            val row = arcade.row()
            row.addView(trackArt(track), LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                rightMargin = dp(12)
            })
            val info = arcade.column()
            info.addView(arcade.text(track.title, 14f, ArcadeUi.WHITE, true).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            info.addView(arcade.text(track.subtitle, 11f, ArcadeUi.MUTED))
            row.addView(info, arcade.weighted())
            val favorite = progress.isFavorite(track.key)
            lateinit var heart: ImageView
            fun paint(on: Boolean) {
                heart.setImageResource(if (on) R.drawable.ic_heart_filled else R.drawable.ic_heart)
                heart.imageTintList = android.content.res.ColorStateList.valueOf(
                    if (on) ArcadeUi.PINK else ArcadeUi.MUTED
                )
            }
            heart = arcade.iconButton(R.drawable.ic_heart, "Favorite") {
                val on = progress.toggleFavorite(track.key)
                if (tab == 2) {
                    buildSongbook(tab, message)
                } else {
                    paint(on)
                    heart.scaleX = 0.6f
                    heart.scaleY = 0.6f
                    heart.animate().scaleX(1f).scaleY(1f)
                        .setInterpolator(OvershootInterpolator(3f)).setDuration(260).start()
                }
            }
            paint(favorite)
            row.addView(heart, LinearLayout.LayoutParams(dp(44), dp(44)))
            card.addView(row, arcade.block())
            arcade.clickableCard(card) { buildDifficulty(track) }
        }
        list.addView(arcade.text(
            "${filtered.size} tracks", 11f, ArcadeUi.MUTED, gravity = Gravity.CENTER
        ), arcade.block(top = 6f))
    }

    private fun trackArt(track: LibraryTrack): ImageView =
        arcade.icon(
            if (track.youtube != null) R.drawable.ic_play else R.drawable.ic_music,
            ArcadeUi.WHITE, 16f
        ).apply {
            background = if (track.youtube != null) {
                arcade.gradient(16f, 0xFF3D7BFF.toInt(), 0xFF5B3FD6.toInt())
            } else {
                arcade.gradient(16f, 0xFF7C4DFF.toInt(), 0xFFC946C9.toInt())
            }
        }

    // This uses Android's Storage Access Framework, so Google Drive can
    // grant access to the selected cloud folder without app-stored credentials.
    private fun fillDriveCard(parent: LinearLayout) {
        parent.removeAllViews()
        arcade.addSectionTitle(parent, "Google Drive library")
        val card = arcade.card(parent, 14, true)
        val name = folderName
        card.addView(arcade.text(
            name?.let { "Connected to $it" } ?: "Not connected", 14f, ArcadeUi.WHITE, true
        ))
        card.addView(arcade.text(
            "Choose Google Drive → My Drive → Rhythm files. New playlist and chart files are copied to the phone automatically.",
            11f, ArcadeUi.MUTED
        ))
        card.addView(arcade.text(
            "${bundledLibraryChartCount()} charts in the app  ·  " +
                "${DriveLibraryCache.cachedChartCount(this)} synced from Drive",
            11f, ArcadeUi.GOLD
        ))
        card.addView(arcade.button(
            if (libraryTreeUri == null) "Connect Google Drive" else "Change Drive folder",
            { chooseLibraryFolder() },
            gold = libraryTreeUri == null
        ), arcade.block(top = 10f))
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
                    if (summary.downloadedFiles > 0) refreshTracks()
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
        val input = arcade.input("Song title", searchQuery)
        dialog("Search songs")
            .add(input)
            .action("Search", ButtonStyle.PRIMARY) {
                searchQuery = input.text.toString().trim()
                buildSongbook(tab, message)
            }
            .action("Clear", ButtonStyle.GHOST) {
                searchQuery = ""
                buildSongbook(tab, message)
            }
            .show()
    }

    private fun dialog(title: String, message: String? = null, centered: Boolean = false): ModernDialog {
        val modern = ModernDialog(this, arcade, title, message, centered)
        openDialogs += modern.dialog
        modern.dialog.setOnDismissListener { openDialogs -= modern.dialog }
        return modern
    }

    private fun buildDifficulty(track: LibraryTrack) {
        selectedTrack = track
        openArcadePage("SONGBOOK", "Get ready", depth = 2) { buildSongbook(currentCollectionTab) }

        val song = arcade.card(pageBody, 14, true)
        val songRow = arcade.row()
        songRow.addView(trackArt(track), LinearLayout.LayoutParams(dp(68), dp(68)).apply {
            rightMargin = dp(14)
        })
        val details = arcade.column()
        details.addView(arcade.text(track.title, 17f, ArcadeUi.WHITE, true))
        details.addView(arcade.text(track.subtitle, 12f, ArcadeUi.MUTED))
        songRow.addView(details, arcade.weighted())
        song.addView(songRow, arcade.block())

        arcade.addSectionTitle(pageBody, "Difficulty")
        arcade.addTabs(
            pageBody,
            GameDifficulty.entries.map { it.displayName },
            selectedDifficulty.ordinal
        ) { selectedDifficulty = GameDifficulty.entries[it] }

        arcade.addSectionTitle(pageBody, "Speed")
        val speed = arcade.card(pageBody, 14, true)
        val speedValue = arcade.text("%.1fx".format(playbackSpeed), 15f, ArcadeUi.WHITE, true, gravity = Gravity.END)
        speed.addView(speedValue, arcade.block())
        speed.addView(arcade.slider(90, ((playbackSpeed - 0.6f) * 100f).toInt()) { value ->
            playbackSpeed = 0.6f + value / 100f
            speedValue.text = "%.1fx".format(playbackSpeed)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putFloat("playback_speed", playbackSpeed).apply()
        }, arcade.block())

        arcade.addSectionTitle(pageBody, "Theme")
        arcade.addTabs(
            pageBody,
            GameTheme.entries.map { it.displayName },
            selectedTheme.ordinal
        ) {
            selectedTheme = GameTheme.entries[it]
            progress.setTheme(selectedTheme)
        }

        pageBody.addView(
            arcade.button("Play", { startTrack(track) }, style = ButtonStyle.PRIMARY),
            arcade.block().apply { setMargins(dp(4), dp(16), dp(4), 0) }
        )
        addWideButton("Leaderboard", {
            buildLeaderboard(onBack = { buildDifficulty(track) }, preferredSong = track.title)
        })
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
        dialog(
            "Online multiplayer",
            "Rooms, player lists, synchronized battles and match scores run on the RhythmGame Render service."
        )
            .action("Create an online room", ButtonStyle.PRIMARY) {
                connectMultiplayer(createRoom = true, roomCode = "")
            }
            .action("Find online rooms") { showOnlineRoomBrowser() }
            .action("Join with room code") { promptMultiplayerConnection() }
            .show()
    }

    private fun showOnlineRoomBrowser() {
        val modern = dialog("Online rooms")
        val status = arcade.text("", 12f, ArcadeUi.MUTED, gravity = Gravity.CENTER)
        val roomList = arcade.column()
        modern.add(status).add(roomList)
        lateinit var scanButton: Button

        fun scanRooms() {
            scanButton.isEnabled = false
            status.text = "Contacting Render…"
            roomList.removeAllViews()
            Thread({
                val result = runCatching { InternetRoomDiscovery.scan() }
                runOnUiThread {
                    if (!modern.dialog.isShowing || isFinishing || isDestroyed) return@runOnUiThread
                    scanButton.isEnabled = true
                    roomList.removeAllViews()
                    val rooms = result.getOrDefault(emptyList())
                    status.text = when {
                        result.isFailure ->
                            "Online service unavailable. Check your internet connection and try again."
                        rooms.isEmpty() -> "No online rooms are available right now."
                        else -> "\${rooms.size} online room(s)"
                    }
                    rooms.forEach { room ->
                        val state = when {
                            room.canJoin -> "Open  ·  tap to join"
                            room.phase == "playing" -> "In game"
                            room.playerCount >= room.maxPlayers -> "Full"
                            else -> "Unavailable"
                        }
                        val card = arcade.card(roomList, 12)
                        card.addView(arcade.text(
                            "\${room.hostName}  ·  \${room.playerCount}/\${room.maxPlayers} players",
                            14f, if (room.canJoin) ArcadeUi.WHITE else ArcadeUi.MUTED, true
                        ))
                        card.addView(arcade.text(
                            room.songTitle.ifBlank { "Waiting for song selection" },
                            12f, ArcadeUi.MUTED
                        ))
                        card.addView(arcade.text(
                            "\${room.difficulty}  ·  $state",
                            11f, if (room.canJoin) ArcadeUi.GOLD else ArcadeUi.MUTED, true
                        ))
                        if (room.canJoin) arcade.clickableCard(card) {
                            modern.dialog.dismiss()
                            connectMultiplayer(createRoom = false, roomCode = room.roomCode)
                        }
                    }
                }
            }, "RhythmGame-Online-Room-Scan").apply { isDaemon = true }.start()
        }

        scanButton = arcade.button("Refresh rooms", { scanRooms() }, style = ButtonStyle.PRIMARY)
        modern.add(scanButton, 6f)
        modern.action("Join with room code", ButtonStyle.GHOST) { promptMultiplayerConnection() }
        modern.show()
        scanRooms()
    }

    private fun promptMultiplayerConnection() {
        val code = arcade.input("Six-digit room code", "", InputType.TYPE_CLASS_NUMBER)
        val modern = dialog(
            "Join an online room",
            "Enter the six-digit code shared by the room creator."
        )
        modern.add(code)
        modern.add(arcade.button("Join room", {
            val roomCode = code.text.toString().trim()
            if (!roomCode.matches(Regex("[0-9]{6}"))) {
                Toast.makeText(this, "Enter a valid six-digit room code.", Toast.LENGTH_LONG).show()
            } else {
                modern.dialog.dismiss()
                connectMultiplayer(createRoom = false, roomCode = roomCode)
            }
        }, style = ButtonStyle.PRIMARY), 10f)
        modern.show()
    }

    private fun multiplayerPlayerId(): String {
        val preferences = getSharedPreferences(PREFS, MODE_PRIVATE)
        val saved = preferences.getString("multiplayer_player_id", null)
        if (!saved.isNullOrBlank()) return saved
        val created = java.util.UUID.randomUUID().toString()
        preferences.edit().putString("multiplayer_player_id", created).apply()
        return created
    }

    private fun saveMultiplayerSession(message: JSONObject) {
        val code = message.optString("room_code", multiplayerRoomCode)
        val token = message.optString("player_token")
        if (!code.matches(Regex("[0-9]{6}")) || token.isBlank()) return
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("multiplayer_token_$code", token)
            .putString("multiplayer_last_room_code", code)
            .apply()
    }

    private fun connectMultiplayer(createRoom: Boolean, roomCode: String) {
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

        val preferences = getSharedPreferences(PREFS, MODE_PRIVATE)
        val initial = JSONObject()
            .put("type", if (createRoom) "create_room" else "join_room")
            .put("player_id", multiplayerPlayerId())
            .put("player_name", progress.playerName())
        if (!createRoom) {
            initial.put("room_code", roomCode)
            preferences.getString("multiplayer_token_$roomCode", null)
                ?.takeIf { it.isNotBlank() }
                ?.let { initial.put("player_token", it) }
        }

        lateinit var client: MultiplayerClient
        client = MultiplayerClient(object : MultiplayerClient.Listener {
            override fun onConnected() {
                runOnUiThread { showToast("Connected to RhythmGame online service.") }
            }

            override fun onMessage(message: JSONObject) {
                runOnUiThread {
                    if (multiplayerClient === client) handleMultiplayerMessage(message)
                }
            }

            override fun onDisconnected(reason: String) {
                runOnUiThread {
                    if (multiplayerClient === client) {
                        val inBattle = multiplayerBattleActive
                        multiplayerClient = null
                        multiplayerBattleActive = false
                        multiplayerPreparedTrack = null
                        showToast(reason)
                        if (currentArcadePage.startsWith("MULTIPLAYER") || inBattle) buildHome()
                    }
                }
            }
        })
        multiplayerClient = client
        openArcadePage("MULTIPLAYER", "Multiplayer", depth = 1, shortcuts = false) { leaveMultiplayer() }
        arcade.addEmptyState(
            pageBody, R.drawable.ic_people, "Connecting to RhythmGame online service",
            "Render is creating or joining your room. No PC host or local network is required."
        )
        client.connect(initial)
    }

    private fun handleMultiplayerMessage(message: JSONObject) {
        when (message.optString("type")) {
            "room_created" -> {
                multiplayerIsHost = true
                multiplayerRoomCode = message.optString("room_code")
                saveMultiplayerSession(message)
                showToast("Room created. Share code " + multiplayerRoomCode)
                renderMultiplayerLobby()
            }
            "room_joined" -> {
                multiplayerRoomCode = message.optString("room_code", multiplayerRoomCode)
                multiplayerIsHost = message.optBoolean("is_host", false)
                saveMultiplayerSession(message)
                showToast("Joined room " + multiplayerRoomCode)
            }
            "room_state" -> {
                val previousPhase = multiplayerRoomState?.optString("phase").orEmpty()
                val previousDifficulty = multiplayerRoomState?.optString("difficulty").orEmpty()
                multiplayerRoomState = JSONObject(message.toString())
                multiplayerRoomCode = message.optString("room_code", multiplayerRoomCode)
                multiplayerIsHost = message.optString("host_id") == multiplayerPlayerId()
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
        multiplayerValidatingKey = key
        withTracks { tracks ->
            if (multiplayerValidatingKey != key ||
                multiplayerSongJson?.optString("key") != key
            ) return@withTracks
            val track = tracks.firstOrNull { it.key == key }
            if (track == null) {
                multiplayerValidatingKey = ""
                multiplayerReady = false
                multiplayerPreparedTrack = null
                multiplayerPreparedChart = null
                multiplayerPreparedYoutubeTitle = null
                multiplayerClient?.send(
                    JSONObject().put("type", "ready").put("ready", false).put("song_key", key)
                )
                if (currentArcadePage.startsWith("MULTIPLAYER")) renderMultiplayerLobby()
            } else {
                checkMultiplayerChart(key, track)
            }
        }
    }

    private fun checkMultiplayerChart(key: String, track: LibraryTrack) {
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
                        multiplayerValidatingKey = ""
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
                        multiplayerValidatingKey = ""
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
            }
        }, "RhythmGame-Multiplayer-ChartCheck").apply { isDaemon = true }.start()
    }

    private fun renderMultiplayerLobby() {
        if (multiplayerClient?.isConnected != true) return
        openArcadePage("MULTIPLAYER ROOM", "Room", depth = 2, shortcuts = false) { confirmLeaveRoom() }
        val state = multiplayerRoomState
        val header = arcade.card(pageBody, 18, true)
        header.addView(arcade.text(
            if (multiplayerIsHost) "YOU ARE THE HOST" else "ROOM CODE",
            11f, ArcadeUi.GOLD, true, gravity = Gravity.CENTER
        ), arcade.block())
        header.addView(arcade.text(
            multiplayerRoomCode, 38f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER
        ).apply { letterSpacing = 0.2f }, arcade.block())
        header.addView(arcade.text(
            "Connected to Render online service", 11f, ArcadeUi.MUTED, gravity = Gravity.CENTER
        ), arcade.block())

        val song = multiplayerSongJson
        val songKey = song?.optString("key").orEmpty()
        val chartPrepared = songKey.isNotBlank() && multiplayerPreparedKey == songKey
        arcade.addSectionTitle(pageBody, "Battle song")
        val songPanel = arcade.card(pageBody, 14, true)
        songPanel.addView(arcade.text(
            song?.optString("title").orEmpty().ifBlank { "No song selected" }, 16f, ArcadeUi.WHITE, true
        ))
        val readiness = when {
            song == null -> "Waiting for the host to select a song."
            multiplayerValidatingKey == songKey -> "Checking local song and chart…"
            !chartPrepared -> "Matching song or chart not found. Check your library."
            multiplayerReady -> "Your device is ready"
            multiplayerIsHost -> "Host ready"
            else -> "Song and chart found. Press Ready when you are set."
        }
        songPanel.addView(arcade.text(
            readiness, 12f, if (multiplayerReady) ArcadeUi.GOLD else ArcadeUi.MUTED
        ))

        val players = state?.optJSONArray("players") ?: JSONArray()
        arcade.addSectionTitle(pageBody, "Players  ${players.length()}/8")
        for (index in 0 until players.length()) {
            val player = players.optJSONObject(index) ?: continue
            val ready = player.optBoolean("ready")
            val status = when {
                player.optBoolean("host") -> "Host"
                ready -> "Ready"
                else -> "Not ready"
            }
            val card = arcade.card(pageBody, 12, true)
            val row = arcade.row()
            row.addView(arcade.text(player.optString("name"), 14f, ArcadeUi.WHITE, true), arcade.weighted())
            row.addView(arcade.chip(status, tint = ArcadeUi.GOLD).apply {
                if (ready) background = arcade.rounded(0x55FFC857, 16f, ArcadeUi.GOLD)
            })
            card.addView(row, arcade.block())
        }

        if (multiplayerIsHost) {
            addWideButton("Select song", { chooseMultiplayerSong() })
            addWideButton("Difficulty: " + selectedDifficulty.displayName, { chooseMultiplayerDifficulty() })
            addWideButton("Start battle", {
                if (multiplayerClient?.send(JSONObject().put("type", "start_battle")) != true) {
                    showToast("Could not start. Check the room connection.")
                }
            }, gold = true)
            pageBody.addView(arcade.text(
                "All players need the selected song and chart. The battle begins after a shared countdown.",
                11f, ArcadeUi.MUTED, gravity = Gravity.CENTER
            ), arcade.block(top = 8f))
        } else if (chartPrepared) {
            addWideButton(
                if (multiplayerReady) "Not ready" else "Ready",
                { setMultiplayerReady(!multiplayerReady) },
                gold = !multiplayerReady
            )
        } else if (song != null) {
            pageBody.addView(arcade.text(
                "The Ready button appears after this device finds and checks the song and chart.",
                11f, ArcadeUi.MUTED, gravity = Gravity.CENTER
            ), arcade.block(top = 8f))
        }
        addWideButton("Leave room", { confirmLeaveRoom() })
    }

    private fun confirmLeaveRoom() {
        dialog("Leave room?", if (multiplayerIsHost) "Leaving closes the room for everyone." else null, centered = true)
            .action("Stay", ButtonStyle.PRIMARY)
            .action("Leave") { leaveMultiplayer() }
            .show()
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
        val shown = host.generation
        withTracks { all ->
            if (shown != host.generation || multiplayerClient?.isConnected != true) return@withTracks
            val tracks = all.filter { (it.audio != null && it.chart != null) || it.youtube != null }
            if (tracks.isEmpty()) {
                showToast("Add playable songs and matching charts to your songs first.")
                return@withTracks
            }
            val modern = dialog("Choose battle song")
            tracks.forEach { track ->
                val label = track.title + if (track.youtube != null) "  ·  YouTube" else "  ·  MP3"
                modern.action(label) { selectMultiplayerSong(track) }
            }
            modern.show()
        }
    }

    private fun selectMultiplayerSong(track: LibraryTrack) {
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
        val sent = multiplayerClient?.send(
            JSONObject().put("type", "select_song")
                .put("song", song)
                .put("difficulty", selectedDifficulty.name)
        ) == true
        if (!sent) showToast("Could not send song selection. Check the room connection.")
        // After select_song, so a "ready" for this song can never overtake it.
        validateMultiplayerSong(song)
        renderMultiplayerLobby()
    }

    private fun chooseMultiplayerDifficulty() {
        val modern = dialog("Battle difficulty")
        GameDifficulty.entries.forEach { difficulty ->
            val style = if (difficulty == selectedDifficulty) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY
            modern.action(difficulty.displayName, style) {
                selectedDifficulty = difficulty
                multiplayerSongJson?.let { song ->
                    multiplayerClient?.send(
                        JSONObject()
                            .put("type", "select_song")
                            .put("song", JSONObject(song.toString()))
                            .put("difficulty", difficulty.name)
                    )
                }
                renderMultiplayerLobby()
            }
        }
        modern.show()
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
        openArcadePage("MULTIPLAYER WAITING", "Battle complete", depth = 4, shortcuts = false) { confirmLeaveRoom() }
        arcade.addEmptyState(pageBody, R.drawable.ic_trophy, "Score submitted",
            "Waiting for the other players to finish. The ranking appears when everyone is done.")
        addWideButton("Leave room", { confirmLeaveRoom() })
    }

    private fun renderMultiplayerResults() {
        openArcadePage("MULTIPLAYER RESULTS", "Battle ranking", depth = 5, shortcuts = false) { confirmLeaveRoom() }
        arcade.addSectionTitle(pageBody, multiplayerSongJson?.optString("title").orEmpty())
        val results = multiplayerResults ?: JSONArray()
        for (index in 0 until results.length()) {
            val result = results.optJSONObject(index) ?: continue
            addRankRow(
                index, result.optString("player_name"),
                result.optString("grade") + "  ·  " +
                    "%.1f".format(result.optDouble("accuracy")) +
                    "%  ·  combo " + result.optInt("max_combo"),
                result.optInt("score")
            )
        }
        if (multiplayerIsHost) {
            addWideButton("Return to room", {
                multiplayerClient?.send(JSONObject().put("type", "return_lobby"))
            }, gold = true)
        } else {
            pageBody.addView(arcade.text(
                "The room host will return everyone to the lobby.",
                12f, ArcadeUi.MUTED, gravity = Gravity.CENTER
            ), arcade.block(top = 8f))
        }
        addWideButton("Leave room", { confirmLeaveRoom() })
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
        openArcadePage("PROFILE", "Profile", depth = 1) { buildHome() }
        arcade.addTabs(pageBody, listOf("Details", "Statistics"), tab) { buildProfile(it) }
        val entries = offlineLeaderboard.entries()
        val points = entries.sumOf { it.score.toLong() }
        val profile = arcade.card(pageBody, 18, true)
        val row = arcade.row()
        row.addView(arcade.avatar(58f), LinearLayout.LayoutParams(dp(58), dp(58)).apply {
            rightMargin = dp(14)
        })
        val info = arcade.column()
        info.addView(arcade.text(progress.playerName(), 18f, ArcadeUi.WHITE, true))
        info.addView(arcade.text("%,d points".format(points), 12f, ArcadeUi.MUTED))
        row.addView(info, arcade.weighted())
        row.addView(arcade.button("Edit", { editPlayerName() }, compact = true))
        profile.addView(row, arcade.block())
        profile.addView(arcade.text(
            "Level ${progress.level()}  ·  ${progress.levelProgress()}/1000 XP", 12f, ArcadeUi.WHITE
        ), arcade.block(top = 12f))
        profile.addView(arcade.progressBar(progress.levelProgress(), 1000), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(7)
        ).apply { topMargin = dp(4) })

        if (tab == 0) {
            arcade.addSectionTitle(pageBody, "Player information")
            val claimedCount = progress.tasks(true).count { it.claimed } +
                progress.tasks(false).count { it.claimed }
            val stats = arcade.card(pageBody, 14, true)
            fun line(label: String, value: String): TextView {
                val valueView = arcade.text(value, 14f, ArcadeUi.WHITE, true)
                stats.addView(arcade.row().apply {
                    addView(arcade.text(label, 13f, ArcadeUi.MUTED), arcade.weighted())
                    addView(valueView)
                }, arcade.block(top = 5f, bottom = 5f))
                return valueView
            }
            line("Ranking", "Local only")
            line("Achievements claimed", claimedCount.toString())
            line("Songs played", progress.totalRuns().toString())
            val library = line("Songs in library", "…")
            line("Perfect runs", progress.totalPerfectRuns().toString())
            line("Best combo", progress.bestCombo().toString())
            withTracks { library.text = it.size.toString() }
            addWideButton("Achievements", { buildAchievements(true) })
        } else {
            arcade.addSectionTitle(pageBody, "Top runs")
            if (entries.isEmpty()) {
                arcade.addEmptyState(pageBody, R.drawable.ic_ranking, "No runs yet",
                    "Finish a song to see it here.")
            }
            entries.sortedByDescending { it.score }.take(12).forEachIndexed { index, entry ->
                addRankRow(index, entry.songTitle,
                    "%.1f%%  ·  %s".format(entry.accuracy, entry.grade), entry.score)
            }
        }
    }

    private fun editPlayerName() {
        val input = arcade.input("Player name", progress.playerName())
        dialog("Edit profile")
            .add(input)
            .action("Save", ButtonStyle.PRIMARY) {
                val name = input.text.toString().trim()
                progress.setPlayerName(name)
                offlineLeaderboard.setPlayerName(progress.playerName())
                buildProfile(0)
            }
            .show()
    }

    private fun buildAchievements(daily: Boolean = true) {
        buildTasks("ACHIEVEMENT", "Achievements", listOf("Daily", "Missions"), daily) {
            buildAchievements(it)
        }
    }

    private fun buildChallenge(daily: Boolean = true) {
        buildTasks("CHALLENGE", "Challenges", listOf("Daily", "Milestones"), daily) {
            buildChallenge(it)
        }
    }

    private fun buildTasks(
        key: String,
        title: String,
        tabs: List<String>,
        daily: Boolean,
        reopen: (Boolean) -> Unit
    ) {
        openArcadePage(key, title, depth = 1) { buildHome() }
        arcade.addTabs(pageBody, tabs, if (daily) 0 else 1) { reopen(it == 0) }
        progress.tasks(daily).forEach { task ->
            val card = arcade.card(pageBody, 14, true)
            val done = task.progress.coerceAtMost(task.target)
            val titleColor = if (task.claimed) ArcadeUi.MUTED else ArcadeUi.WHITE
            card.addView(arcade.text(task.title, 14f, titleColor, true))
            card.addView(arcade.text(task.description, 12f, ArcadeUi.MUTED))
            card.addView(arcade.progressBar(done, task.target), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(7)
            ).apply { setMargins(0, dp(10), 0, dp(8)) })
            val bottom = arcade.row()
            bottom.addView(arcade.text("$done / ${task.target}", 12f, ArcadeUi.MUTED), arcade.weighted())
            bottom.addView(arcade.text("+${task.gems} gems  ·  +${task.xp} XP", 12f, ArcadeUi.GOLD, true))
            card.addView(bottom, arcade.block())
            if (task.completed && !task.claimed) {
                card.addView(arcade.button("Claim reward", {
                    if (progress.claimAchievement(task.id)) {
                        showToast("Reward claimed.")
                        reopen(daily)
                    }
                }, gold = true, compact = true), arcade.block(top = 10f))
            } else if (task.claimed) {
                card.addView(arcade.text("✓ Completed", 12f, ArcadeUi.PURPLE, true))
            }
        }
    }

    private fun buildOptions() {
        openArcadePage("OPTION", "Options", depth = 1) { buildHome() }

        fun sliderSetting(
            parent: LinearLayout, label: String, maximum: Int, initial: Int,
            format: (Int) -> String, changed: (Int) -> Unit
        ) {
            val value = arcade.text(format(initial), 13f, ArcadeUi.WHITE, true)
            parent.addView(arcade.row().apply {
                addView(arcade.text(label, 13f, ArcadeUi.MUTED), arcade.weighted())
                addView(value)
            }, arcade.block(top = 6f))
            parent.addView(arcade.slider(maximum, initial) {
                value.text = format(it)
                changed(it)
            }, arcade.block(top = 6f, bottom = 8f))
        }

        arcade.addSectionTitle(pageBody, "Sound")
        val sound = arcade.card(pageBody, 14, true)
        sliderSetting(sound, "Volume", 100, progress.volume(), { "$it%" }) {
            progress.setVolume(it)
            applyVolume()
        }

        arcade.addSectionTitle(pageBody, "Notes")
        val notes = arcade.card(pageBody, 14, true)
        sliderSetting(
            notes, "Bubble spacing", 200,
            ((progress.chartBubbleSpacing() - 1f) * 100f).roundToInt(), { "${100 + it}%" }
        ) {
            val spacing = 1f + it / 100f
            progress.setChartBubbleSpacing(spacing)
            gameView?.setChartBubbleSpacing(spacing)
        }
        sliderSetting(
            notes, "Bubble size", 50,
            ((progress.bubbleSize() - 0.5f) * 100f).roundToInt(), { "${50 + it}%" }
        ) {
            val size = 0.5f + it / 100f
            progress.setBubbleSize(size)
            gameView?.setBubbleSize(size)
        }

        arcade.addSectionTitle(pageBody, "Gameplay")
        val toggles = arcade.card(pageBody, 14, true)
        fun addToggle(label: String, initial: Boolean, changed: (Boolean) -> Unit) {
            toggles.addView(arcade.row().apply {
                addView(arcade.text(label, 14f, ArcadeUi.WHITE), arcade.weighted())
                addView(arcade.toggle(initial, label) {
                    changed(it)
                    applyCurrentGameOptions()
                })
            }, arcade.block(top = 8f, bottom = 8f))
        }
        addToggle("Vibration", progress.vibrateEnabled()) { progress.setVibrateEnabled(it) }
        addToggle("Hit effects", progress.effectsEnabled()) { progress.setEffectsEnabled(it) }
        addToggle("HD graphics", progress.hdGraphicsEnabled()) { progress.setHdGraphicsEnabled(it) }
        addToggle("Screen shake", progress.shakeSlashEnabled()) { progress.setShakeSlashEnabled(it) }

        addPairButtons("Calibration", { showCalibrationDialog() }, "Tutorial", { showTutorial() })
        addPairButtons("Edit profile", { buildProfile() }, "Achievements", { buildAchievements(true) })
        pageBody.addView(arcade.text(
            "Android edition  ·  Language: English", 11f, ArcadeUi.MUTED, gravity = Gravity.CENTER
        ), arcade.block(top = 12f))
    }

    private fun showCalibrationDialog() {
        val original = timingOffset
        var saved = false
        fun label() = "%+.0f ms".format(timingOffset * 1000)
        val value = arcade.text(label(), 30f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER)
        val seek = arcade.slider(60, ((timingOffset + 0.30) * 100).roundToInt()) {
            timingOffset = it / 100.0 - 0.30
            value.text = label()
        }
        fun save() {
            saved = true
            saveTimingOffset()
            gameView?.setTimingOffset(timingOffset)
        }
        val modern = dialog("Calibration", "Adjust hit timing to match your display and audio output.")
            .add(value)
            .add(seek, 8f)
            .action("Save", ButtonStyle.PRIMARY) { save() }
            .action("Reset to 0 ms", ButtonStyle.GHOST) {
                timingOffset = 0.0
                save()
            }
        // Closing without saving puts the old offset back. action() dismisses before
        // running its block, so the check is posted to run after that block.
        modern.dialog.setOnDismissListener {
            openDialogs -= modern.dialog
            mainHandler.post { if (!saved) timingOffset = original }
        }
        modern.show()
    }

    private fun showTutorial() {
        dialog(
            "How to play",
            "Choose a song, difficulty and speed. Tap a lane when its bubble reaches the glowing line. " +
                "Use two or three fingers for chords. Keep a finger down through a hold ribbon. " +
                "Build a combo for x2 at 15, x4 at 30 and x8 at 90. A miss resets the multiplier."
        ).action("Got it", ButtonStyle.PRIMARY).show()
    }

    private fun buildShop(tab: Int = 0) {
        openArcadePage("SHOP", "Shop", depth = 1) { buildHome() }
        arcade.addTabs(pageBody, listOf("Featured", "Charts", "Themes"), tab) { buildShop(it) }
        val shown = host.generation
        when (tab) {
            0 -> {
                val feature = arcade.card(pageBody, 18, true)
                feature.addView(arcade.text("Your music collection", 17f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER), arcade.block())
                val count = arcade.text("Loading…", 12f, ArcadeUi.MUTED, gravity = Gravity.CENTER)
                feature.addView(count, arcade.block())
                feature.addView(arcade.button("Open songs", { buildSongbook(0) }, gold = true), arcade.block(top = 12f))
                withTracks { count.text = "${it.size} charted tracks ready" }
                arcade.addSectionTitle(pageBody, "Featured themes")
                addThemeCards(pageBody)
            }
            1 -> {
                arcade.addSectionTitle(pageBody, "Charts in your library")
                val list = arcade.column()
                pageBody.addView(list, arcade.block())
                var filled = false
                withTracks { tracks ->
                    if (filled || shown != host.generation || list.parent !== pageBody) return@withTracks
                    filled = true
                    if (tracks.isEmpty()) {
                        arcade.addEmptyState(list, R.drawable.ic_music, "No charts found",
                            "Choose a music folder with MP3 and chart pairs or YouTube entries.")
                    }
                    tracks.forEach { track ->
                        val card = arcade.card(list, 12, true)
                        card.addView(arcade.text(track.title, 14f, ArcadeUi.WHITE, true))
                        card.addView(arcade.text(track.subtitle, 11f, ArcadeUi.MUTED))
                        arcade.clickableCard(card) { buildDifficulty(track) }
                    }
                }
            }
            else -> {
                arcade.addSectionTitle(pageBody, "Theme collection")
                addThemeCards(pageBody)
            }
        }
        pageBody.addView(arcade.text(
            "Local content only. No purchases or online downloads.",
            11f, ArcadeUi.MUTED, gravity = Gravity.CENTER
        ), arcade.block(top = 8f))
    }

    private fun addThemeCards(parent: LinearLayout) {
        GameTheme.entries.forEach { theme ->
            val card = arcade.card(parent, 12, true)
            val row = arcade.row()
            row.addView(View(this).apply {
                background = arcade.gradient(14f, theme.accent, theme.backgroundBottom)
            }, LinearLayout.LayoutParams(dp(56), dp(44)).apply { rightMargin = dp(12) })
            row.addView(arcade.text(theme.displayName, 14f, ArcadeUi.WHITE, true), arcade.weighted())
            val equipped = progress.theme() == theme
            row.addView(arcade.button(if (equipped) "Equipped" else "Equip", {
                progress.setTheme(theme)
                selectedTheme = theme
                applyCurrentGameOptions()
                buildShop(2)
            }, gold = !equipped, compact = true))
            card.addView(row, arcade.block())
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
        val shown = host.generation
        withTracks { tracks ->
            if (shown != host.generation) return@withTracks
            val next = tracks.filter { it.key != selectedTrack?.key }.randomOrNull() ?: tracks.randomOrNull()
            if (next == null) {
                showToast("Add songs to your collection first.")
                buildSongbook(0)
            } else {
                startTrack(next)
            }
        }
    }

    private fun showMessages() {
        dialog("Messages", "No new messages. Online mail and multiplayer invitations are not included.")
            .action("Close", ButtonStyle.PRIMARY)
            .show()
    }

    private fun chooseLibraryFolder() {
        dialog(
            "Connect Google Drive",
            "In the Android folder picker, open Google Drive, then My Drive → Rhythm files, " +
                "and tap Use this folder. RhythmGame only requests read access. " +
                "You can refresh the collection later to load updated playlist and chart files."
        ).action("Open folder picker", ButtonStyle.PRIMARY) { launchLibraryFolderPicker() }
            .action("Cancel", ButtonStyle.GHOST)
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
        trackCache = null
        folderName = folder.name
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
        tracksStale = true
        buildSongbook(0, requestAutoSync = false)
        syncDriveLibrary(force = true, notify = true)
        showToast(status)
    }

    private fun libraryFolder(): DocumentFile? {
        val uri = libraryTreeUri ?: return null
        return DocumentFile.fromTreeUri(this, uri)
    }

    private fun readDocumentText(file: DocumentFile): String {
        return contentResolver.openInputStream(file.uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } ?: throw IllegalStateException("Could not open ${file.name}.")
    }

    private fun openLocalSong(audio: DocumentFile, chartFile: DocumentFile) {
        // Reading the chart from Drive can be slow, so keep it off the UI thread.
        val shown = host.generation
        val request = ++loadRequest
        showToast("Loading song…")
        // Not on libraryExecutor: a slow folder listing must not delay the song.
        Thread {
            val chart = runCatching { ChartLoader.parse(readDocumentText(chartFile)) }
            runOnUiThread {
                if (request != loadRequest || shown != host.generation || isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                chart.onSuccess { openLocalSongWithChart(audio, chartFile, it) }
                    .onFailure { showToast("Could not load song: " + it.message) }
            }
        }.start()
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
        val shown = host.generation
        val request = ++loadRequest
        showToast("Loading song…")
        Thread {
            val result = runCatching {
                val title = try {
                    entry.titleOverride ?: promptForTitle(entry)
                } catch (_: Exception) {
                    "YouTube video (${entry.videoId})"
                }
                title to ChartLoader.parse(readYoutubeChartText(title))
            }
            runOnUiThread {
                // The player may have moved on while the title and chart were loading.
                if (request != loadRequest || shown != host.generation || isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                result.onSuccess { (title, chart) -> openYoutubeEntryWithChart(entry, title, chart) }
                    .onFailure { showToast(it.message ?: "Could not load the YouTube chart.") }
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

        currentArcadePage = "GAME"
        backAction = null
        openDialogs.toList().forEach { it.dismiss() }
        host.show("GAME", 3, stage, animate = false)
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
        if (openDialogs.isNotEmpty()) return
        if (currentPlaybackIsPlaying()) togglePlayback()

        val modern = dialog("Paused", sessionTitle.ifBlank { "Rhythm Game" }, centered = true)
        fun label() = "Timing offset %+.0f ms".format(timingOffset * 1000.0)
        val timingValue = arcade.text(label(), 13f, ArcadeUi.WHITE, true, gravity = Gravity.CENTER)
        modern.add(timingValue)
        val timing = arcade.row()
        timing.addView(arcade.button("−10 ms", {
            adjustTiming(-0.01)
            timingValue.text = label()
        }, compact = true), arcade.weighted(margin = 4f))
        timing.addView(arcade.button("+10 ms", {
            adjustTiming(0.01)
            timingValue.text = label()
        }, compact = true), arcade.weighted(margin = 4f))
        modern.add(timing, 4f)
        modern.action("Resume", ButtonStyle.PRIMARY) { togglePlayback() }
            .action("Restart song") { restartPlayback() }
            .action("Back to songs") { leaveGame() }
            .action("Main menu", ButtonStyle.GHOST) { buildHome() }
            .show()
    }

    private fun currentPlaybackSeconds(): Double {
        if (!youtubeMode) return (exoPlayer?.currentPosition ?: 0L) / 1000.0

        val elapsed = if (youtubePlayerState == 1) {
            ((SystemClock.elapsedRealtime() - youtubePositionReceivedAt) / 1000.0)
                .coerceIn(0.0, 0.20) * playbackSpeed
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
        host.showMessage(message)
    }

    override fun onResume() {
        super.onResume()
        youtubeView?.onResume()
        refreshPlaybackButton()
        // Files may have changed while the app was in the background.
        tracksStale = true
        if (currentArcadePage == "COLLECTION") refreshTracks()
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
        openDialogs.toList().forEach { it.dismiss() }
        libraryExecutor.shutdown()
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
