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
        private const val SAME_LANE_RETRIGGER_GUARD_SECONDS = 0.065
    }

    val judge = GameJudge(notes, difficulty)
    private val pointerLanes = mutableMapOf<Int, Int>()
    private val lastPointerDownAtByLane = DoubleArray(3) { Double.NEGATIVE_INFINITY }

    fun pointerDown(pointerId: Int, lane: Int, now: Double, isPlaying: Boolean): Boolean {
        if (lane !in 0..2 || pointerLanes.containsKey(pointerId)) return false

        // A lane represents one physical touch gesture at a time. In particular,
        // a second pointer ID must not turn a single held contact into another hit.
        if (pointerLanes.values.any { it == lane }) return false

        // Some touch controllers can briefly report a release/re-contact as a
        // fresh pointer. Ignore that bounce, but allow a distinct later tap.
        if (isPlaying &&
            now - lastPointerDownAtByLane[lane] < SAME_LANE_RETRIGGER_GUARD_SECONDS
        ) {
            return false
        }

        pointerLanes[pointerId] = lane
        if (isPlaying) {
            lastPointerDownAtByLane[lane] = now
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
            lastPointerDownAtByLane[lane] = Double.NEGATIVE_INFINITY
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
        visibleSeconds: Double,
        active: Set<Int> = judge.activeNoteIndices()
    ): Boolean {
        if (index !in notes.indices) return false
        if (judge.isJudged(index) && !active.contains(index)) return false
        val delta = notes[index].time - current
        return delta in -0.2..visibleSeconds
    }
}
