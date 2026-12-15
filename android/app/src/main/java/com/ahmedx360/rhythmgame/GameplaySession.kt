package com.ahmedx360.rhythmgame

/**
 * Platform-independent gameplay session used by RhythmGameView.
 *
 * MotionEvent pointer IDs and lane positions are translated here so tests
 * can exercise the exact production input -> judge -> render-eligibility
 * flow without requiring an Android emulator.
 */
class GameplaySession(
    private val notes: List<ChartNote>,
    difficulty: GameDifficulty = GameDifficulty.NORMAL
) {
    companion object {
        // Filters brief capacitive-contact bounce without limiting normal taps.
        private const val SAME_LANE_RETRIGGER_GUARD_MILLIS = 65L
    }

    val judge = GameJudge(notes, difficulty)
    private val pointerLanes = mutableMapOf<Int, Int>()

    var lastPointerDownDecision: String = "not_called"
        private set
    private val lastPointerDownEventTimeByLane = LongArray(3) { Long.MIN_VALUE }

    fun pointerDown(
        pointerId: Int,
        lane: Int,
        now: Double,
        isPlaying: Boolean,
        eventTimeMillis: Long = (now * 1000.0).toLong()
    ): Boolean {
        if (lane !in 0..2) {
            lastPointerDownDecision = "rejected_invalid_lane"
            return false
        }
        if (pointerLanes.containsKey(pointerId)) {
            lastPointerDownDecision = "rejected_duplicate_pointer"
            return false
        }

        // A lane represents one physical touch gesture at a time. In particular,
        // a second pointer ID must not turn a single held contact into another hit.
        if (pointerLanes.values.any { it == lane }) {
            lastPointerDownDecision = "rejected_lane_already_down"
            return false
        }

        // Use MotionEvent's monotonic timestamp, not song position: playback
        // speed, buffering, or a timing offset must not affect touch debouncing.
        val previousDown = lastPointerDownEventTimeByLane[lane]
        if (isPlaying && previousDown != Long.MIN_VALUE &&
            eventTimeMillis - previousDown < SAME_LANE_RETRIGGER_GUARD_MILLIS
        ) {
            lastPointerDownDecision = "rejected_65ms_bounce_guard"
            return false
        }

        lastPointerDownDecision = if (isPlaying) "accepted_playing" else "accepted_paused"
        pointerLanes[pointerId] = lane
        if (isPlaying) {
            lastPointerDownEventTimeByLane[lane] = eventTimeMillis
            judge.press(lane, pointerId, now)
        } else {
            judge.keepDown(lane, pointerId)
        }
        return true
    }

    fun pointerUp(pointerId: Int, now: Double): Boolean {
        if (pointerLanes.remove(pointerId) == null) return false
        judge.release(pointerId, now)
        return true
    }

    fun cancel(now: Double) {
        pointerLanes.keys.toList().forEach { judge.release(it, now) }
        pointerLanes.clear()
    }

    fun pause(now: Double) {
        judge.pause(now)
        pointerLanes.clear()
    }

    fun resume() {
        judge.resume()
    }

    fun reset() {
        judge.reset()
        pointerLanes.clear()
        for (lane in 0..2) {
            lastPointerDownEventTimeByLane[lane] = Long.MIN_VALUE
        }
    }

    fun update(now: Double) {
        judge.update(now)
    }

    fun finish() {
        judge.finish()
    }

    fun activeNoteIndices(): Set<Int> = judge.activeNoteIndices()

    fun isLanePressed(lane: Int): Boolean = pointerLanes.values.contains(lane)

    /**
     * This is the exact visibility predicate used by drawNotes before it
     * creates a sprite for a note head.
     */
    fun isNoteSpriteVisible(
        index: Int,
        current: Double,
        visibleSeconds: Double
    ): Boolean {
        if (index !in notes.indices) return false
        // Once a hold is accepted its head disappears immediately. The active
        // sustain trail is rendered separately from activeNoteIndices().
        if (judge.isJudged(index)) return false
        val delta = notes[index].time - current
        return delta in -0.2..visibleSeconds
    }
}
