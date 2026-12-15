package com.ahmedx360.rhythmgame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LeaderboardRankingTest {
    private fun entry(
        song: String,
        player: String,
        score: Int,
        accuracy: Double = 98.0,
        combo: Int = 100,
        time: Long = score.toLong()
    ) = LeaderboardEntry(song, player, score, accuracy, combo, "A", time)

    @Test
    fun topTenIsRankedByScoreThenAccuracy() {
        val entries = listOf(
            entry("Song", "Low", 1000),
            entry("Song", "High", 2000),
            entry("Song", "Tie", 2000, accuracy = 99.0)
        )

        val top = LeaderboardRanking.top(entries, "Song")
        assertEquals(listOf("Tie", "High", "Low"), top.map { it.playerName })
    }

    @Test
    fun eachPlayerKeepsOnlyTheirBestRunForThatSong() {
        val first = entry("Song", "Player", 1000)
        val worse = entry("song", "player", 900, time = 10_000)
        val better = entry("SONG", "PLAYER", 1500, time = 20_000)

        val afterFirst = LeaderboardRanking.upsert(emptyList(), first)
        val afterWorse = LeaderboardRanking.upsert(afterFirst, worse)
        assertEquals(1, afterWorse.size)
        assertEquals(1000, afterWorse.single().score)

        val afterBetter = LeaderboardRanking.upsert(afterWorse, better)
        assertEquals(1, afterBetter.size)
        assertEquals(1500, afterBetter.single().score)
    }

    @Test
    fun leaderboardIsSeparatedBySongAndLimitedToTen() {
        val entries = (1..12).map { entry("Song A", "P$it", it * 100) } +
            listOf(entry("Song B", "Other", 50))

        val topA = LeaderboardRanking.top(entries, "Song A")
        assertEquals(10, topA.size)
        assertEquals(1200, topA.first().score)
        assertEquals(300, topA.last().score)
        assertEquals(13, LeaderboardRanking.top(entries).size)
    }

    @Test
    fun rankIsNullWhenAPlayersScoreFallsOutsideTopTen() {
        val entries = (1..10).map { entry("Song", "P$it", it * 100) }
        val updated = LeaderboardRanking.upsert(entries, entry("Song", "New", 1))
        assertNull(LeaderboardRanking.rank(updated, entry("Song", "New", 1)))
    }

    @Test
    fun entriesRoundTripThroughLocalJson() {
        val expected = listOf(
            entry("My Song", "Player One", 12345, 97.5, 88, 123456L)
        )
        assertEquals(expected, LeaderboardRanking.decode(LeaderboardRanking.encode(expected)))
    }

    @Test
    fun gradeUsesAccuracyThresholds() {
        assertEquals("S", GameRunSummary(1, 99.5, 1, 1, 0).grade)
        assertEquals("A", GameRunSummary(1, 95.0, 1, 1, 0).grade)
        assertEquals("B", GameRunSummary(1, 90.0, 1, 1, 0).grade)
        assertEquals("C", GameRunSummary(1, 80.0, 1, 1, 0).grade)
        assertEquals("D", GameRunSummary(1, 79.9, 1, 1, 0).grade)
    }
}
