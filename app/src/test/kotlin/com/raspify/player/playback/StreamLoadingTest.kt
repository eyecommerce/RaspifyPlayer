package com.raspify.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamLoadingTest {

    private fun durationHeader(name: String, vararg values: String) = mapOf(name to values.toList())

    @Test
    fun `the announced duration is read in microseconds`() {
        // OkHttp hands the headers over with lowercase names.
        assertEquals(288_030_000L, contentDurationUs(durationHeader("x-content-duration", "288.03")))
        assertEquals(5_000_000L, contentDurationUs(durationHeader("X-Content-Duration", " 5 ")))
    }

    @Test
    fun `a missing or unusable duration is ignored`() {
        assertNull(contentDurationUs(emptyMap()))
        assertNull(contentDurationUs(durationHeader("content-length", "4608649")))
        assertNull(contentDurationUs(durationHeader("x-content-duration")))
        listOf("", "abc", "0", "-3", "NaN", "Infinity").forEach { value ->
            assertNull(value, contentDurationUs(durationHeader("x-content-duration", value)))
        }
    }
}
