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
    val judge = GameJudge(notes, difficulty)
    private val pointerLanes = mutableMapOf<Int, Int>()

    fun pointerDown(pointerId: Int, lane: Int, now: Double, isPlaying: Boolean): Boolean {
        if (lane !in 0..2 || pointerLanes.containsKey(pointerId)) return false

        pointerLanes[pointerId] = lane
        if (isPlaying) {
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
