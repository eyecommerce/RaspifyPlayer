package com.raspify.player.ui.navigation

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import com.raspify.player.AppContainer
import com.raspify.player.core.model.AlbumListType

/** Navigation actions available to every screen. Implemented by the NavHost owner (AppRoot). */
interface AppNavigator {
    fun openAlbum(sourceId: String, albumId: String)
    fun openArtist(sourceId: String, artistId: String)
    fun openPlaylist(sourceId: String, playlistId: String)

    /** "Mostra tutto" from a Home section: the Albums tab pre-sorted by [type]. */
    fun openAlbumList(type: AlbumListType)
    fun openSearch()
    fun openSettings()

    /** [serverId] null = add a new server. */
    fun openServerEditor(serverId: String?)
    fun openNowPlaying()
    fun back()

    /** The downloads list ("Download"), from Settings and Home. */
    fun openDownloads()

    /** The equalizer, from Settings → Audio. */
    fun openEqualizer()

    /** "Personalizza Home", from Settings → Aspetto. */
    fun openHomeCustomize()

    /** Every radio station, from the Home "Radio" section ("Mostra tutto"). */
    fun openRadio()

    /** The editor of one of the user's own stations; [stationId] null = add a new one. */
    fun openRadioEditor(stationId: String?)

    /** "Mostra tutto" of the Home "Playlist" section: switches to the Playlists tab (as its bottom bar item does). */
    fun openPlaylists()
}

/** Route patterns for the NavHost. Arguments are Uri-encoded. */
object Routes {
    const val HOME = "home"
    const val ALBUMS = "albums?type={type}"
    const val ARTISTS = "artists"
    const val PLAYLISTS = "playlists"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val SERVER_EDIT = "server?id={id}"
    const val ALBUM = "album/{sourceId}/{id}"
    const val ARTIST = "artist/{sourceId}/{id}"
    const val PLAYLIST = "playlist/{sourceId}/{id}"
    const val DOWNLOADS = "downloads"
    const val EQUALIZER = "equalizer"
    const val HOME_CUSTOMIZE = "home_customize"
    const val RADIO = "radio"
    const val RADIO_EDIT = "radio_edit?id={id}"

    fun albums(type: AlbumListType? = null) = if (type == null) "albums" else "albums?type=${type.name}"
    fun serverEdit(id: String?) = if (id == null) "server" else "server?id=${Uri.encode(id)}"
    fun album(sourceId: String, id: String) = "album/${Uri.encode(sourceId)}/${Uri.encode(id)}"
    fun artist(sourceId: String, id: String) = "artist/${Uri.encode(sourceId)}/${Uri.encode(id)}"
    fun playlist(sourceId: String, id: String) = "playlist/${Uri.encode(sourceId)}/${Uri.encode(id)}"
    fun radioEdit(id: String?) = if (id == null) "radio_edit" else "radio_edit?id=${Uri.encode(id)}"
}

/** Provided by MainActivity. */
val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }
