package com.raspify.player.ui.library

import com.raspify.player.AppContainer
import com.raspify.player.core.model.Playlist
import com.raspify.player.data.source.MusicSource

/**
 * ViewModel of the Playlists tab: the playlists of the active source. Reloads when the active source changes.
 *
 * @param container the app dependencies.
 */
internal class PlaylistsViewModel(container: AppContainer) :
    LibraryListViewModel<PlaylistsData>(container.sources, fetch = { source -> loadPlaylists(source) })

/**
 * The playlists of a source.
 *
 * @property playlists the playlists, in the order the source returns them.
 * @property supported false when the source has no playlists at all (see `SourceCapabilities.playlists`).
 */
internal data class PlaylistsData(val playlists: List<Playlist>, val supported: Boolean)

private suspend fun loadPlaylists(source: MusicSource): PlaylistsData {
    if (!source.capabilities.playlists) return PlaylistsData(playlists = emptyList(), supported = false)
    // Grid keys must be unique: drop duplicated ids, if a server ever sends them.
    return PlaylistsData(playlists = source.getPlaylists().distinctBy { it.id }, supported = true)
}
