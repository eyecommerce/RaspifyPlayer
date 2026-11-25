package com.raspify.player.ui.detail

import com.raspify.player.AppContainer
import com.raspify.player.core.model.AlbumDetail
import com.raspify.player.core.model.StarTarget
import com.raspify.player.data.source.MusicSource

/**
 * State of [AlbumDetailScreen]: album [albumId] of source `sourceId`, with its songs.
 *
 * @param container the app container.
 * @param sourceId the source the album belongs to (from the route, not necessarily the active source).
 * @param albumId the album id within that source.
 */
class AlbumDetailViewModel(
    container: AppContainer,
    sourceId: String,
    private val albumId: String,
) : DetailViewModel<AlbumDetail>(container.sources, sourceId) {

    init {
        reload()
    }

    override suspend fun load(source: MusicSource): AlbumDetail = source.getAlbum(albumId)

    /** Adds the album to the favourites or removes it; reverted with a message if the source refuses. */
    fun toggleStar() {
        toggleStarOptimistically(
            target = StarTarget.ALBUM,
            itemId = albumId,
            isStarred = { detail -> detail.album.starred },
            withStarred = { detail, starred -> detail.copy(album = detail.album.copy(starred = starred)) },
        )
    }
}
