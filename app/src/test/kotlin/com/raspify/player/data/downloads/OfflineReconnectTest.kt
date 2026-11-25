package com.raspify.player.data.downloads

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineReconnectTest {

    private fun edges(vararg values: Boolean): Int = runBlocking {
        flowOf(*values.toTypedArray()).backOnlineEdges().toList().size
    }

    @Test
    fun servingThenOnlineReloadsOnce() {
        assertEquals(1, edges(true, false))
    }

    @Test
    fun goingOfflineNeverReloads() {
        assertEquals(0, edges(false, true))
        assertEquals(0, edges(true))
        assertEquals(0, edges(false))
    }

    @Test
    fun everyReturnOnlineCountsOnce() {
        assertEquals(2, edges(false, true, false, false, true, false))
    }

    @Test
    fun eachCollectionTracksItsOwnPreviousValue() = runBlocking {
        val flow = flowOf(true, false).backOnlineEdges()
        assertEquals(1, flow.toList().size)
        assertEquals(1, flow.toList().size)
    }
}
