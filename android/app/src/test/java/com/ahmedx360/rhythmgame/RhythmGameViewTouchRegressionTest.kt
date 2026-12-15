package com.ahmedx360.rhythmgame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the production GameplaySession path used by
 * RhythmGameView.onTouchEvent: pointer ID + lane -> GameJudge -> sprite visibility.
 */
class GameplaySessionTouchRegressionTest {
    companion object {
        private const val FIRST_NOTE_TIME = 1.00
        private const val SECOND_NOTE_TIME = 1.16
        private const val VISIBLE_SECONDS = 2.45 / 2.0
    }

    private fun createSession(): GameplaySession = GameplaySession(
        notes = listOf(
            ChartNote(time = FIRST_NOTE_TIME, lane = 1, duration = 0.0),
            ChartNote(time = SECOND_NOTE_TIME, lane = 1, duration = 0.0)
        ),
        difficulty = GameDifficulty.EASY
    )

    private fun tap(session: GameplaySession, pointerId: Int, now: Double) {
        assertTrue(session.pointerDown(pointerId, lane = 1, now = now, isPlaying = true))
        assertTrue(session.pointerUp(pointerId, now + 0.001))
    }

    @Test
    fun oneTapLeavesSecondBubbleVisibleUntilItsOwnMissDeadline() {
        val session = createSession()

        assertTrue(session.isNoteSpriteVisible(0, 1.02, VISIBLE_SECONDS))
        assertTrue(session.isNoteSpriteVisible(1, 1.02, VISIBLE_SECONDS))

        tap(session, pointerId = 41, now = 1.02)

        assertEquals(1, session.judge.hits)
        assertEquals(0, session.judge.misses)
        assertFalse(
            "The first note was hit and must stop rendering",
            session.isNoteSpriteVisible(0, 1.02, VISIBLE_SECONDS)
        )
        assertTrue(
            "A single tap must leave the second same-lane note visible",
            session.isNoteSpriteVisible(1, 1.02, VISIBLE_SECONDS)
        )

        // EASY miss window is 270 ms: second note deadline is 1.43 s.
        session.update(1.35)
        assertEquals(0, session.judge.misses)
        assertTrue(session.isNoteSpriteVisible(1, 1.35, VISIBLE_SECONDS))

        // At 1.44 s only the second note's own deadline has elapsed.
        session.update(1.44)
        assertEquals(1, session.judge.hits)
        assertEquals(1, session.judge.misses)
        assertFalse(session.isNoteSpriteVisible(1, 1.44, VISIBLE_SECONDS))
    }

    @Test
    fun tapCloserToNextBubbleStillJudgesOldestPendingNoteFirst() {
        val session = createSession()

        // At 1.11 s the first note is 110 ms late while the second is only
        // 50 ms early. Both are inside EASY's hit window. Nearest-note
        // selection incorrectly hits the second and leaves the first to miss.
        tap(session, pointerId = 48, now = 1.11)

        assertEquals("The first pending note must be judged first", 0, session.judge.lastPressedNoteIndex)
        assertEquals(1, session.judge.hits)
        assertEquals(0, session.judge.misses)
        assertFalse(session.isNoteSpriteVisible(0, 1.11, VISIBLE_SECONDS))
        assertTrue(
            "The next bubble must remain until its own separate tap",
            session.isNoteSpriteVisible(1, 1.11, VISIBLE_SECONDS)
        )

        // Its original deadline has passed, but the already-hit first note
        // must not be converted into a miss.
        session.update(1.28)
        assertEquals(0, session.judge.misses)

        // 70 ms after the first tap clears the 65 ms contact-bounce guard.
        tap(session, pointerId = 49, now = 1.18)
        session.finish()

        assertEquals(2, session.judge.hits)
        assertEquals(0, session.judge.misses)
        assertEquals(2, session.judge.maxCombo)
    }

    @Test
    fun twoSeparatePointerTapsHitBothCloseSameLaneNotes() {
        val session = createSession()

        tap(session, pointerId = 51, now = 1.02)
        assertEquals(1, session.judge.hits)
        assertTrue(session.isNoteSpriteVisible(1, 1.02, VISIBLE_SECONDS))

        tap(session, pointerId = 52, now = SECOND_NOTE_TIME)
        session.finish()

        assertEquals(2, session.judge.hits)
        assertEquals(0, session.judge.misses)
        assertEquals(2, session.judge.maxCombo)
        assertFalse(session.isNoteSpriteVisible(1, SECOND_NOTE_TIME, VISIBLE_SECONDS))
    }

