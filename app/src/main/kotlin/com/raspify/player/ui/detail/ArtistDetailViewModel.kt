package com.raspify.player.ui.detail

import com.raspify.player.AppContainer
import com.raspify.player.core.model.ArtistDetail
import com.raspify.player.core.model.StarTarget
import com.raspify.player.data.source.MusicSource

/**
 * State of [ArtistDetailScreen]: artist [artistId] of source `sourceId`, with their albums.
 *
 * @param container the app container.
 * @param sourceId the source the artist belongs to (from the route, not necessarily the active source).
 * @param artistId the artist id within that source.
 */
class ArtistDetailViewModel(
    container: AppContainer,
    sourceId: String,
    private val artistId: String,
) : DetailViewModel<ArtistDetail>(container.sources, sourceId) {

    init {
        reload()
    }

    override suspend fun load(source: MusicSource): ArtistDetail = source.getArtist(artistId)

    /** Adds the artist to the favourites or removes it; reverted with a message if the source refuses. */
    fun toggleStar() {
        toggleStarOptimistically(
            target = StarTarget.ARTIST,
            itemId = artistId,
            isStarred = { detail -> detail.artist.starred },
            withStarred = { detail, starred -> detail.copy(artist = detail.artist.copy(starred = starred)) },
        )
    }
}
