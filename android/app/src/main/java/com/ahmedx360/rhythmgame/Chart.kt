package com.ahmedx360.rhythmgame

import org.json.JSONException
import org.json.JSONObject
import kotlin.math.max

data class ChartNote(
    val time: Double,
    val lane: Int,
    val duration: Double
)

data class RhythmChart(
    val notes: List<ChartNote>,
    val duration: Double,
    val bpm: Double?,
    val difficulty: String
)

class ChartFormatException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

object ChartLoader {
    fun parse(json: String): RhythmChart {
        val root = try {
            JSONObject(json)
        } catch (error: JSONException) {
            throw ChartFormatException("The chart JSON is invalid: ${error.message}", error)
        }

        val format = root.optString("format", "")
        if (format.isNotEmpty() && format != "rhythmgame-chart") {
            throw ChartFormatException("Unsupported chart format: $format")
        }

        val rawNotes = root.optJSONArray("notes")
            ?: throw ChartFormatException("The chart must contain a notes array.")
        if (rawNotes.length() == 0) {
            throw ChartFormatException("The chart contains no notes.")
        }

        val parsed = ArrayList<ChartNote>(rawNotes.length())
        for (index in 0 until rawNotes.length()) {
            val raw = rawNotes.optJSONObject(index)
                ?: throw ChartFormatException("Note ${index + 1} is not an object.")

            val time = raw.optDouble("time", Double.NaN)
            if (!time.isFinite() || time < 0.0) {
                throw ChartFormatException("Note ${index + 1} has an invalid time.")
            }

            val laneName = raw.optString("lane", "")
            val laneIndex = when (laneName) {
                "left" -> 0
                "middle" -> 1
                "right" -> 2
                else -> raw.optInt("lane_index", -1)
            }
            if (laneIndex !in 0..2) {
                throw ChartFormatException(
                    "Note ${index + 1} must use left, middle, or right lane."
                )
            }

            val hold = raw.optDouble("duration", 0.0)
            if (!hold.isFinite() || hold < 0.0) {
                throw ChartFormatException("Note ${index + 1} has an invalid duration.")
            }
            parsed += ChartNote(time, laneIndex, hold)
        }

        parsed.sortBy { it.time }
        val metadata = root.optJSONObject("metadata") ?: JSONObject()
        val last = parsed.last()
        val lastEnd = parsed.maxOf { it.time + it.duration }
        val declaredDuration = metadata.optDouble("duration", Double.NaN)
        val safeDuration = if (declaredDuration.isFinite() && declaredDuration > 0.0) {
            declaredDuration
        } else {
            last.time + 3.0
        }
        val duration = max(max(safeDuration, last.time + 0.25), lastEnd)
        val rawBpm = metadata.optDouble("bpm", Double.NaN)
        val bpm = rawBpm.takeIf { it.isFinite() && it > 0.0 }

        return RhythmChart(
            notes = parsed,
            duration = duration,
            bpm = bpm,
            difficulty = metadata.optString("difficulty", "Unknown")
        )
    }
}
