package com.raspify.player.ui.home

import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.data.prefs.HomeSectionSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HomeBodyTest {

    private val server = HomeSource(
        id = "srv",
        kind = SourceKind.SUBSONIC,
        name = "Navidrome casa",
        canStar = true,
        albumListTypes = AlbumListType.entries.toSet(),
        hasPlaylists = true,
    )

    private fun state(sectionState: (HomeSectionKind) -> SectionState, hasStations: Boolean, radioOn: Boolean = true) =
        HomeUiState(
            source = server,
            layout = HomeSectionSetting.DEFAULTS.map {
                if (it.section == HomeSectionKind.RADIO) it.copy(enabled = radioOn) else it
            },
            content = HomeContent.Sections(
                sourceHomeSections(HomeSectionSetting.DEFAULTS, server.capabilities)
                    .map { HomeSection(it, sectionState(it)) },
            ),
            hasStations = hasStations,
        )

    private val failed: (HomeSectionKind) -> SectionState = { SectionState.Failed(IOException("offline")) }
    private val empty: (HomeSectionKind) -> SectionState = { SectionState.Loaded() }

    @Test
    fun allFailedWithStationsKeepsTheFeedWithANotice() {
        val body = state(failed, hasStations = true).toBody()
        assertTrue(body is HomeBody.Feed)
        assertTrue((body as HomeBody.Feed).notice is HomeNotice.Failed)
        assertTrue(HomeSectionKind.RADIO in body.visible)
    }

    @Test
    fun allFailedWithoutStationsShowsTheError() {
        assertTrue(state(failed, hasStations = false).toBody() is HomeBody.Error)
    }

    @Test
    fun allFailedWithRadioHiddenShowsTheError() {
        assertTrue(state(failed, hasStations = true, radioOn = false).toBody() is HomeBody.Error)
    }

    @Test
    fun emptyLibraryWithStationsKeepsTheFeed() {
        val body = state(empty, hasStations = true).toBody()
        assertTrue(body is HomeBody.Feed)
        assertEquals(HomeNotice.Empty("Navidrome casa", isLocal = false), (body as HomeBody.Feed).notice)
    }

    @Test
    fun emptyLibraryWithoutStationsShowsServerEmpty() {
        assertEquals(HomeBody.ServerEmpty("Navidrome casa"), state(empty, hasStations = false).toBody())
    }
}
