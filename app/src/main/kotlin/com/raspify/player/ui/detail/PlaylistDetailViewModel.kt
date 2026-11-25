package com.raspify.player.ui.detail

import com.raspify.player.AppContainer
import com.raspify.player.core.model.PlaylistDetail
import com.raspify.player.data.source.MusicSource

/**
 * State of [PlaylistDetailScreen]: playlist [playlistId] of source `sourceId`, with its songs in order.
 *
 * @param container the app container.
 * @param sourceId the source the playlist belongs to (from the route, not necessarily the active source).
 * @param playlistId the playlist id within that source.
 */
class PlaylistDetailViewModel(
    container: AppContainer,
    sourceId: String,
    private val playlistId: String,
) : DetailViewModel<PlaylistDetail>(container.sources, sourceId) {

    init {
        reload()
    }

    override suspend fun load(source: MusicSource): PlaylistDetail = source.getPlaylist(playlistId)
}
