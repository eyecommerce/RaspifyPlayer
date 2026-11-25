package com.raspify.player.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackOfflineSkipTest {

    private fun listOrder(size: Int): (Int) -> Int = { i -> if (i + 1 < size) i + 1 else -1 }

    private fun repeatAll(size: Int): (Int) -> Int = { i -> (i + 1) % size }

    /** A play order given as list indices, e.g. shuffle on. */
    private fun orderOf(vararg play: Int): (Int) -> Int = { i ->
        val position = play.indexOf(i)
        if (position in 0 until play.lastIndex) play[position + 1] else -1
    }

    @Test
    fun findsTheNextDownloadedSongInListOrder() {
        val downloaded = setOf(4, 7)
        assertEquals(4, PlaybackOfflineSkip.nextPlayableIndex(1, 10, listOrder(10)) { it in downloaded })
    }

    @Test
    fun followsTheShuffleOrderNotTheList() {
        // Playing 2; play order 2 -> 5 -> 0 -> 3: list index 3 comes before 4 in the list, but 0 plays first.
        val next = orderOf(1, 2, 5, 0, 3, 4)
        assertEquals(0, PlaybackOfflineSkip.nextPlayableIndex(2, 6, next) { it == 0 || it == 3 })
        // A downloaded song that already played (1) is not chosen.
        assertEquals(PlaybackOfflineSkip.NONE, PlaybackOfflineSkip.nextPlayableIndex(2, 6, next) { it == 1 })
    }

    @Test
    fun repeatAllWrapsAround() {
        assertEquals(1, PlaybackOfflineSkip.nextPlayableIndex(8, 10, repeatAll(10)) { it == 1 })
    }

    @Test
    fun repeatAllNeverReturnsTheCurrentSongNorLoops() {
        var calls = 0
        val result = PlaybackOfflineSkip.nextPlayableIndex(3, 5, { i -> calls++; (i + 1) % 5 }) { it == 3 }
        assertEquals(PlaybackOfflineSkip.NONE, result)
        assertEquals(5, calls)
    }

    @Test
    fun noneWhenNothingDownloadedFollows() {
        assertEquals(PlaybackOfflineSkip.NONE, PlaybackOfflineSkip.nextPlayableIndex(5, 10, listOrder(10)) { it < 5 })
    }

    @Test
    fun aBrokenCyclicOrderIsCutByTheCount() {
        var calls = 0
        val cycle: (Int) -> Int = { i -> calls++; if (i == 1) 2 else 1 }
        assertEquals(PlaybackOfflineSkip.NONE, PlaybackOfflineSkip.nextPlayableIndex(0, 4, cycle) { false })
        assertEquals(4, calls)
    }

    @Test
    fun badInputs() {
        assertEquals(PlaybackOfflineSkip.NONE, PlaybackOfflineSkip.nextPlayableIndex(-1, 10, listOrder(10)) { true })
        assertEquals(PlaybackOfflineSkip.NONE, PlaybackOfflineSkip.nextPlayableIndex(0, 1, listOrder(1)) { true })
        assertEquals(PlaybackOfflineSkip.NONE, PlaybackOfflineSkip.nextPlayableIndex(0, 3, { 7 }) { true })
    }
}
