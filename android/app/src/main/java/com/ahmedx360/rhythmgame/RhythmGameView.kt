package com.ahmedx360.rhythmgame

import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import java.util.Locale

private data class Star(
    val x: Float,
    val y: Float,
    val radius: Float,
    val alpha: Int,
    val phase: Float
)

private data class PopEffect(
    val lane: Int,
    val startedAt: Long
)

class RhythmGameView(
    context: Context,
    private val chart: RhythmChart,
    private val playbackSeconds: () -> Double,
    private val isPlaying: () -> Boolean,
    private val difficulty: GameDifficulty = GameDifficulty.NORMAL
) : View(context) {
    companion object {
        private const val TOUCH_TRACE_TAG = "RhythmTouch"
    }

    private val session = GameplaySession(chart.notes, difficulty)
    private val judge = session.judge
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Color.rgb(250, 246, 255)
    private val muted = Color.rgb(194, 177, 223)
    private val gold = Color.rgb(255, 207, 126)
    private var activeTheme = GameTheme.GALAXY
    private var purple = intArrayOf(
        0xFFFFE9FF.toInt(), 0xFFE35BFF.toInt(),
        0xFFB236E8.toInt(), 0xFF5721A5.toInt()
    )
    private var laneColors = intArrayOf(
        0xFF8DADFF.toInt(), 0xFFCE8CFF.toInt(), 0xFFF28CFF.toInt()
    )
    private var effectsEnabled = true
    private var hdGraphicsEnabled = true
    private var vibrationEnabled = false
    private var shakeSlashEnabled = true
    private var shakeUntil = 0L
    private val stars = run {
        val random = Random(741)
        List(105) {
            Star(
                random.nextFloat(),
                random.nextFloat(),
                0.7f + random.nextFloat() * 1.8f,
                55 + random.nextInt(150),
                random.nextFloat() * (PI.toFloat() * 2f)
            )
        }
    }
    private val popEffects = mutableListOf<PopEffect>()
    // Screen-space Y cutoff captured at initial hold contact. X is derived from the lane centerline.
    private val holdTouchCutoffs = mutableMapOf<Int, Float>()
    private val chords = chart.notes.indices
        .groupBy { chart.notes[it].time }
        .filterValues { it.size > 1 }

    private var timingOffset = 0.0
    private var completed = false
    private var onMenuClick: (() -> Unit)? = null
    private var onRunFinished: ((GameRunSummary) -> Unit)? = null
    private val baseVisibleSeconds = 2.45
    private var chartBubbleSpacing = 2.0f
    private var orbSprite: Bitmap? = null

    private val frameTicker = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            invalidate()
            postOnAnimation(this)
        }
    }

    init {
        isFocusable = true
        isClickable = true
        keepScreenOn = true
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        rebuildOrbSprite()
        Log.i(
            TOUCH_TRACE_TAG,
            "GAME_START notes=${chart.notes.size} duration=${chart.duration} difficulty=${difficulty.name} " +
                "hitWindow=${difficulty.hitWindow} missWindow=${difficulty.missWindow} " +
                "spacing=${chartBubbleSpacing} size=${width}x${height}"
        )
        contentDescription = "Three-lane rhythm game. Tap the glowing targets at the bottom."
    }

    fun setOnMenuClickListener(listener: () -> Unit) {
        onMenuClick = listener
    }

    fun setOnRunFinishedListener(listener: (GameRunSummary) -> Unit) {
        onRunFinished = listener
    }

    fun setTimingOffset(seconds: Double) {
        timingOffset = seconds.coerceIn(-0.30, 0.30)
        invalidate()
    }

    fun getTimingOffset(): Double = timingOffset

    fun setChartBubbleSpacing(value: Float) {
        chartBubbleSpacing = value.coerceIn(1.00f, 3.00f)
        invalidate()
    }

    fun applyVisualOptions(
        theme: GameTheme,
        effects: Boolean,
        hdGraphics: Boolean,
        vibration: Boolean,
        shakeSlash: Boolean,
        bubbleSpacing: Float = 1.0f
    ) {
        chartBubbleSpacing = bubbleSpacing.coerceIn(0.50f, 2.00f)
        activeTheme = theme
        rebuildOrbSprite()
        effectsEnabled = effects
        hdGraphicsEnabled = hdGraphics
        vibrationEnabled = vibration
        shakeSlashEnabled = shakeSlash
        purple = intArrayOf(
            theme.orbHighlight,
            theme.orbMid,
            blendColor(theme.orbMid, theme.orbDeep, 0.45f),
            theme.orbDeep
        )
        laneColors = intArrayOf(theme.laneLeft, theme.laneMiddle, theme.laneRight)
        invalidate()
    }

    private fun blendColor(first: Int, second: Int, amount: Float): Int {
        val inverse = 1f - amount
        return Color.rgb(
            (Color.red(first) * inverse + Color.red(second) * amount).toInt(),
            (Color.green(first) * inverse + Color.green(second) * amount).toInt(),
            (Color.blue(first) * inverse + Color.blue(second) * amount).toInt()
        )
    }

    private fun chartTime(): Double = max(0.0, playbackSeconds()) - timingOffset

    fun onPlaybackPaused() {
        session.pause(chartTime())
        invalidate()
    }

    fun onPlaybackResumed() {
        session.resume()
        invalidate()
    }

    fun resetRun() {
        completed = false
        session.reset()
        popEffects.clear()
        invalidate()
    }

    fun finishRun() {
        if (completed) return
        completed = true
        judge.finish()
        invalidate()
        onRunFinished?.invoke(
            GameRunSummary(
                score = judge.score,
                accuracy = judge.accuracy,
                maxCombo = judge.maxCombo,
                hits = judge.hits,
                misses = judge.misses
            )
        )
    }

    private fun laneAt(x: Float): Int {
        val lane = (x / max(1f, width.toFloat()) * 3f).toInt()
        return lane.coerceIn(0, 2)
    }

    private fun targetY(): Float = height * 0.885f

    private fun spawnPop(lane: Int) {
        popEffects += PopEffect(lane, SystemClock.uptimeMillis())
    }

    private fun noteTrace(index: Int?): String {
        if (index == null) return "none"
        val note = judge.noteAt(index) ?: return "index=$index missing"
        return "index=$index time=${"%.4f".format(Locale.US, note.time)} lane=${note.lane} " +
            "duration=${"%.3f".format(Locale.US, note.duration)}"
    }

    private fun pendingLaneTrace(lane: Int, current: Double): String {
        val visibleSeconds = baseVisibleSeconds / chartBubbleSpacing
        return chart.notes.indices.asSequence()
            .filter { index ->
                val note = chart.notes[index]
                note.lane == lane && !judge.isJudged(index) &&
                    note.time - current in -0.25..(visibleSeconds + 0.1)
            }
            .take(5)
            .joinToString(";") { index ->
                val note = chart.notes[index]
                "${index}@${"%.3f".format(Locale.US, note.time)}" +
                    "(dt=${"%.3f".format(Locale.US, note.time - current)})"
            }
            .ifEmpty { "none" }
    }

    private fun handlePointerDown(event: MotionEvent, pointerIndex: Int) {
        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        if (pointerIndex == 0 && y < height * 0.13f && x > width * 0.82f) {
            onMenuClick?.invoke()
            return
        }

        val pointerId = event.getPointerId(pointerIndex)
        val lane = laneAt(x)
        val current = chartTime()
        val playing = isPlaying()
        val hitsBefore = judge.hits
        val missesBefore = judge.misses
        val accepted = session.pointerDown(
            pointerId, lane, current, playing, eventTimeMillis = event.eventTime
        )
        Log.i(
            TOUCH_TRACE_TAG,
            "DOWN action=${event.actionMasked} actionIndex=$pointerIndex pointers=${event.pointerCount} " +
                "id=$pointerId lane=$lane xy=(${"%.1f".format(Locale.US, x)},${"%.1f".format(Locale.US, y)}) " +
                "eventTimeMs=${event.eventTime} uptimeMs=${SystemClock.uptimeMillis()} " +
                "chartTime=${"%.4f".format(Locale.US, current)} playing=$playing accepted=$accepted " +
                "decision=${session.lastPointerDownDecision} " +
                "hit=${if (accepted) noteTrace(judge.lastPressedNoteIndex) else "n/a"} " +
                "hitDelta=${judge.hits - hitsBefore} missDelta=${judge.misses - missesBefore} " +
                "totals=${judge.hits}/${judge.misses} pendingLane=${pendingLaneTrace(lane, current)}"
        )
        if (!accepted) return
        if (playing) {
            val holdIndex = judge.lastPressedNoteIndex
            if (holdIndex != null && chart.notes[holdIndex].duration > 0.0 &&
                session.activeNoteIndices().contains(holdIndex)
            ) {
                // Clip the sustain trail at the initial touch height; rendering keeps it centered in its lane.
                holdTouchCutoffs[holdIndex] = y
            }
            if (effectsEnabled) spawnPop(lane)
            if (vibrationEnabled) performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            if (shakeSlashEnabled) shakeUntil = SystemClock.uptimeMillis() + 85L
        }
        invalidate()
    }

    private fun handlePointerUp(event: MotionEvent, pointerIndex: Int) {
        val pointerId = event.getPointerId(pointerIndex)
        val pressedBefore = (0..2).filter { session.isLanePressed(it) }
        val current = chartTime()
        val activeBeforeRelease = session.activeNoteIndices()
        val released = session.pointerUp(pointerId, current)
        val activeAfterRelease = session.activeNoteIndices()
        (activeBeforeRelease - activeAfterRelease).forEach { holdTouchCutoffs.remove(it) }
        Log.i(
            TOUCH_TRACE_TAG,
            "UP action=${event.actionMasked} actionIndex=$pointerIndex pointers=${event.pointerCount} " +
                "id=$pointerId eventTimeMs=${event.eventTime} " +
                "chartTime=${"%.4f".format(Locale.US, current)} released=$released " +
                "pressedLanesBefore=$pressedBefore totals=${judge.hits}/${judge.misses}"
        )
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                Log.i(
                    TOUCH_TRACE_TAG,
                    "EVENT action=${event.actionMasked} pointers=${event.pointerCount} " +
                        "actionIndex=${event.actionIndex} eventTimeMs=${event.eventTime}"
                )
                handlePointerDown(event, event.actionIndex)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                Log.i(
                    TOUCH_TRACE_TAG,
                    "EVENT action=${event.actionMasked} pointers=${event.pointerCount} " +
                        "actionIndex=${event.actionIndex} eventTimeMs=${event.eventTime}"
                )
                handlePointerUp(event, event.actionIndex)
            }
            MotionEvent.ACTION_CANCEL -> {
                Log.i(
                    TOUCH_TRACE_TAG,
                    "CANCEL pointers=${event.pointerCount} eventTimeMs=${event.eventTime} " +
                        "chartTime=${"%.4f".format(Locale.US, chartTime())}"
                )
                session.cancel(chartTime())
            }
        }
        return true
    }

    private fun drawText(
        canvas: Canvas,
        value: String,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
        bold: Boolean = false,
        align: Paint.Align = Paint.Align.CENTER
    ) {
        paint.shader = null
        paint.color = color
        paint.alpha = 255
        paint.textSize = size
        paint.textAlign = align
        paint.typeface = if (bold) android.graphics.Typeface.create(
            "sans-serif-condensed",
            android.graphics.Typeface.BOLD
        ) else android.graphics.Typeface.create(
            "sans-serif",
            android.graphics.Typeface.NORMAL
        )
        canvas.drawText(value, x, y, paint)
    }

    private fun drawBackground(canvas: Canvas, w: Float, h: Float, now: Long) {
        canvas.drawColor(Color.rgb(12, 5, 24))
        paint.shader = RadialGradient(
            w * 0.50f,
            h * 0.12f,
            w * 0.95f,
            intArrayOf(
                activeTheme.backgroundTop,
                blendColor(activeTheme.backgroundTop, activeTheme.backgroundBottom, 0.5f),
                activeTheme.backgroundBottom
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        paint.shader = RadialGradient(
            w * 0.08f,
            h * 0.68f,
            w * 0.55f,
            intArrayOf(0x553D42FF, 0x11372A88, Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h * 0.36f, w * 0.55f, h, paint)
        paint.shader = null

        for (star in stars) {
            val twinkle = (sin(now / 580.0 + star.phase) * 0.30 + 0.70).toFloat()
            paint.color = Color.WHITE
            paint.alpha = (star.alpha * twinkle).toInt().coerceIn(15, 220)
            canvas.drawCircle(star.x * w, star.y * h, star.radius, paint)
        }
        paint.alpha = 255
        paint.shader = null
    }

    private fun roadEdges(y: Float, w: Float, h: Float): Pair<Float, Float> {
        val top = h * 0.205f
        val bottom = h * 0.955f
        val t = ((y - top) / (bottom - top)).coerceIn(0f, 1f)
        val left = w * (0.325f + (0.035f - 0.325f) * t)
        val right = w * (0.675f + (0.965f - 0.675f) * t)
        return left to right
    }

    private fun laneCenter(lane: Int, y: Float, w: Float, h: Float): Float {
        val (left, right) = roadEdges(y, w, h)
        return left + (lane + 0.5f) * (right - left) / 3f
    }

    private fun drawRoad(canvas: Canvas, w: Float, h: Float) {
        val top = h * 0.205f
        val bottom = h * 0.955f
        val (topLeft, topRight) = roadEdges(top, w, h)
        val (bottomLeft, bottomRight) = roadEdges(bottom, w, h)
        val road = Path().apply {
            moveTo(topLeft, top)
            lineTo(topRight, top)
            lineTo(bottomRight, bottom)
            lineTo(bottomLeft, bottom)
            close()
        }

        paint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(
                activeTheme.roadTop,
                blendColor(activeTheme.roadTop, activeTheme.roadBottom, 0.55f),
                activeTheme.roadBottom
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(road, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = 0xAA090713.toInt()
        paint.strokeWidth = max(15f, w * 0.045f)
        canvas.drawPath(road, paint)
        paint.color = 0xFF7C7590.toInt()
        paint.strokeWidth = max(4f, w * 0.012f)
        canvas.drawPath(road, paint)
        paint.color = 0x88D7C8F4.toInt()
        paint.strokeWidth = max(1.5f, w * 0.0035f)
        canvas.drawPath(road, paint)
        paint.style = Paint.Style.FILL

        for (divider in 1..2) {
            val topX = topLeft + (topRight - topLeft) * divider / 3f
            val bottomX = bottomLeft + (bottomRight - bottomLeft) * divider / 3f
            paint.color = 0x667A6A9B.toInt()
            paint.strokeWidth = max(2f, w * 0.005f)
            canvas.drawLine(topX, top, bottomX, bottom, paint)
        }

        // Subtle perspective bands make the track feel like a physical cabinet lane.
        for (index in 1..5) {
            val t = index / 6f
            val y = top + (bottom - top) * t * t
            val (left, right) = roadEdges(y, w, h)
            paint.color = 0x227D70A6.toInt()
            paint.strokeWidth = 1f
            canvas.drawLine(left, y, right, y, paint)
        }
    }

    private fun rebuildOrbSprite() {
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val spriteCanvas = Canvas(bitmap)
        val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        spritePaint.shader = RadialGradient(
            46f, 38f, 88f,
            intArrayOf(Color.WHITE, purple[0], purple[1], purple[2], purple[3]),
            floatArrayOf(0f, 0.20f, 0.48f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )
        spriteCanvas.drawCircle(64f, 64f, 58f, spritePaint)
        spritePaint.shader = null
        spritePaint.style = Paint.Style.STROKE
        spritePaint.strokeWidth = 3f
        spritePaint.color = 0xCCF8E9FF.toInt()
        spriteCanvas.drawCircle(64f, 64f, 55f, spritePaint)
        spritePaint.style = Paint.Style.FILL
        spritePaint.color = Color.WHITE
        spritePaint.alpha = 175
        spriteCanvas.drawCircle(46f, 43f, 11f, spritePaint)
        orbSprite?.recycle()
        orbSprite = bitmap
    }

    private fun drawOrb(canvas: Canvas, x: Float, y: Float, radius: Float, lane: Int, alpha: Int = 255) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0x88000000.toInt()
        paint.alpha = (105 * alpha / 255f).toInt()
        canvas.drawCircle(x, y + radius * 0.20f, radius * 1.05f, paint)
        val sprite = orbSprite ?: return
        paint.alpha = alpha
        val scaledRadius = radius * 1.16f
        canvas.drawBitmap(sprite, null, RectF(x - scaledRadius, y - scaledRadius, x + scaledRadius, y + scaledRadius), paint)
        paint.alpha = 255
    }

    private fun drawNotes(canvas: Canvas, w: Float, h: Float, current: Double) {
        // At the chart timestamp, each note head must be centered on the tap targets.
        val lineY = targetY()
        val range = h * 0.59f
        val visibleSeconds = baseVisibleSeconds / chartBubbleSpacing
        fun noteY(at: Double): Float =
            lineY - (((at - current) / visibleSeconds).toFloat() * range)

        val active = session.activeNoteIndices()
        // Holds can also end automatically at their chart endpoint or after
        // the pause-resume grace period, so discard stale touch anchors here.
        holdTouchCutoffs.keys.removeAll { it !in active }
        for (index in chart.notes.indices) {
            val note = chart.notes[index]
            val headDelta = note.time - current
            val tailDelta = note.time + note.duration - current
            if (headDelta > visibleSeconds || tailDelta < -0.35) continue
            if (note.duration > 0.0 && (!judge.isJudged(index) || active.contains(index))) {
                val headY = noteY(note.time)
                val tailY = noteY(note.time + note.duration)
                val headX = laneCenter(note.lane, headY, w, h)
                val tailX = laneCenter(note.lane, tailY, w, h)
                val touchCutoffY = if (active.contains(index)) holdTouchCutoffs[index] else null
                val trailEndY = touchCutoffY ?: headY
                // The endpoint follows the lane centerline, not the finger's horizontal offset.
                // Since laneCenter varies linearly with Y, this keeps the sustain trail straight.
                val trailEndX = laneCenter(note.lane, trailEndY, w, h)
                paint.color = laneColors[note.lane]
                paint.alpha = if (active.contains(index)) 230 else 150
                paint.strokeWidth = max(16f, w * 0.060f)
                paint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(tailX, tailY, trailEndX, trailEndY, paint)
                paint.alpha = 255
            }
        }

        for ((time, indexes) in chords) {
            val delta = time - current
            if (delta !in -0.2..visibleSeconds) continue
            if (indexes.size < 2 || indexes.all { judge.isJudged(it) }) continue
            val y = noteY(time)
            val xs = indexes.map { laneCenter(chart.notes[it].lane, y, w, h) }
            paint.color = 0xAADDCCFF.toInt()
            paint.strokeWidth = max(2.5f, w * 0.008f)
            canvas.drawLine(xs.minOrNull() ?: 0f, y, xs.maxOrNull() ?: 0f, y, paint)
        }

        for (index in chart.notes.indices) {
            val note = chart.notes[index]
            if (!session.isNoteSpriteVisible(index, current, visibleSeconds)) continue
            val y = noteY(note.time)
            val x = laneCenter(note.lane, y, w, h)
            val baseRadius = min(w * 0.084f, h * 0.048f)
            val perspective = ((y - h * 0.205f) / (h * 0.955f - h * 0.205f)).coerceIn(0f, 1f)
            // Keep distant notes readable while making notes grow clearly toward the hit line.
            val radius = baseRadius * (0.38f + 0.62f * perspective)
            drawOrb(canvas, x, y, radius, note.lane)
        }
    }

    private fun drawHitTargets(canvas: Canvas, w: Float, h: Float, now: Long) {
        // Keep the horizontal guide aligned with the note arrival point and target centers.
        val hitLine = targetY()
        paint.color = 0xCCF5C879.toInt()
        paint.strokeWidth = max(2f, h * 0.003f)
        canvas.drawLine(w * 0.04f, hitLine, w * 0.96f, hitLine, paint)

        val y = targetY()
        val radius = min(w * 0.090f, h * 0.054f)
        for (lane in 0..2) {
            val x = laneCenter(lane, y, w, h)
            val pressed = session.isLanePressed(lane)
            paint.shader = null
            paint.color = 0x66000000
            canvas.drawCircle(x, y + radius * 0.18f, radius * 1.18f, paint)

            paint.shader = RadialGradient(
                x, y, radius * 1.55f,
                intArrayOf(0x55F9D8FF, 0x224E37C8, Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(x, y, radius * 1.9f, paint)
            paint.shader = null

            paint.color = 0xFF4D3E5D.toInt()
            canvas.drawCircle(x, y, radius * 1.12f, paint)
            paint.color = 0xFFE8DCEB.toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(3f, radius * 0.12f)
            canvas.drawCircle(x, y, radius * 1.02f, paint)
            paint.style = Paint.Style.FILL

            paint.shader = RadialGradient(
                x - radius * 0.24f,
                y - radius * 0.30f,
                radius * 1.18f,
                intArrayOf(
                    Color.WHITE,
                    Color.rgb(255, 174, 255),
                    Color.rgb(194, 65, 240),
                    Color.rgb(89, 27, 155)
                ),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(x, y, radius * 0.84f, paint)
            paint.shader = null

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1.5f, radius * 0.045f)
            paint.color = 0xFFF9E9FF.toInt()
            canvas.drawCircle(x, y, radius * 0.84f, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            paint.alpha = 190
            canvas.drawCircle(x - radius * 0.27f, y - radius * 0.27f, radius * 0.17f, paint)
            paint.alpha = 255

            if (pressed && isPlaying()) {
                paint.color = activeTheme.accent
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = radius * 0.09f
                canvas.drawCircle(x, y, radius * 1.30f, paint)
                paint.style = Paint.Style.FILL
            }
        }
    }

    private fun drawPopEffects(canvas: Canvas, w: Float, h: Float, now: Long) {
        val iterator = popEffects.iterator()
        while (iterator.hasNext()) {
            val effect = iterator.next()
            val age = now - effect.startedAt
            if (age > 420L) {
                iterator.remove()
                continue
            }
            val progress = (age / 420f).coerceIn(0f, 1f)
            val x = laneCenter(effect.lane, targetY(), w, h)
            val y = targetY()
            val base = min(w * 0.09f, h * 0.054f)
            val alpha = (255 * (1f - progress)).toInt()

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1.5f, base * (0.12f - 0.06f * progress))
            paint.color = Color.argb(alpha, 255, 226, 255)
            canvas.drawCircle(x, y, base * (1.0f + progress * 1.5f), paint)
            paint.color = Color.argb(
                alpha,
                Color.red(activeTheme.accent),
                Color.green(activeTheme.accent),
                Color.blue(activeTheme.accent)
            )
            paint.strokeWidth = max(1f, base * 0.045f)
            canvas.drawCircle(x, y, base * (0.72f + progress * 1.75f), paint)
            paint.style = Paint.Style.FILL

            for (particle in 0 until 9) {
                val angle = particle * (PI.toFloat() * 2f / 9f) + 0.2f
                val distance = base * (0.45f + progress * 1.45f)
                val px = x + cos(angle) * distance
                val py = y + sin(angle) * distance
                paint.color = Color.argb(alpha, 255, 231, 255)
                if (hdGraphicsEnabled || particle < 5) {
                    canvas.drawCircle(px, py, max(1.5f, base * (0.07f * (1f - progress))), paint)
                }
            }
        }
    }

    private fun drawScorePanel(canvas: Canvas, w: Float, h: Float) {
        val left = w * 0.16f
        val right = w * 0.84f
        val top = h * 0.018f
        val bottom = h * 0.105f
        val rect = RectF(left, top, right, bottom)

        paint.color = 0xCC09090F.toInt()
        canvas.drawRoundRect(rect, 12f, 12f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(2f, w * 0.009f)
        paint.color = 0xFF4B4650.toInt()
        canvas.drawRoundRect(rect, 12f, 12f, paint)
        paint.style = Paint.Style.FILL
        paint.color = text
        drawText(canvas, judge.score.toString(), w * 0.5f, h * 0.064f, min(58f, w * 0.132f), text, true)
    }

    private fun drawMenuButton(canvas: Canvas, w: Float, h: Float) {
        val x = w * 0.91f
        val y = h * 0.055f
        val radius = min(w * 0.055f, 28f)
        paint.color = 0xFF4C4054.toInt()
        canvas.drawCircle(x, y, radius * 1.16f, paint)
        paint.color = gold
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f
        canvas.drawCircle(x, y, radius * 1.08f, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xFF17101E.toInt()
        canvas.drawCircle(x, y, radius * 0.91f, paint)
        paint.color = text
        paint.strokeWidth = max(3.5f, radius * 0.20f)
        paint.strokeCap = Paint.Cap.ROUND
        val gap = radius * 0.35f
        for (offset in -1..1) {
            val barX = x + offset * gap
            canvas.drawLine(barX, y - radius * 0.35f, barX, y + radius * 0.35f, paint)
        }
    }

    private fun drawStatBadges(canvas: Canvas, w: Float, h: Float) {
        val centerY = h * 0.385f
        val badgeHeight = h * 0.086f
        // Keep the stat capsules in the side gutters, clear of the playable highway.
        val leftRect = RectF(-w * 0.055f, centerY - badgeHeight / 2f, w * 0.135f, centerY + badgeHeight / 2f)
        val rightRect = RectF(w * 0.865f, centerY - badgeHeight / 2f, w * 1.055f, centerY + badgeHeight / 2f)

        for (rect in listOf(leftRect, rightRect)) {
            paint.color = 0xFF08080F.toInt()
            canvas.drawRoundRect(rect, badgeHeight * 0.5f, badgeHeight * 0.5f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(2f, w * 0.008f)
            paint.color = gold
            canvas.drawRoundRect(rect, badgeHeight * 0.5f, badgeHeight * 0.5f, paint)
            paint.style = Paint.Style.FILL
        }

        drawText(
            canvas,
            "${judge.multiplier} x",
            w * 0.065f,
            centerY - h * 0.002f,
            min(56f, w * 0.128f),
            text,
            true
        )
        drawText(
            canvas,
            judge.combo.toString(),
            w * 0.065f,
            centerY + h * 0.032f,
            min(52f, w * 0.118f),
            text,
            true
        )
        drawText(
            canvas,
            "${judge.accuracy.toInt()} %",
            w * 0.935f,
            centerY + h * 0.010f,
            min(42f, w * 0.096f),
            text,
            true
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val nowMillis = SystemClock.uptimeMillis()
        drawBackground(canvas, w, h, nowMillis)
        drawRoad(canvas, w, h)

        val current = chartTime()
        if (isPlaying()) {
            val missesBefore = judge.misses
            judge.update(current)
            if (judge.misses > missesBefore) {
                val missed = judge.lastMissedNoteIndices.joinToString(";") { index -> noteTrace(index) }
                Log.i(
                    TOUCH_TRACE_TAG,
                    "MISS_UPDATE chartTime=${"%.4f".format(Locale.US, current)} " +
                        "newMisses=${judge.misses - missesBefore} missed=[$missed] " +
                        "totals=${judge.hits}/${judge.misses}"
                )
            }
        }

        val shake = shakeSlashEnabled && nowMillis < shakeUntil
        if (shake) canvas.save()
        if (shake) canvas.translate(sin(nowMillis.toDouble() / 10.0).toFloat() * 2.2f, 0f)
        drawNotes(canvas, w, h, current)
        drawHitTargets(canvas, w, h, nowMillis)
        if (effectsEnabled) drawPopEffects(canvas, w, h, nowMillis)
        if (shake) canvas.restore()
        drawScorePanel(canvas, w, h)
        drawMenuButton(canvas, w, h)
        drawStatBadges(canvas, w, h)

        if (!isPlaying() && !completed) {
            paint.color = 0xAA090712.toInt()
            val label = RectF(w * 0.33f, h * 0.765f, w * 0.67f, h * 0.815f)
            canvas.drawRoundRect(label, h * 0.025f, h * 0.025f, paint)
            drawText(canvas, "PAUSED", w * 0.5f, h * 0.798f, min(29f, w * 0.066f), text, true)
        } else if (completed || current >= chart.duration) {
            drawText(canvas, "SONG COMPLETE", w * 0.5f, h * 0.40f, min(34f, w * 0.078f), text, true)
        } else if (judge.message.isNotEmpty()) {
            val color = when (judge.message) {
                "PERFECT", "HOLD!" -> gold
                "MISS", "RELEASED" -> Color.rgb(255, 116, 154)
                else -> Color.rgb(143, 245, 226)
            }
            drawText(canvas, judge.message, w * 0.5f, h * 0.355f, min(42f, w * 0.096f), color, true)
        }
    }

    private fun formatTime(seconds: Double): String {
        val value = max(0, seconds.toInt())
        return "%02d:%02d".format(value / 60, value % 60)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(frameTicker)
        post(frameTicker)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameTicker)
        super.onDetachedFromWindow()
    }
}