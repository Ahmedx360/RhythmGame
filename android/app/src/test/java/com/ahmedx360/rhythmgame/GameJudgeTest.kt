package com.ahmedx360.rhythmgame

import org.junit.Assert.assertEquals
import org.junit.Test

class GameJudgeTest {
    @Test
    fun simultaneousTouchSourcesCanHitAChord() {
        val judge = GameJudge(
            listOf(
                ChartNote(time = 1.0, lane = 0, duration = 0.0),
                ChartNote(time = 1.0, lane = 1, duration = 0.0)
            )
        )

        // Each Android pointer has its own source ID.
        judge.press(lane = 0, source = 101, now = 1.0)
        judge.press(lane = 1, source = 202, now = 1.0)

        assertEquals(2, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(2000, judge.score)
    }

    @Test
    fun holdContinuesWhenFingerIsPutBackDownBeforeResume() {
        val judge = GameJudge(
            listOf(ChartNote(time = 1.0, lane = 2, duration = 2.0))
        )

        judge.press(lane = 2, source = 303, now = 1.0)
        judge.pause(now = 1.5)
        judge.keepDown(lane = 2, source = 404)
        judge.resume()
        judge.release(source = 404, now = 3.0)

        assertEquals(2, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(2100, judge.score)
    }
}
