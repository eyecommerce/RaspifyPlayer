package com.raspify.player.ui.util

import android.net.Uri
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.Playlist
import com.raspify.player.core.model.Song

/** Cover uri of this song (see [ArtworkUris.cover]); null when it has no artwork. */
fun Song.coverUri(sizePx: Int = ArtworkUris.SIZE_THUMB): Uri? = ArtworkUris.cover(sourceId, coverArtId, sizePx)

/** Cover uri of this album (see [ArtworkUris.cover]); null when it has no artwork. */
fun Album.coverUri(sizePx: Int = ArtworkUris.SIZE_THUMB): Uri? = ArtworkUris.cover(sourceId, coverArtId, sizePx)

/** Picture uri of this artist (see [ArtworkUris.cover]); null when it has no artwork. */
fun Artist.coverUri(sizePx: Int = ArtworkUris.SIZE_THUMB): Uri? = ArtworkUris.cover(sourceId, coverArtId, sizePx)

/** Cover uri of this playlist (see [ArtworkUris.cover]); null when it has no artwork. */
fun Playlist.coverUri(sizePx: Int = ArtworkUris.SIZE_THUMB): Uri? = ArtworkUris.cover(sourceId, coverArtId, sizePx)
