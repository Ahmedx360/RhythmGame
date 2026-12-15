package com.ahmedx360.rhythmgame

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RhythmGameViewTouchRegressionTest {
    companion object {
        private const val WIDTH = 420
        private const val HEIGHT = 840
        private const val FIRST_NOTE_TIME = 1.00
        private const val SECOND_NOTE_TIME = 1.16
    }

    private data class Harness(
        val view: RhythmGameView,
        val playback: DoubleArray,
        val notes: List<ChartNote>
    )

    private fun createHarness(): Harness {
        val notes = listOf(
            ChartNote(time = FIRST_NOTE_TIME, lane = 1, duration = 0.0),
            ChartNote(time = SECOND_NOTE_TIME, lane = 1, duration = 0.0)
        )
        val chart = RhythmChart(
            notes = notes,
            duration = 4.0,
            bpm = 120.0,
            difficulty = "TEST"
        )
        val playback = doubleArrayOf(1.02)
        val view = RhythmGameView(
            RuntimeEnvironment.getApplication(),
            chart,
            playbackSeconds = { playback[0] },
            isPlaying = { true },
            difficulty = GameDifficulty.EASY
        )
        val widthSpec = View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, WIDTH, HEIGHT)
        return Harness(view, playback, notes)
    }

    private fun tapMiddleLane(view: RhythmGameView, eventTime: Long) {
        val x = WIDTH * 0.5f
        val y = HEIGHT * 0.84f

        val down = MotionEvent.obtain(
            eventTime,
            eventTime,
            MotionEvent.ACTION_DOWN,
            x,
            y,
            0
        )
        try {
            assertTrue("ACTION_DOWN must reach the game view", view.dispatchTouchEvent(down))
        } finally {
            down.recycle()
        }

        val up = MotionEvent.obtain(
            eventTime,
            eventTime + 1L,
            MotionEvent.ACTION_UP,
            x,
            y,
            0
        )
        try {
            assertTrue("ACTION_UP must reach the game view", view.dispatchTouchEvent(up))
        } finally {
            up.recycle()
        }
    }

    private fun drawFrame(view: RhythmGameView): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun secondNoteCenter(note: ChartNote, current: Double): Pair<Int, Int> {
        val width = WIDTH.toFloat()
        val height = HEIGHT.toFloat()
        val hitLineY = height * 0.815f
        val range = height * 0.59f
        val visibleSeconds = 2.45 / 2.0 // The view's default chart spacing is 200%.
        val y = hitLineY - (((note.time - current) / visibleSeconds).toFloat() * range)

        val top = height * 0.205f
        val bottom = height * 0.955f
        val perspective = ((y - top) / (bottom - top)).coerceIn(0f, 1f)
        val left = width * (0.325f + (0.035f - 0.325f) * perspective)
        val right = width * (0.675f + (0.965f - 0.675f) * perspective)
        val x = left + (note.lane + 0.5f) * (right - left) / 3f
        return x.roundToInt() to y.roundToInt()
    }

    private fun countPurpleOrbPixels(bitmap: Bitmap, point: Pair<Int, Int>): Int {
        // The orb uses a radial gradient and a highlight offset from its
        // geometric centre, so checking one exact pixel is brittle.
        // Count saturated purple pixels across the expected sprite footprint.
        var matchingPixels = 0
        val radius = 44
        val minX = (point.first - radius).coerceAtLeast(0)
        val maxX = (point.first + radius).coerceAtMost(bitmap.width - 1)
        val minY = (point.second - radius).coerceAtLeast(0)
        val maxY = (point.second + radius).coerceAtMost(bitmap.height - 1)

        for (y in minY..maxY) {
            for (x in minX..maxX) {
                val color = bitmap.getPixel(x, y)
                if (Color.red(color) > Color.green(color) + 12 &&
                    Color.blue(color) > Color.green(color) + 12 &&
                    Color.blue(color) > 100
                ) {
                    matchingPixels++
                }
            }
        }
        return matchingPixels
    }

    @Test
    fun oneTapLeavesTheSecondBubbleRenderedUntilItsOwnMissDeadline() {
        val harness = createHarness()
        val secondNote = harness.notes[1]

        val beforeTap = drawFrame(harness.view)
        val initialCenter = secondNoteCenter(secondNote, harness.playback[0])
        val initialPurplePixels = countPurpleOrbPixels(beforeTap, initialCenter)
        assertTrue(
            "The second same-lane bubble must be visible before input; " +
                "center=$initialCenter purplePixels=$initialPurplePixels",
            initialPurplePixels >= 50
        )
        beforeTap.recycle()

        tapMiddleLane(harness.view, eventTime = 10L)
        val afterOneTap = drawFrame(harness.view)
        val remainingPurplePixels = countPurpleOrbPixels(afterOneTap, initialCenter)
        assertTrue(
            "A single pointer tap must remove only the closest bubble; " +
                "the next sprite must remain drawn; center=$initialCenter " +
                "purplePixels=$remainingPurplePixels",
            remainingPurplePixels >= 50
        )
        afterOneTap.recycle()

        val afterFirstTap = harness.view.currentRunSummary()
        assertEquals(1, afterFirstTap.hits)
        assertEquals(0, afterFirstTap.misses)

        // EASY has a 270 ms miss window. At 1.35 s the second note's
        // deadline (1.43 s) has not elapsed, so it must not be marked missed.
        harness.playback[0] = 1.35
        drawFrame(harness.view).recycle()
        assertEquals(0, harness.view.currentRunSummary().misses)

        // Crossing the second note's own deadline produces exactly one miss.
        harness.playback[0] = 1.44
        drawFrame(harness.view).recycle()
        assertEquals(1, harness.view.currentRunSummary().hits)
        assertEquals(1, harness.view.currentRunSummary().misses)

        var finalSummary: GameRunSummary? = null
        harness.view.setOnRunFinishedListener { finalSummary = it }
        harness.view.finishRun()
        assertEquals(1, finalSummary?.hits)
        assertEquals(1, finalSummary?.misses)
    }

    @Test
    fun twoSeparatePointerTapsCanHitBothCloseSameLaneBubbles() {
        val harness = createHarness()

        tapMiddleLane(harness.view, eventTime = 20L)
        val frameAfterFirstTap = drawFrame(harness.view)
        val secondPoint = secondNoteCenter(harness.notes[1], harness.playback[0])
        val remainingPurplePixels = countPurpleOrbPixels(frameAfterFirstTap, secondPoint)
        assertTrue(
            "The second bubble must remain visible after the first tap; " +
                "center=$secondPoint purplePixels=$remainingPurplePixels",
            remainingPurplePixels >= 50
        )
        frameAfterFirstTap.recycle()
        assertEquals(1, harness.view.currentRunSummary().hits)

        harness.playback[0] = SECOND_NOTE_TIME
        tapMiddleLane(harness.view, eventTime = 30L)
        drawFrame(harness.view).recycle()

        var finalSummary: GameRunSummary? = null
        harness.view.setOnRunFinishedListener { finalSummary = it }
        harness.view.finishRun()

        assertEquals(2, finalSummary?.hits)
        assertEquals(0, finalSummary?.misses)
    }
}
