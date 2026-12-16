package com.ahmedx360.rhythmgame

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Timing and scoring ported from judge.py/game_core.py.
 * Input sources are pointer IDs, allowing two-finger chords and lane holds.
 */
class GameJudge(
    private val notes: List<ChartNote>,
    private val difficulty: GameDifficulty = GameDifficulty.NORMAL
) {
    companion object {
        private const val RESUME_GRACE = 0.7
        private const val HOLD_BONUS = 500
        private const val HOLD_POINTS_PER_SECOND = 300.0
    }

    private val hitWindow = difficulty.hitWindow
    private val missWindow = difficulty.missWindow
    private val perfectWindow = difficulty.perfectWindow
    private val greatWindow = difficulty.greatWindow
    private val releaseWindow = difficulty.releaseWindow
    private val judged = BooleanArray(notes.size)
    private val missOrder = notes.indices.sortedBy { notes[it].time }.toIntArray()
    private var nextMissPosition = 0
    private val held = Array(3) { mutableSetOf<Int>() }
    private val activeHolds = mutableMapOf<Int, Int>()
    // Chart-time position where the player actually began sustaining each hold.
    private val holdStartedAtByLane = mutableMapOf<Int, Double>()
    private val graceUntil = mutableMapOf<Int, Double>()

    var score: Int = 0
        private set
    var combo: Int = 0
        private set
    var maxCombo: Int = 0
        private set
    var hits: Int = 0
        private set
    var misses: Int = 0
        private set
    var perfect: Int = 0
        private set
    var good: Int = 0
        private set
    var message: String = ""
        private set

    // Last-operation diagnostics are consumed by RhythmGameView's trace.
    var lastPressedNoteIndex: Int? = null
        private set
    var lastMissedNoteIndices: List<Int> = emptyList()
        private set

    fun noteAt(index: Int): ChartNote? = notes.getOrNull(index)

    /** Multiplier rises with sustained combos and drops back to x1 on a miss. */
    val multiplier: Int
        get() = when {
            combo >= 90 -> 8
            combo >= 30 -> 4
            combo >= 15 -> 2
            else -> 1
        }

    val accuracy: Double
        get() = 100.0 * hits / max(1, hits + misses)

    fun isJudged(index: Int): Boolean = judged[index]

    fun activeNoteIndices(): Set<Int> = activeHolds.values.toSet()

    fun reset() {
        judged.fill(false)
        nextMissPosition = 0
        held.forEach { it.clear() }
        activeHolds.clear()
        holdStartedAtByLane.clear()
        graceUntil.clear()
        score = 0
        combo = 0
        maxCombo = 0
        hits = 0
        misses = 0
        perfect = 0
        good = 0
        message = ""
        lastPressedNoteIndex = null
        lastMissedNoteIndices = emptyList()
    }

    private fun success(points: Int, label: String) {
        val appliedMultiplier = multiplier
        hits++
        combo++
        maxCombo = max(maxCombo, combo)
        score += points * appliedMultiplier
        message = label
    }

    private fun fail(label: String = "MISS") {
        misses++
        combo = 0
        message = label
    }

    fun keepDown(lane: Int, source: Int) {
        if (lane in 0..2) held[lane].add(source)
    }

    fun press(lane: Int, source: Int, now: Double) {
        lastPressedNoteIndex = null
        if (lane !in 0..2) return
        held[lane].add(source)
        if (activeHolds.containsKey(lane)) {
            graceUntil.remove(lane)
            return
        }

        // Always judge the oldest still-pending eligible note in this lane.
        // If we choose the closest note instead, a late tap on note A can hit
        // nearby future note B; A then expires as a MISS, making one tap appear
        // to remove both bubbles.
        val index = notes.indices
            .asSequence()
            .filter { candidate ->
                val note = notes[candidate]
                !judged[candidate] && note.lane == lane &&
                    abs(note.time - now) <= hitWindow
            }
            .minByOrNull { notes[it].time } ?: -1
        if (index < 0) {
            // If the player taps after a note in this lane has already passed
            // its miss deadline, consume that note here. The late tap is the
            // miss for that note; leaving it pending would count it twice when
            // update() next processes the deadline.
            val expiredIndex = notes.indices
                .asSequence()
                .filter { candidate ->
                    val note = notes[candidate]
                    !judged[candidate] && note.lane == lane &&
                        now > note.time + missWindow
                }
                .minByOrNull { notes[it].time }
            if (expiredIndex != null) {
                judged[expiredIndex] = true
            }

            // Otherwise this was an unmatched extra tap, so penalize it now.
            fail()
            return
        }

        lastPressedNoteIndex = index
        judged[index] = true
        val error = abs(notes[index].time - now)
        val label: String
        val points: Int
        when {
            error <= perfectWindow -> {
                label = "PERFECT"
                points = 1000
                perfect++
            }
            error <= greatWindow -> {
                label = "GREAT"
                points = 700
                good++
            }
            else -> {
                label = "GOOD"
                points = 400
                good++
            }
        }
        success(points, label)
        if (notes[index].duration > 0.0) {
            activeHolds[lane] = index
            // A pre-hit tap may already be held when the sustain begins, but a
            // late tap must not earn points for time before the finger touched.
            holdStartedAtByLane[lane] = max(now, notes[index].time)
        }
    }

    fun release(source: Int, now: Double) {
        for (lane in 0..2) {
            if (!held[lane].remove(source)) continue
            if (held[lane].isEmpty() && activeHolds.containsKey(lane) &&
                !graceUntil.containsKey(lane)
            ) {
                endHold(lane, now)
            }
        }
    }

    fun pause(now: Double) {
        for (lane in 0..2) {
            held[lane].clear()
            if (activeHolds.containsKey(lane)) {
                graceUntil[lane] = now + RESUME_GRACE
            }
        }
    }

    fun resume() {
        // Fingers pressed while paused are remembered with keepDown().
        // Treat those lanes as still held so a resumed hold does not expire
        // just because playback was paused.
        for (lane in activeHolds.keys) {
            if (held[lane].isNotEmpty()) {
                graceUntil.remove(lane)
            }
        }
    }

    private fun endHold(lane: Int, now: Double) {
        val index = activeHolds.remove(lane) ?: return
        graceUntil.remove(lane)
        val note = notes[index]
        val end = note.time + note.duration
        val actualStart = max(note.time, holdStartedAtByLane.remove(lane) ?: note.time)
        val kept = max(0.0, min(now, end) - actualStart)
        score += (kept * HOLD_POINTS_PER_SECOND * multiplier).toInt()
        // The 500-point hold bonus is earned proportionally to the fraction
        // of the hold that was maintained. Early release never creates a miss.
        val heldFraction = if (note.duration > 0.0) {
            (kept / note.duration).coerceIn(0.0, 1.0)
        } else {
            1.0
        }
        val earnedBonus = (HOLD_BONUS * heldFraction).toInt()
        score += earnedBonus * multiplier
        message = if (heldFraction >= 0.999) "HOLD!" else "HOLD ${(heldFraction * 100).toInt()}%"
    }

    fun update(now: Double) {
        val missedNow = mutableListOf<Int>()
        for ((lane, index) in activeHolds.toMap()) {
            val note = notes[index]
            if (now >= note.time + note.duration) {
                endHold(lane, note.time + note.duration)
            } else {
                val deadline = graceUntil[lane]
                if (deadline != null && now > deadline) endHold(lane, now)
            }
        }

        // Miss deadlines are ordered by note time. Advance only across the
        // overdue prefix, so each note is visited at most once per run rather
        // than scanning the complete chart on every rendered frame.
        while (nextMissPosition < missOrder.size) {
            val index = missOrder[nextMissPosition]
            if (now <= notes[index].time + missWindow) break

            nextMissPosition++
            if (!judged[index]) {
                judged[index] = true
                missedNow += index
                fail()
            }
        }
        lastMissedNoteIndices = missedNow
    }

    fun finish() {
        for (lane in activeHolds.keys.toList()) {
            val index = activeHolds[lane] ?: continue
            val note = notes[index]
            endHold(lane, if (held[lane].isNotEmpty()) note.time + note.duration else 0.0)
        }
        for (index in judged.indices) {
            if (!judged[index]) {
                judged[index] = true
                fail()
            }
        }
    }
}