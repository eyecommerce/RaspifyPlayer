package com.raspify.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueProgressTest {

    @Test
    fun `a progress record round-trips`() {
        val progress = SavedProgress("song/srv-1234/abc%2Fdef", 2_712_345L)
        assertEquals(progress, QueueStore.decodeProgress(QueueStore.encodeProgress(progress)))
    }

    @Test
    fun `records of another version or without a song are ignored`() {
        assertNull(QueueStore.decodeProgress("""{"v":2,"id":"song/local/1","position":1000}"""))
        assertNull(QueueStore.decodeProgress("""{"v":1,"position":1000}"""))
        assertNull(QueueStore.decodeProgress("""{"v":1,"id":"song/local/1","position":-5}"""))
        assertNull(QueueStore.decodeProgress("""{"v":1,"id":"song/local/1"}"""))
    }
}
