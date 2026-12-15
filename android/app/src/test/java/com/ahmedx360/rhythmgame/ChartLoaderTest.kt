package com.ahmedx360.rhythmgame

import org.junit.Assert.assertEquals
import org.junit.Test

class ChartLoaderTest {
    @Test
    fun readsTheExistingDesktopChartFormat() {
        val json = """
            {
              "format": "rhythmgame-chart",
              "version": 3,
              "metadata": {"duration": 9.0, "bpm": 120.0, "difficulty": "Normal"},
              "notes": [
                {"time": 1.0, "lane": "left", "lane_index": 0, "duration": 0.0},
                {"time": 2.0, "lane": "right", "lane_index": 2, "duration": 1.25},
                {"time": 2.0, "lane": "middle", "lane_index": 1, "duration": 0.0}
              ]
            }
        """.trimIndent()

        val chart = ChartLoader.parse(json)

        assertEquals(3, chart.notes.size)
        assertEquals(1.0, chart.notes.first().time, 0.0)
        assertEquals(0, chart.notes.first().lane)
        assertEquals(2.0, chart.notes[1].time, 0.0)
        assertEquals(2, chart.notes[1].lane)
        assertEquals(1.25, chart.notes[1].duration, 0.0)
        assertEquals(1, chart.notes[2].lane)
        assertEquals(9.0, chart.duration, 0.0)
        assertEquals(120.0, chart.bpm!!, 0.0)
        assertEquals("Normal", chart.difficulty)
    }

    @Test
    fun computesSafeDurationWhenMetadataIsMissing() {
        val chart = ChartLoader.parse(
            """{"notes":[{"time":5.0,"lane_index":1,"duration":2.0}]}"""
        )
        assertEquals(8.0, chart.duration, 0.0)
        assertEquals(1, chart.notes.single().lane)
    }

    @Test(expected = ChartFormatException::class)
    fun rejectsUnknownChartFormats() {
        ChartLoader.parse("""{"format":"other","notes":[{"time":1,"lane":"left"}]}""")
    }
}
