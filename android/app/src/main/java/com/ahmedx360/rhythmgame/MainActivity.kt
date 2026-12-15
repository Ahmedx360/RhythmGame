package com.ahmedx360.rhythmgame

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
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
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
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

class MainActivity : Activity() {
    companion object {
        private const val PICK_LIBRARY_FOLDER = 4101
        private const val PREFS = "rhythmgame_android"
        private const val LIBRARY_URI = "library_tree_uri"
        private const val TIMING_OFFSET = "timing_offset_seconds"
        private const val COLOR_BACKGROUND = 0xFF100A28.toInt()
        private const val COLOR_TEXT = 0xFFF0ECFF.toInt()
        private const val COLOR_MUTED = 0xFFA094C8.toInt()
        private const val COLOR_ACCENT = 0xFF9868F4.toInt()
    }

    private var libraryTreeUri: Uri? = null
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
    private lateinit var offlineLeaderboard: OfflineLeaderboard
    private var currentLocalAudio: DocumentFile? = null
    private var currentLocalChart: DocumentFile? = null
    private var currentYoutubeEntry: YoutubeEntry? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()
        val preferences = getSharedPreferences(PREFS, MODE_PRIVATE)
        val saved = preferences.getString(LIBRARY_URI, null)
        libraryTreeUri = saved?.let(Uri::parse)
        timingOffset = preferences.getFloat(TIMING_OFFSET, 0f).toDouble()
        offlineLeaderboard = OfflineLeaderboard(this)
        buildHome()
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
        releasePlaybackResources()
        root = makeColumn().apply {
            setPadding(dp(24), dp(30), dp(24), dp(24))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(makeText("RHYTHMGAME", 38f, COLOR_TEXT, true).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.12f
            setPadding(0, dp(30), 0, dp(2))
        })
        root.addView(makeText(
            "ARCADE MUSIC PLAYER",
            13f,
            0xFFD7B3FF.toInt(),
            true
        ).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.22f
            setPadding(0, 0, 0, dp(28))
        })

        root.addView(makeText(
            if (libraryTreeUri == null) "SET UP YOUR MUSIC LIBRARY" else "READY TO PLAY",
            13f,
            COLOR_MUTED,
            true
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(18))
        })

        fun menuButton(label: String, detail: String, action: () -> Unit) {
            val button = makeButton("$label\n$detail", action).apply {
                textSize = 17f
                minHeight = dp(68)
                letterSpacing = 0.03f
            }
            root.addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(68)
            ).apply { setMargins(0, dp(6), 0, dp(6)) })
        }

        menuButton(
            "PLAY",
            if (libraryTreeUri == null) "SELECT A MUSIC FOLDER" else "CHOOSE A SONG"
        ) { buildLibrary() }
        menuButton("LEADERBOARD", "LOCAL HIGH SCORES") { buildLeaderboard() }
        menuButton("SETTINGS", "PLAYER NAME · TIMING OFFSET") { buildSettings() }
        menuButton("MUSIC LIBRARY", "MP3 · YOUTUBE · CHART FILES") { buildLibrary() }

        root.addView(makeText(
            "OFFLINE SINGLE PLAYER  •  NO ONLINE RANKINGS",
            11f,
            COLOR_MUTED,
            true
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(30), 0, dp(8))
        })
    }

    private fun buildLibrary(message: String? = null) {
        youtubeView?.let {
            it.stopLoading()
            it.removeJavascriptInterface("AndroidRhythmGame")
            it.destroy()
        }
        youtubeView = null
        gameView = null
        exoPlayer?.release()
        exoPlayer = null
        youtubeMode = false
        sessionFinished = false

        root = makeColumn()
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(makeButton("← MAIN MENU") { buildHome() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
        ))
        root.addView(makeText("SONG SELECT", 27f, COLOR_TEXT, true))
        root.addView(makeText(
            "Android player · chart generation is not included",
            14f,
            COLOR_MUTED
        ))

        val folderName = libraryTreeUri?.lastPathSegment ?: "No song folder selected"
        root.addView(makeText("Library: $folderName", 13f, COLOR_MUTED))
        val folderActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addAction(folderActions, "Choose music folder", 1f) { chooseLibraryFolder() }
        addAction(folderActions, "Refresh", 0.65f) { buildLibrary() }
        root.addView(folderActions)

        if (message != null) {
            root.addView(makeText(message, 14f, 0xFFFFB4C4.toInt()))
        }

        if (libraryTreeUri == null) {
            root.addView(makeText(
                "Select a folder containing MP3 files and their matching .chart.json files. " +
                    "You can also put youtube_videos.txt and YouTube chart files in this folder.",
                15f,
                COLOR_TEXT
            ))
            return
        }

        val folder = libraryFolder()
        if (folder == null) {
            root.addView(makeText(
                "The selected folder is no longer available. Please select it again.",
                14f,
                0xFFFFB4C4.toInt()
            ))
            return
        }

        root.addView(makeText("LOCAL MP3 SONGS", 18f, COLOR_TEXT, true))
        val children = folder.listFiles().filter { it.isFile }
        val audioFiles = children.filter { it.name.orEmpty().endsWith(".mp3", true) }
            .sortedBy { it.name.orEmpty().lowercase() }
        var localCount = 0
        for (audio in audioFiles) {
            val chart = findLocalChart(audio, children)
            if (chart == null) continue
            localCount++
            val label = audio.name.orEmpty().removeSuffixIgnoreCase(".mp3")
            val button = makeButton(label) { openLocalSong(audio, chart) }
            root.addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
            ).apply { setMargins(0, dp(3), 0, dp(3)) })
        }
        if (localCount == 0) {
            root.addView(makeText(
                "No playable MP3s found. Each song needs Song Name.chart.json " +
                    "(or Song Name.json) in the same folder.",
                13f,
                COLOR_MUTED
            ))
        }

        root.addView(makeText("YOUTUBE VIDEO LIBRARY", 18f, COLOR_TEXT, true))
        val playlistFile = children.firstOrNull {
            it.name.equals("youtube_videos.txt", ignoreCase = true)
        }
        if (playlistFile != null) {
            try {
                val entries = parseYoutubePlaylist(readDocumentText(playlistFile))
                if (entries.isEmpty()) {
                    root.addView(makeText("youtube_videos.txt is empty.", 13f, COLOR_MUTED))
                }
                entries.forEach { entry ->
                    val button = makeButton(entry.displayName) { openYoutubeEntry(entry) }
                    root.addView(button, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
                    ).apply { setMargins(0, dp(3), 0, dp(3)) })
                }
            } catch (error: Exception) {
                root.addView(makeText(
                    "Playlist error: ${error.message}",
                    13f,
                    0xFFFFB4C4.toInt()
                ))
            }
        } else {
            root.addView(makeText(
                "No youtube_videos.txt found. You can still add a video URL below.",
                13f,
                COLOR_MUTED
            ))
        }

        val addYoutube = makeButton("Add YouTube video URL") { promptYoutubeUrl() }
        root.addView(addYoutube, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
        ).apply { setMargins(0, dp(6), 0, dp(3)) })

        root.addView(makeText(
            "Charts are loaded only. This Android edition does not generate or edit charts.",
            12f,
            COLOR_MUTED
        ))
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
        if (isFinishing || isDestroyed) return
        sessionFinished = true
        exoPlayer?.pause()
        youtubeView?.evaluateJavascript(
            "window.rhythmPlayer && window.rhythmPlayer.pauseVideo();",
            null
        )
        val (entry, rank) = offlineLeaderboard.recordRun(sessionTitle, summary)
        releasePlaybackResources()
        showResults(entry, rank)
    }

    private fun showResults(entry: LeaderboardEntry, rank: Int?) {
        root = makeColumn().apply {
            setPadding(dp(20), dp(24), dp(20), dp(24))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(makeText("RESULTS", 31f, COLOR_TEXT, true).apply {
            gravity = Gravity.CENTER
        })
        root.addView(makeText(entry.songTitle, 17f, COLOR_MUTED, true).apply {
            gravity = Gravity.CENTER
        })
        root.addView(makeText(entry.grade, 68f, 0xFFFFD27F.toInt(), true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(3))
        })
        root.addView(makeText("FINAL SCORE", 13f, COLOR_MUTED, true).apply {
            gravity = Gravity.CENTER
        })
        root.addView(makeText("%,d".format(entry.score), 34f, COLOR_TEXT, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        })
        root.addView(makeText(
            if (rank == null) "OUTSIDE THE TOP 10 FOR THIS SONG"
            else "LOCAL SONG RANK  #$rank",
            15f,
            0xFFFFD27F.toInt(),
            true
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(18))
        })

        val stats = listOf(
            "ACCURACY" to "%.2f%%".format(entry.accuracy),
            "MAX COMBO" to entry.maxCombo.toString(),
            "PLAYER" to entry.playerName,
            "SONG" to entry.songTitle
        )
        stats.forEach { (label, value) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
            }
            row.addView(makeText(label, 13f, COLOR_MUTED, true), LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
            row.addView(makeText(value, 14f, COLOR_TEXT, true))
            root.addView(row)
        }

        fun resultButton(label: String, action: () -> Unit) {
            root.addView(makeButton(label, action), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { setMargins(0, dp(7), 0, dp(7)) })
        }
        resultButton("PLAY AGAIN") { replayLastSong() }
        resultButton("SONG SELECT") { buildLibrary() }
        resultButton("LEADERBOARD") {
            buildLeaderboard(
                onBack = { showResults(entry, rank) },
                preferredSong = entry.songTitle
            )
        }
        resultButton("MAIN MENU") { buildHome() }
    }

    private fun replayLastSong() {
        val audio = currentLocalAudio
        val chart = currentLocalChart
        val youtube = currentYoutubeEntry
        when {
            audio != null && chart != null -> openLocalSong(audio, chart)
            youtube != null -> openYoutubeEntry(youtube)
            else -> buildLibrary()
        }
    }

    private fun buildLeaderboard(
        onBack: () -> Unit = { buildHome() },
        preferredSong: String? = null
    ) {
        val entries = offlineLeaderboard.entries()
        val songTitles = entries.map { it.songTitle }
            .distinctBy { it.lowercase() }
            .sortedBy { it.lowercase() }
        val choices = listOf("All Songs") + songTitles
        root = makeColumn()
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(makeButton("← BACK") { onBack() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
        ))
        root.addView(makeText("LEADERBOARD", 29f, COLOR_TEXT, true))
        root.addView(makeText(
            "DEVICE ONLY · BEST SCORE PER PLAYER AND SONG · TOP 10",
            11f,
            COLOR_MUTED,
            true
        ))

        val selector = Spinner(this)
        selector.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            choices
        ).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        root.addView(selector, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ))

        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(rows, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        fun render(songFilter: String?) {
            rows.removeAllViews()
            val ranked = LeaderboardRanking.top(
                entries,
                songFilter,
                if (songFilter == null) LeaderboardRanking.MAX_GLOBAL
                else LeaderboardRanking.MAX_PER_SONG
            )
            if (ranked.isEmpty()) {
                rows.addView(makeText(
                    "NO SCORES YET\nFinish a song to place your first local score here.",
                    14f,
                    COLOR_MUTED
                ))
                return
            }
            ranked.forEachIndexed { index, score ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = GradientDrawable().apply {
                        setColor(0xFF241735.toInt())
                        cornerRadius = dp(10).toFloat()
                        setStroke(dp(1), 0xFF62447D.toInt())
                    }
                }
                val headline = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                headline.addView(makeText(
                    "#${index + 1}  ${score.playerName}",
                    16f,
                    if (index == 0) 0xFFFFD27F.toInt() else COLOR_TEXT,
                    true
                ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                headline.addView(makeText("%,d".format(score.score), 17f, COLOR_TEXT, true))
                card.addView(headline)
                val detail = if (songFilter == null) {
                    "${score.songTitle}  ·  ${score.grade}  ·  %.2f%%  ·  ${score.maxCombo} combo"
                        .format(score.accuracy)
                } else {
                    "${score.grade}  ·  %.2f%%  ·  ${score.maxCombo} combo"
                        .format(score.accuracy)
                }
                card.addView(makeText(detail, 12f, COLOR_MUTED))
                rows.addView(card, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, dp(4), 0, dp(4)) })
            }
        }

        selector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                render(if (position == 0) null else choices[position])
            }
        }
        val selectedIndex = preferredSong?.let { requested ->
            choices.indexOfFirst { it.equals(requested, true) }.takeIf { it > 0 }
        } ?: 0
        selector.setSelection(selectedIndex, false)
        render(if (selectedIndex == 0) null else choices[selectedIndex])
    }

    private fun buildSettings(onBack: () -> Unit = { buildHome() }) {
        root = makeColumn()
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(makeButton("← BACK") { onBack() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
        ))
        root.addView(makeText("SETTINGS", 29f, COLOR_TEXT, true))
        root.addView(makeText("PLAYER NAME", 13f, COLOR_MUTED, true))
        val nameInput = EditText(this).apply {
            setSingleLine(true)
            setText(offlineLeaderboard.playerName())
            hint = "Player name"
            setTextColor(COLOR_TEXT)
            setHintTextColor(COLOR_MUTED)
            textSize = 17f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(0xFF241735.toInt())
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), 0xFF8D60B7.toInt())
            }
        }
        root.addView(nameInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(54)
        ))

        val offsetLabel = makeText("", 17f, COLOR_TEXT, true)
        fun refreshOffsetLabel() {
            offsetLabel.text = "TIMING OFFSET  %+.0f ms".format(timingOffset * 1000.0)
        }
        root.addView(makeText("TIMING CORRECTION", 13f, COLOR_MUTED, true))
        root.addView(offsetLabel)
        refreshOffsetLabel()

        val offsetActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        addAction(offsetActions, "−10 ms") {
            timingOffset = (timingOffset - 0.01).coerceIn(-0.30, 0.30)
            refreshOffsetLabel()
        }
        addAction(offsetActions, "+10 ms") {
            timingOffset = (timingOffset + 0.01).coerceIn(-0.30, 0.30)
            refreshOffsetLabel()
        }
        addAction(offsetActions, "RESET") {
            timingOffset = 0.0
            refreshOffsetLabel()
        }
        root.addView(offsetActions)

        root.addView(makeButton("SAVE SETTINGS") {
            offlineLeaderboard.setPlayerName(nameInput.text.toString())
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putFloat(TIMING_OFFSET, timingOffset.toFloat())
                .apply()
            showToast("Settings saved.")
            onBack()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(54)
        ).apply { setMargins(0, dp(16), 0, dp(8)) })

        root.addView(makeButton("CLEAR LOCAL SCORES") {
            AlertDialog.Builder(this)
                .setTitle("Clear leaderboard?")
                .setMessage("This permanently clears the scores stored on this device.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ ->
                    offlineLeaderboard.clearScores()
                    showToast("Local scores cleared.")
                }
                .show()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(54)
        ))

        root.addView(makeText(
            "Scores and player name stay on this device. Nothing is uploaded.",
            12f,
            COLOR_MUTED
        ))
    }

    private fun chooseLibraryFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        startActivityForResult(intent, PICK_LIBRARY_FOLDER)
    }

    @Deprecated("The Android document-tree picker result is handled here for API 26+.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_LIBRARY_FOLDER || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val flags = data.flags and (
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Some document providers grant only transient access; the current
            // activity can still use the URI until its grant expires.
        }
        libraryTreeUri = uri
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(LIBRARY_URI, uri.toString()).apply()
        buildLibrary()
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
        releasePlaybackResources()
        currentLocalAudio = audio
        currentLocalChart = chartFile
        currentYoutubeEntry = null
        try {
            val chart = ChartLoader.parse(readDocumentText(chartFile))
            val player = ExoPlayer.Builder(this).build()
            player.setMediaItem(MediaItem.fromUri(audio.uri))
            player.prepare()
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    showToast("Audio error: ${error.errorCodeName}")
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        sessionFinished = true
                        gameView?.finishRun()
                        refreshPlaybackButton()
                    }
                }
            })
            exoPlayer = player
            timingOffset = 0.0
            youtubeMode = false
            sessionFinished = false
            sessionTitle = audio.name.orEmpty().removeSuffixIgnoreCase(".mp3")
            buildGameScreen(chart, null)
        } catch (error: Exception) {
            showToast("Could not load song: ${error.message}")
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

    private fun findYoutubeChart(title: String): DocumentFile {
        val folder = libraryFolder()
            ?: throw IllegalStateException("Choose your music folder first.")
        val stem = safeChartStem(title)
        val files = folder.listFiles().filter { it.isFile }
        val preferred = files.firstOrNull { it.name.equals("$stem.chart.json", true) }
        val fallback = files.firstOrNull { it.name.equals("$stem.json", true) }
        return preferred ?: fallback ?: throw IllegalStateException(
            "No chart found for '$title'. Expected $stem.chart.json or $stem.json. " +
                "Add a title override to youtube_videos.txt if the chart uses another name."
        )
    }

    private fun openYoutubeEntry(entry: YoutubeEntry) {
        if (libraryTreeUri == null) {
            showToast("Choose your music and charts folder first.")
            return
        }
        releasePlaybackResources()
        currentLocalAudio = null
        currentLocalChart = null
        currentYoutubeEntry = entry
        Toast.makeText(this, "Resolving YouTube title and chart…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val title = try {
                    promptForTitle(entry)
                } catch (_: Exception) {
                    entry.titleOverride ?: "YouTube video (${entry.videoId})"
                }
                val chartFile = findYoutubeChart(title)
                val chart = ChartLoader.parse(readDocumentText(chartFile))
                runOnUiThread {
                    youtubeMode = true
                    youtubeStartSeconds = entry.startSeconds
                    youtubePosition = entry.startSeconds
                    youtubePositionReceivedAt = SystemClock.elapsedRealtime()
                    youtubePlayerState = -1
                    youtubeErrorCode = -1
                    sessionFinished = false
                    timingOffset = 0.0
                    sessionTitle = title
                    buildGameScreen(chart, entry)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    showToast(error.message ?: "Could not load the YouTube chart.")
                }
            }
        }.start()
    }

    private fun buildGameScreen(chart: RhythmChart, entry: YoutubeEntry?) {
        youtubeMode = entry != null
        val stage = FrameLayout(this)
        stage.setBackgroundColor(Color.BLACK)

        val view = RhythmGameView(
            this,
            chart,
            playbackSeconds = { currentPlaybackSeconds() },
            isPlaying = { currentPlaybackIsPlaying() }
        )
        view.setTimingOffset(timingOffset)
        view.setOnMenuClickListener { showGameMenu() }
        view.setOnRunFinishedListener { summary -> onRunFinished(summary) }
        gameView = view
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
                        showToast("YouTube page failed to load: ${error.description}")
                    }
                }
            }
            web.addJavascriptInterface(YoutubeBridge(), "AndroidRhythmGame")

            val videoFrame = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(9).toFloat()
                    setStroke(dp(3), 0xFF77717E.toInt())
                }
                setPadding(dp(4), dp(4), dp(4), dp(4))
                clipToOutline = true
                elevation = dp(8).toFloat()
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
            val videoParams = FrameLayout.LayoutParams(
                videoWidth,
                videoHeight,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(56)
            }
            stage.addView(videoFrame, videoParams)
            videoFrame.bringToFront()
            web.loadDataWithBaseURL(
                "https://rhythmgame.app/",
                youtubeHtml(entry.videoId, entry.startSeconds),
                "text/html",
                "UTF-8",
                null
            )
        }

        setContentView(stage)
        applyImmersiveMode()
        refreshPlaybackButton()
    }

    private fun showGameMenu() {
        val options = arrayOf(
            if (currentPlaybackIsPlaying()) "Pause" else "Play",
            "Restart song",
            "Timing correction: −10 ms",
            "Timing correction: +10 ms",
            "Back to library"
        )
        AlertDialog.Builder(this)
            .setTitle("Game menu")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> togglePlayback()
                    1 -> restartPlayback()
                    2 -> adjustTiming(-0.01)
                    3 -> adjustTiming(0.01)
                    4 -> leaveGame()
                }
            }
            .setNegativeButton("Close", null)
            .show()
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
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putFloat(TIMING_OFFSET, timingOffset.toFloat())
            .apply()
    }

    private fun refreshPlaybackButton() {
        gameView?.invalidate()
    }

    private fun youtubeHtml(videoId: String, startSeconds: Double): String {
        val idJson = JSONObject.quote(videoId)
        val startJson = startSeconds.toString()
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
                      autoplay: 1, controls: 0, disablekb: 1, fs: 0,
                      playsinline: 1, rel: 0, iv_load_policy: 3,
                      enablejsapi: 1, origin: window.location.origin,
                      start: Math.floor(START_SECONDS)
                    },
                    events: {
                      onReady: function(event) {
                        event.target.seekTo(START_SECONDS, true);
                        event.target.playVideo();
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
                }
                refreshPlaybackButton()
                gameView?.invalidate()
            }
        }
    }

    private fun leaveGame() {
        releasePlaybackResources()
        buildLibrary()
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        youtubeView?.onResume()
        refreshPlaybackButton()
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
