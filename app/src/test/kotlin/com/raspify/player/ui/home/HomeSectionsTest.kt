package com.raspify.player.ui.home

import com.raspify.player.core.model.AlbumListType
import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.data.prefs.HomeSectionKind.DOWNLOADED
import com.raspify.player.data.prefs.HomeSectionKind.FREQUENT
import com.raspify.player.data.prefs.HomeSectionKind.NEWEST
import com.raspify.player.data.prefs.HomeSectionKind.PLAYLISTS
import com.raspify.player.data.prefs.HomeSectionKind.QUICK_ACTIONS
import com.raspify.player.data.prefs.HomeSectionKind.RADIO
import com.raspify.player.data.prefs.HomeSectionKind.RANDOM
import com.raspify.player.data.prefs.HomeSectionKind.RECENT
import com.raspify.player.data.prefs.HomeSectionKind.STARRED
import com.raspify.player.data.prefs.HomeSectionSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSectionsTest {

    private val server = HomeCapabilities(
        albumListTypes = AlbumListType.entries.toSet(),
        playlists = true,
        downloads = true,
    )

    /** Like the on-device library: no starring or play counts, no downloads. */
    private val local = HomeCapabilities(
        albumListTypes = setOf(AlbumListType.NEWEST, AlbumListType.RANDOM, AlbumListType.ALPHABETICAL_BY_NAME),
        playlists = true,
        downloads = false,
    )

    private fun layout(vararg entries: Pair<HomeSectionKind, Boolean>) =
        entries.map { (kind, enabled) -> HomeSectionSetting(kind, enabled) }

    @Test
    fun defaultsShowEverythingInOrderOnAServer() {
        assertEquals(
            listOf(QUICK_ACTIONS, DOWNLOADED, RADIO, NEWEST, RECENT, FREQUENT, RANDOM, STARRED, PLAYLISTS),
            visibleHomeSections(HomeSectionSetting.DEFAULTS, server),
        )
    }

    @Test
    fun unsupportedSectionsAreHidden() {
        assertEquals(
            listOf(QUICK_ACTIONS, RADIO, NEWEST, RANDOM, PLAYLISTS),
            visibleHomeSections(HomeSectionSetting.DEFAULTS, local),
        )
        val noPlaylists = server.copy(playlists = false)
        assertFalse(PLAYLISTS in visibleHomeSections(HomeSectionSetting.DEFAULTS, noPlaylists))
    }

    @Test
    fun userOrderAndSwitchesWin() {
        val custom = layout(
            PLAYLISTS to true,
            NEWEST to false,
            QUICK_ACTIONS to true,
            RANDOM to true,
            DOWNLOADED to false,
        )
        assertEquals(listOf(PLAYLISTS, QUICK_ACTIONS, RANDOM), visibleHomeSections(custom, server))
    }

    @Test
    fun duplicatesKeepTheFirstOccurrence() {
        val custom = layout(RANDOM to true, NEWEST to true, RANDOM to true)
        assertEquals(listOf(RANDOM, NEWEST), visibleHomeSections(custom, server))
    }

    @Test
    fun aDisabledFirstOccurrenceHidesTheKindEvenIfRepeatedEnabled() {
        // The repository never stores duplicates; if it ever did, the first entry rules as it does there.
        val custom = layout(RANDOM to false, NEWEST to true, RANDOM to true)
        assertEquals(listOf(NEWEST), visibleHomeSections(custom, server))
    }

    @Test
    fun sourceSectionsAreTheAlbumCarouselsAndPlaylists() {
        assertEquals(
            listOf(NEWEST, RECENT, FREQUENT, RANDOM, STARRED, PLAYLISTS),
            sourceHomeSections(HomeSectionSetting.DEFAULTS, server),
        )
        assertEquals(listOf(NEWEST, RANDOM, PLAYLISTS), sourceHomeSections(HomeSectionSetting.DEFAULTS, local))
    }

    @Test
    fun albumListTypeMapping() {
        assertEquals(AlbumListType.NEWEST, NEWEST.albumListType())
        assertEquals(AlbumListType.RECENT, RECENT.albumListType())
        assertEquals(AlbumListType.FREQUENT, FREQUENT.albumListType())
        assertEquals(AlbumListType.RANDOM, RANDOM.albumListType())
        assertEquals(AlbumListType.STARRED, STARRED.albumListType())
        assertNull(QUICK_ACTIONS.albumListType())
        assertNull(DOWNLOADED.albumListType())
        assertNull(RADIO.albumListType())
        assertNull(PLAYLISTS.albumListType())
        assertTrue(PLAYLISTS.isLoadedFromSource)
        assertFalse(RADIO.isLoadedFromSource)
    }

    @Test
    fun emptinessNeedsAnAlbumCarousel() {
        assertTrue(requestsAlbumCarousels(HomeSectionSetting.DEFAULTS))
        val noCarousels = HomeSectionSetting.DEFAULTS.map {
            if (it.section.albumListType() != null) it.copy(enabled = false) else it
        }
        assertFalse(requestsAlbumCarousels(noCarousels))
        assertTrue(requestsAlbumCarousels(layout(STARRED to true)))
    }

    @Test
    fun contentStateHelpers() {
        val loading = HomeContent.Sections(listOf(HomeSection(NEWEST, SectionState.Loading)))
        assertTrue(loading.isLoading)
        assertFalse(loading.isEmpty)

        val failed = HomeContent.Sections(listOf(HomeSection(NEWEST, SectionState.Failed(RuntimeException("x")))))
        assertTrue(failed.allFailed)
        assertFalse(failed.isEmpty)

        val empty = HomeContent.Sections(
            listOf(HomeSection(NEWEST, SectionState.Loaded()), HomeSection(PLAYLISTS, SectionState.Loaded())),
        )
        assertTrue(empty.isEmpty)
        assertNull(empty.stateOf(RANDOM))

        assertTrue(HomeContent.Sections(emptyList()).isEmpty)
        assertFalse(HomeContent.Sections(emptyList()).allFailed)
    }
}
