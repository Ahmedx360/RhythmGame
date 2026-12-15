package com.ahmedx360.rhythmgame

import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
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

    private fun drawFrame(view: RhythmGameView) {
        val bitmap = android.graphics.Bitmap.createBitmap(WIDTH, HEIGHT, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        bitmap.recycle()
    }

    @Test
    fun oneTapLeavesTheSecondBubbleVisibleUntilItsOwnMissDeadline() {
        val harness = createHarness()

        assertTrue(harness.view.isNoteSpriteVisible(0, harness.playback[0]))
        assertTrue(harness.view.isNoteSpriteVisible(1, harness.playback[0]))

        tapMiddleLane(harness.view, eventTime = 10L)

        val afterFirstTap = harness.view.currentRunSummary()
        assertEquals(1, afterFirstTap.hits)
        assertEquals(0, afterFirstTap.misses)
        assertFalse("The first bubble was hit and should no longer be drawn",
            harness.view.isNoteSpriteVisible(0, harness.playback[0]))
        assertTrue("One tap must leave the second same-lane bubble visible",
            harness.view.isNoteSpriteVisible(1, harness.playback[0]))

        // EASY has a 270 ms miss window. At 1.35 s the second note's
        // deadline (1.43 s) has not elapsed, so it must not be marked missed.
        harness.playback[0] = 1.35
        drawFrame(harness.view)
        assertEquals(0, harness.view.currentRunSummary().misses)
        assertTrue(harness.view.isNoteSpriteVisible(1, harness.playback[0]))

        // Crossing the second note's own deadline produces exactly one miss.
        harness.playback[0] = 1.44
        harness.view.draw(android.graphics.Canvas(
            android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        ))
        assertEquals(1, harness.view.currentRunSummary().hits)
        assertEquals(1, harness.view.currentRunSummary().misses)
        assertFalse(harness.view.isNoteSpriteVisible(1, harness.playback[0]))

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
        assertEquals(1, harness.view.currentRunSummary().hits)
        assertTrue("The second bubble remains independently drawable",
            harness.view.isNoteSpriteVisible(1, harness.playback[0]))

        harness.playback[0] = SECOND_NOTE_TIME
        tapMiddleLane(harness.view, eventTime = 30L)

        var finalSummary: GameRunSummary? = null
        harness.view.setOnRunFinishedListener { finalSummary = it }
        harness.view.finishRun()

        assertFalse(harness.view.isNoteSpriteVisible(1, harness.playback[0]))
        assertEquals(2, finalSummary?.hits)
        assertEquals(0, finalSummary?.misses)
    }
}