    @Test
    fun secondPointerOnSameLaneIsIgnoredUntilFirstTouchIsReleased() {
        val session = createSession()

        assertTrue(session.pointerDown(61, lane = 1, now = 1.02, isPlaying = true))
        assertFalse(
            "A second pointer must not hit the next note while the first finger is still down",
            session.pointerDown(62, lane = 1, now = SECOND_NOTE_TIME, isPlaying = true)
        )
        assertEquals(1, session.judge.hits)
        assertTrue(session.isNoteSpriteVisible(1, SECOND_NOTE_TIME, VISIBLE_SECONDS))

        assertTrue(session.pointerUp(61, now = 1.17))
        assertTrue(session.pointerDown(63, lane = 1, now = 1.18, isPlaying = true))
        assertEquals(2, session.judge.hits)
        assertTrue(session.pointerUp(63, now = 1.181))
    }

    @Test
    fun briefSameLaneReleaseAndRecontactIsDebouncedButLaterTapWorks() {
        val session = createSession()

        tap(session, pointerId = 71, now = 1.02)
        assertFalse(
            "A brief contact bounce must not consume the next same-lane note",
            session.pointerDown(72, lane = 1, now = 1.06, isPlaying = true)
        )
        assertEquals(1, session.judge.hits)
        assertEquals(0, session.judge.misses)
        assertTrue(session.isNoteSpriteVisible(1, 1.06, VISIBLE_SECONDS))

        assertTrue(session.pointerDown(73, lane = 1, now = SECOND_NOTE_TIME, isPlaying = true))
        assertEquals(2, session.judge.hits)
        assertTrue(session.pointerUp(73, now = SECOND_NOTE_TIME + 0.001))
    }

    @Test
    fun acceptedHoldHidesHeadImmediatelyWhileSustainRemainsActive() {
        val session = GameplaySession(
            notes = listOf(ChartNote(time = 1.0, lane = 1, duration = 2.0)),
            difficulty = GameDifficulty.EASY
        )

        assertTrue(session.isNoteSpriteVisible(0, 1.0, VISIBLE_SECONDS))
        assertTrue(session.pointerDown(81, lane = 1, now = 1.0, isPlaying = true))

        assertEquals(1, session.judge.hits)
        assertTrue("The hold must remain active after its head is hit", session.activeNoteIndices().contains(0))
        assertFalse(
            "The hold bubble must disappear immediately after a successful press",
            session.isNoteSpriteVisible(0, 1.0, VISIBLE_SECONDS)
        )

        session.update(1.5)
        assertTrue("The sustain remains active while the finger is held", session.activeNoteIndices().contains(0))
        assertFalse(session.isNoteSpriteVisible(0, 1.5, VISIBLE_SECONDS))

        assertTrue(session.pointerUp(81, now = 1.5))
        assertTrue("Early release ends the active trail", session.activeNoteIndices().isEmpty())
        assertFalse(session.isNoteSpriteVisible(0, 1.5, VISIBLE_SECONDS))
        assertEquals(0, session.judge.misses)
    }

    @Test
    fun overtapOnAnEmptyLaneCountsAsMissAndBreaksCombo() {
        val session = createSession()

        tap(session, pointerId = 91, now = 1.02)
        assertEquals(1, session.judge.combo)

        // There are no notes in lane 0: the separate touch must count as a miss.
        assertTrue(session.pointerDown(92, lane = 0, now = 1.10, isPlaying = true))
        assertEquals(1, session.judge.hits)
        assertEquals(1, session.judge.misses)
        assertEquals(0, session.judge.combo)
        assertEquals(1, session.judge.multiplier)
        assertTrue(session.pointerUp(92, now = 1.101))

        // A correctly timed note can still be hit afterward.
        tap(session, pointerId = 93, now = SECOND_NOTE_TIME)
        assertEquals(2, session.judge.hits)
        assertEquals(1, session.judge.misses)
        assertEquals(1, session.judge.combo)
    }

    @Test
    fun duplicatePointerDownCannotRegisterAnotherTapUntilPointerIsReleased() {
        val session = createSession()

        assertTrue(session.pointerDown(77, lane = 1, now = 1.02, isPlaying = true))
        assertFalse(session.pointerDown(77, lane = 1, now = SECOND_NOTE_TIME, isPlaying = true))
        assertEquals(1, session.judge.hits)
        assertEquals(0, session.judge.misses)

        assertTrue(session.pointerUp(77, now = 1.03))
        assertTrue(session.pointerDown(77, lane = 1, now = SECOND_NOTE_TIME, isPlaying = true))
        assertEquals(2, session.judge.hits)
    }
}
