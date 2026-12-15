package com.ahmedx360.rhythmgame

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

class RhythmGameView(
    context: Context,
    private val chart: RhythmChart,
    private val playbackSeconds: () -> Double,
    private val isPlaying: () -> Boolean
) : View(context) {
    private val judge = GameJudge(chart.notes)
    private val pointerLanes = mutableMapOf<Int, Int>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val laneColors = intArrayOf(
        Color.rgb(90, 170, 255),
        Color.rgb(190, 130, 255),
        Color.rgb(255, 120, 180)
    )
    private val background = Color.rgb(16, 10, 40)
    private val panel = Color.rgb(36, 23, 72)
    private val text = Color.rgb(240, 236, 255)
    private val muted = Color.rgb(160, 148, 200)
    private val hitY = 0.78f
    private val visibleSeconds = 2.4
    private val chords = chart.notes.indices
        .groupBy { chart.notes[it].time }
        .filterValues { it.size > 1 }

    private var timingOffset = 0.0
    private var completed = false
    private val frameTicker = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            invalidate()
            postDelayed(this, 16L)
        }
    }

    init {
        isFocusable = true
        isClickable = true
        keepScreenOn = true
        setBackgroundColor(background)
    }

    fun setTimingOffset(seconds: Double) {
        timingOffset = seconds.coerceIn(-0.30, 0.30)
        invalidate()
    }

    fun getTimingOffset(): Double = timingOffset

    private fun chartTime(): Double = max(0.0, playbackSeconds()) - timingOffset

    fun onPlaybackPaused() {
        judge.pause(chartTime())
        pointerLanes.clear()
        invalidate()
    }

    fun onPlaybackResumed() {
        judge.resume()
        invalidate()
    }

    fun resetRun() {
        completed = false
        judge.reset()
        pointerLanes.clear()
        invalidate()
    }

    fun finishRun() {
        completed = true
        judge.finish()
        invalidate()
    }

    private fun laneAt(x: Float): Int {
        val lane = (x / max(1f, width.toFloat()) * 3f).toInt()
        return lane.coerceIn(0, 2)
    }

    private fun handlePointerDown(event: MotionEvent, pointerIndex: Int) {
        val pointerId = event.getPointerId(pointerIndex)
        if (pointerLanes.containsKey(pointerId)) return
        val lane = laneAt(event.getX(pointerIndex))
        pointerLanes[pointerId] = lane
        val now = chartTime()
        if (isPlaying()) {
            judge.press(lane, pointerId, now)
        } else {
            judge.keepDown(lane, pointerId)
        }
        invalidate()
    }

    private fun handlePointerUp(event: MotionEvent, pointerIndex: Int) {
        val pointerId = event.getPointerId(pointerIndex)
        pointerLanes.remove(pointerId)
        judge.release(pointerId, chartTime())
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                handlePointerDown(event, event.actionIndex)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                handlePointerUp(event, event.actionIndex)
            MotionEvent.ACTION_CANCEL -> {
                pointerLanes.keys.toList().forEach { judge.release(it, chartTime()) }
                pointerLanes.clear()
            }
        }
        return true
    }

    private fun roundRect(
        canvas: Canvas, rect: RectF, color: Int, radius: Float, stroke: Float = 0f
    ) {
        paint.color = color
        paint.style = if (stroke > 0f) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = stroke
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawLabel(
        canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int,
        bold: Boolean = false, centered: Boolean = true
    ) {
        paint.color = color
        paint.textSize = size
        paint.typeface = if (bold) android.graphics.Typeface.DEFAULT_BOLD
        else android.graphics.Typeface.DEFAULT
        paint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
        canvas.drawText(value, x, y, paint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawColor(background)
        val top = h * 0.10f
        val bottom = h * 0.93f
        val laneWidth = w / 3f
        for (lane in 0..2) {
            val left = lane * laneWidth + 5f
            val right = (lane + 1) * laneWidth - 5f
            roundRect(
                canvas, RectF(left, top, right, bottom), panel, 18f
            )
            paint.color = laneColors[lane]
            paint.alpha = 70
            canvas.drawRoundRect(RectF(left + 2f, top + 3f, right - 2f, bottom), 16f, 16f, paint)
            paint.alpha = 255
            drawLabel(
                canvas,
                arrayOf("LEFT", "MIDDLE", "RIGHT")[lane],
                lane * laneWidth + laneWidth / 2f,
                h * 0.975f,
                min(13f, w / 42f),
                muted,
                true
            )
        }

        val current = chartTime()
        if (isPlaying()) judge.update(current)

        val lineY = h * hitY
        paint.color = Color.rgb(235, 225, 255)
        paint.strokeWidth = max(2f, h * 0.004f)
        canvas.drawLine(10f, lineY, w - 10f, lineY, paint)

        val range = h * 0.58f
        fun noteY(at: Double): Float {
            return lineY - (((at - current) / visibleSeconds).toFloat() * range)
        }

        val active = judge.activeNoteIndices()
        for (index in chart.notes.indices) {
            val note = chart.notes[index]
            val headDelta = note.time - current
            val tailDelta = note.time + note.duration - current
            if (headDelta > visibleSeconds || tailDelta < -0.35) continue
            if (note.duration > 0.0 && (!judge.isJudged(index) || active.contains(index))) {
                val headY = noteY(note.time)
                val tailY = noteY(note.time + note.duration)
                val laneCenter = (note.lane + 0.5f) * laneWidth
                paint.color = laneColors[note.lane]
                paint.alpha = if (active.contains(index)) 230 else 145
                paint.strokeWidth = max(12f, laneWidth * 0.22f)
                paint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(laneCenter, tailY, laneCenter, headY, paint)
                paint.alpha = 255
            }
        }

        for ((time, indexes) in chords) {
            val delta = time - current
            if (delta !in -0.2..visibleSeconds) continue
            val lanes = indexes.map { chart.notes[it].lane }
            if (lanes.size < 2 || indexes.all { judge.isJudged(it) }) continue
            val y = noteY(time)
            paint.color = Color.rgb(220, 205, 255)
            paint.alpha = 170
            paint.strokeWidth = max(3f, laneWidth * 0.035f)
            canvas.drawLine(
                (lanes.minOrNull()!! + 0.5f) * laneWidth,
                y,
                (lanes.maxOrNull()!! + 0.5f) * laneWidth,
                y,
                paint
            )
            paint.alpha = 255
        }

        for (index in chart.notes.indices) {
            val note = chart.notes[index]
            if (judge.isJudged(index) && !active.contains(index)) continue
            val delta = note.time - current
            if (delta !in -0.2..visibleSeconds) continue
            val x = (note.lane + 0.5f) * laneWidth
            val y = noteY(note.time)
            val radius = min(laneWidth * 0.23f, h * 0.035f)
            paint.color = Color.argb(60, 0, 0, 0)
            canvas.drawCircle(x, y + radius * 0.18f, radius * 1.16f, paint)
            paint.color = laneColors[note.lane]
            canvas.drawCircle(x, y, radius, paint)
            paint.color = Color.argb(155, 255, 255, 255)
            canvas.drawCircle(x - radius * 0.28f, y - radius * 0.30f, radius * 0.22f, paint)
        }

        drawLabel(canvas, "SCORE", 18f, 26f, 12f, muted, true, false)
        drawLabel(canvas, judge.score.toString(), 18f, 54f, 25f, text, true, false)
        drawLabel(canvas, "${String.format("%.1f", judge.accuracy)}%  ACCURACY", w - 18f, 29f, 13f, text, true)
        drawLabel(canvas, "COMBO  ${judge.combo}", w / 2f, 29f, 13f, muted, true)
        drawLabel(
            canvas,
            "${formatTime(current)} / ${formatTime(chart.duration)}",
            w / 2f,
            h - 8f,
            12f,
            muted
        )

        if (!isPlaying()) {
            paint.color = Color.argb(105, 5, 3, 20)
            canvas.drawRect(0f, 0f, w, h, paint)
            drawLabel(
                canvas,
                if (completed || current >= chart.duration) "SONG COMPLETE" else "PRESS PLAY TO START",
                w / 2f,
                h * 0.52f,
                min(21f, w / 17f),
                text,
                true
            )
            drawLabel(
                canvas,
                "Tap one lane · use multiple fingers for chords · hold for ribbons",
                w / 2f,
                h * 0.57f,
                min(12f, w / 30f),
                muted
            )
        } else if (judge.message.isNotEmpty()) {
            val color = when (judge.message) {
                "PERFECT", "HOLD!" -> Color.rgb(255, 221, 115)
                "MISS", "RELEASED" -> Color.rgb(255, 105, 135)
                else -> Color.rgb(100, 225, 215)
            }
            drawLabel(canvas, judge.message, w / 2f, h * 0.34f, 26f, color, true)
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
