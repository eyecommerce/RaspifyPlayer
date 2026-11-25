package com.raspify.player.core

import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaIdsTest {

    @Test
    fun `radio ids round-trip, also with reserved characters`() {
        listOf(
            "srv-1234" to "42",
            CUSTOM_RADIO_SOURCE_ID to "radio-1a2b3c4d",
            "srv/with/slashes" to "id with spaces & ü",
        ).forEach { (sourceId, stationId) ->
            val id = MediaIds.radio(sourceId, stationId)
            assertEquals(MediaRef.RadioRef(sourceId, stationId), MediaIds.parse(id))
        }
    }

    @Test
    fun `malformed radio ids are rejected`() {
        assertNull(MediaIds.parse("radio"))
        assertNull(MediaIds.parse("radio/srv-1"))
        assertNull(MediaIds.parse("radio/srv-1/42/extra"))
        assertNull(MediaIds.parse("radio//42"))
        assertNull(MediaIds.parse("radio/srv-1/"))
    }

    @Test
    fun `provider node namespaces parse as plain nodes`() {
        val downloads = MediaIds.node(MediaIds.Nodes.DOWNLOADS, "srv-1")
        val radio = MediaIds.node(MediaIds.Nodes.RADIO, CUSTOM_RADIO_SOURCE_ID)
        assertEquals(MediaRef.Node(listOf("downloads", "srv-1")), MediaIds.parse(downloads))
        assertEquals(MediaRef.Node(listOf("radio", "custom")), MediaIds.parse(radio))
        // A deeper id stays in the namespace, whatever follows.
        assertEquals(
            MediaRef.Node(listOf("downloads", "srv/1", "album 7")),
            MediaIds.parse(MediaIds.node(MediaIds.Nodes.DOWNLOADS, "srv/1", "album 7")),
        )
    }

    @Test
    fun `cache keys are raw and quality agnostic`() {
        assertEquals("srv-1/song-9", MediaIds.cacheKey("srv-1", "song-9"))
        // Not URL-encoded: the same string is the DownloadRequest id and the DataSpec key.
        assertEquals("srv 1/a&b", MediaIds.cacheKey("srv 1", "a&b"))
    }

    @Test
    fun `existing ids are unchanged`() {
        assertEquals(MediaRef.SongRef("local", "12"), MediaIds.parse(MediaIds.song("local", "12")))
        assertEquals(
            MediaRef.Action("srv-1", MediaIds.Actions.SHUFFLE_ALL, null),
            MediaIds.parse(MediaIds.action("srv-1", MediaIds.Actions.SHUFFLE_ALL)),
        )
    }
}
