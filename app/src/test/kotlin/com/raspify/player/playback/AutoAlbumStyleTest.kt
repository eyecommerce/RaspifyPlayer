package com.raspify.player.playback

import androidx.media3.session.MediaConstants
import com.raspify.player.data.prefs.LibraryViewMode
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoAlbumStyleTest {

    @Test
    fun `album lists in Android Auto follow the setting, grid by default`() {
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, albumStyleFor(null))
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, albumStyleFor(LibraryViewMode.GRID))
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, albumStyleFor(LibraryViewMode.LIST))
    }
}
