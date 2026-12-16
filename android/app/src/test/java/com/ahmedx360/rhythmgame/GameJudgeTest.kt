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

        assertEquals(1, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(2100, judge.score)
    }

    @Test
    fun multiplierStepsUpAtFifteenThirtyAndNinetyCombo() {
        val notes = (0 until 91).map { index ->
            ChartNote(time = index + 1.0, lane = 0, duration = 0.0)
        }
        val judge = GameJudge(notes)

        assertEquals(1, judge.multiplier)
        for (index in 0 until 15) {
            judge.press(lane = 0, source = 100 + index, now = index + 1.0)
            judge.release(source = 100 + index, now = index + 1.0)
        }
        assertEquals(2, judge.multiplier)
        val scoreAtFifteen = judge.score

        for (index in 15 until 30) {
            judge.press(lane = 0, source = 100 + index, now = index + 1.0)
            judge.release(source = 100 + index, now = index + 1.0)
        }
        assertEquals(4, judge.multiplier)
        val scoreAtThirty = judge.score

        for (index in 30 until 90) {
            judge.press(lane = 0, source = 100 + index, now = index + 1.0)
            judge.release(source = 100 + index, now = index + 1.0)
        }
        assertEquals(8, judge.multiplier)
        judge.press(lane = 0, source = 999, now = 91.0)

        assertEquals(15000, scoreAtFifteen)
        assertEquals(15000 + 15 * 2000, scoreAtThirty)
        assertEquals(15000 + 15 * 2000 + 60 * 4000 + 8000, judge.score)
    }

    @Test
    fun losingAnX8ComboImmediatelyReturnsToX1() {
        val judge = GameJudge(
            (0 until 90).map { index ->
                ChartNote(time = index + 1.0, lane = 0, duration = 0.0)
            } + ChartNote(time = 91.0, lane = 1, duration = 0.0)
        )
        repeat(90) { index ->
            judge.press(lane = 0, source = 300 + index, now = index + 1.0)
            judge.release(source = 300 + index, now = index + 1.0)
        }

        assertEquals(8, judge.multiplier)
        judge.update(91.25)
        assertEquals(0, judge.combo)
        assertEquals(1, judge.multiplier)
    }

    @Test
    fun aMissResetsMultiplier() {
        val judge = GameJudge(
            (0 until 15).map { index ->
                ChartNote(time = index + 1.0, lane = 0, duration = 0.0)
            } + ChartNote(time = 17.0, lane = 1, duration = 0.0)
        )
        repeat(15) { index ->
            judge.press(0, 200 + index, index + 1.0)
            judge.release(200 + index, index + 1.0)
        }
        assertEquals(2, judge.multiplier)
        judge.press(lane = 1, source = 999, now = 20.0)
        judge.update(20.0)
        assertEquals(1, judge.multiplier)
        assertEquals(0, judge.combo)
    } 
    @Test
    fun easyDifficultyAcceptsALaterHitThanHardDifficulty() {
        val note = listOf(ChartNote(time = 1.0, lane = 0, duration = 0.0))
        val easy = GameJudge(note, GameDifficulty.EASY)
        val hard = GameJudge(note, GameDifficulty.HARD)

        easy.press(lane = 0, source = 1, now = 1.22)
        hard.press(lane = 0, source = 2, now = 1.22)
        hard.update(1.22)

        assertEquals(1, easy.hits)
        assertEquals(0, easy.misses)
        assertEquals(0, hard.hits)
        // The late press counts as the expired note's miss immediately, and
        // the next update must not count that same note a second time.
        assertEquals(true, hard.isJudged(0))
        assertEquals(1, hard.misses)
    }

    @Test
    fun normalDifficultyRetainsDefaultHitWindow() {
        val note = listOf(ChartNote(time = 1.0, lane = 1, duration = 0.0))
        val defaultJudge = GameJudge(note)
        val normalJudge = GameJudge(note, GameDifficulty.NORMAL)

        defaultJudge.press(lane = 1, source = 10, now = 1.18)
        normalJudge.press(lane = 1, source = 11, now = 1.18)

        assertEquals(defaultJudge.hits, normalJudge.hits)
        assertEquals(defaultJudge.misses, normalJudge.misses)
    }

    @Test
    fun unmatchedTapCountsAsMissAndBreaksComboImmediately() {
        val judge = GameJudge(listOf(
            ChartNote(time = 1.0, lane = 0, duration = 0.0),
            ChartNote(time = 2.0, lane = 0, duration = 0.0)
        ))

        judge.press(lane = 0, source = 1, now = 1.0)
        judge.release(source = 1, now = 1.001)
        assertEquals(1, judge.combo)

        // Lane 1 has no note to hit at this time: this is an over-tap.
        judge.press(lane = 1, source = 2, now = 1.10)
        assertEquals(1, judge.hits)
        assertEquals(1, judge.misses)
        assertEquals(0, judge.combo)
        assertEquals(1, judge.multiplier)

        // The real next note remains available and can still be hit normally.
        judge.release(source = 2, now = 1.101)
        judge.press(lane = 0, source = 3, now = 2.0)
        assertEquals(2, judge.hits)
        assertEquals(1, judge.misses)
        assertEquals(1, judge.combo)
    }

    @Test
    fun earliestPendingNoteIsChosenWhenTwoSameLaneNotesShareTheHitWindow() {
        val judge = GameJudge(listOf(
            ChartNote(time = 1.0, lane = 0, duration = 0.0),
            ChartNote(time = 1.18, lane = 0, duration = 0.0)
        ))

        // At 1.16 the first note is 160 ms late and the second is only
        // 20 ms early. Both are eligible, but the tap must not skip the first.
        judge.press(lane = 0, source = 1, now = 1.16)

        assertEquals(1, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(true, judge.isJudged(0))
        assertEquals(false, judge.isJudged(1))
        assertEquals(400, judge.score)
    }

    @Test
    fun lateHoldPressDoesNotEarnPointsForTimeBeforeTheTouch() {
        val judge = GameJudge(listOf(ChartNote(time = 1.0, lane = 0, duration = 1.0)))
        judge.press(lane = 0, source = 21, now = 1.05)
        judge.release(source = 21, now = 1.55)

        // The finger was down for 0.5 of the 1.0-second hold: 150 duration
        // points and half of the 500-point completion bonus.
        assertEquals(1, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(1, judge.combo)
        assertEquals(1400, judge.score)
    }

    @Test
    fun earlyHoldPressStartsScoringAtTheScheduledHoldTime() {
        val judge = GameJudge(listOf(ChartNote(time = 1.0, lane = 0, duration = 2.0)))
        judge.press(lane = 0, source = 22, now = 0.95)
        judge.release(source = 22, now = 2.0)

        // The 100 ms pre-hit portion is not counted, but the finger is already
        // down when the sustain begins; one of its two seconds is held.
        assertEquals(1, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(1550, judge.score)
    }

    @Test
    fun successfulHoldCountsAsOneHitAndAwardsCompletionBonus() {
        val judge = GameJudge(listOf(ChartNote(time = 1.0, lane = 0, duration = 1.0)))
        judge.press(lane = 0, source = 1, now = 1.0)
        judge.release(source = 1, now = 2.0)
        assertEquals(1, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(1, judge.maxCombo)
        assertEquals(1800, judge.score)
    }

    @Test
    fun earlyHoldReleaseAwardsProportionalBonusWithoutMiss() {
        val judge = GameJudge(listOf(ChartNote(time = 1.0, lane = 0, duration = 2.0)))
        judge.press(lane = 0, source = 7, now = 1.0)
        judge.release(source = 7, now = 2.0)

        // 50% hold: 300 duration points + 250 of the 500-point bonus.
        assertEquals(1, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(1, judge.combo)
        assertEquals(1550, judge.score)
    }

    @Test
    fun quarterHoldReleaseAwardsQuarterBonusWithoutMiss() {
        val judge = GameJudge(listOf(ChartNote(time = 1.0, lane = 1, duration = 4.0)))
        judge.press(lane = 1, source = 8, now = 1.0)
        judge.release(source = 8, now = 2.0)

        // 25% hold: 300 duration points + 125 of the 500-point bonus.
        assertEquals(1, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(1425, judge.score)
    }

    @Test
    fun oneTapJudgesOnlyOneOfTwoCloseNotesInSameLane() {
        val judge = GameJudge(listOf(
            ChartNote(time = 1.00, lane = 1, duration = 0.0),
            ChartNote(time = 1.16, lane = 1, duration = 0.0)
        ))

        judge.press(lane = 1, source = 41, now = 1.02)

        assertEquals(1, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(true, judge.isJudged(0))
        assertEquals(false, judge.isJudged(1))

        // A second physical tap is required for the second bubble.
        judge.release(source = 41, now = 1.03)
        judge.press(lane = 1, source = 42, now = 1.16)
        assertEquals(2, judge.hits)
        assertEquals(0, judge.misses)
        assertEquals(true, judge.isJudged(1))
    }

    @Test
    fun unsortedChartNotesAreIndividuallyCheckedForMisses() {
        val judge = GameJudge(listOf(
            ChartNote(time = 2.0, lane = 0, duration = 0.0),
            ChartNote(time = 1.0, lane = 2, duration = 0.0)
        ))

        judge.update(1.5)
        assertEquals(true, judge.isJudged(1))
        assertEquals(false, judge.isJudged(0))
        assertEquals(1, judge.misses)
    }

    @Test
    fun missCursorProcessesDeadlineOrderOnceAndResetsWithTheRun() {
        val judge = GameJudge(listOf(
            ChartNote(time = 3.0, lane = 0, duration = 0.0),
            ChartNote(time = 1.0, lane = 1, duration = 0.0),
            ChartNote(time = 2.0, lane = 2, duration = 0.0)
        ))

        judge.update(1.21)
        assertEquals(true, judge.isJudged(1))
        assertEquals(false, judge.isJudged(2))
        assertEquals(1, judge.misses)

        judge.update(2.21)
        assertEquals(true, judge.isJudged(2))
        assertEquals(false, judge.isJudged(0))
        assertEquals(2, judge.misses)

        judge.update(2.50)
        assertEquals(2, judge.misses)

        judge.reset()
        judge.update(1.21)
        assertEquals(true, judge.isJudged(1))
        assertEquals(1, judge.misses)
    }

}
