package com.raspify.player.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.raspify.player.R
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.Playlist
import com.raspify.player.ui.util.albumCountText
import com.raspify.player.ui.util.coverUri
import com.raspify.player.ui.util.formatTotalDuration
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.songCountText

/**
 * Album tile for grids and carousels: square rounded cover, then one line of title and one of artist.
 *
 * @param album the album to show.
 * @param onClick called on tap (usually `nav.openAlbum(album.sourceId, album.id)`).
 * @param modifier extra modifiers.
 * @param size card width for horizontal carousels (e.g. `148.dp`). Leave [Dp.Unspecified] in grids:
 *   the card then fills the cell width.
 */
@Composable
fun AlbumCard(
    album: Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = Dp.Unspecified,
) {
    val coverUri = remember(album.sourceId, album.coverArtId) { album.coverUri() }
    val widthModifier = if (size.isSpecified) Modifier.width(size) else Modifier.fillMaxWidth()
    Column(
        modifier = modifier
            .then(widthModifier)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(bottom = 6.dp),
    ) {
        CoverArt(
            uri = coverUri,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            shape = MaterialTheme.shapes.medium,
            placeholderIcon = Icons.Rounded.Album,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = album.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Text(
            text = album.artist ?: stringResource(R.string.ui_unknown_artist),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/**
 * Full-width list row for an artist: circular avatar, name and "N album".
 *
 * @param artist the artist to show.
 * @param onClick called on tap (usually `nav.openArtist(artist.sourceId, artist.id)`).
 * @param modifier extra modifiers.
 */
@Composable
fun ArtistRow(
    artist: Artist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverUri = remember(artist.sourceId, artist.coverArtId) { artist.coverUri() }
    ListRow(onClick = onClick, modifier = modifier) {
        CoverArt(
            uri = coverUri,
            modifier = Modifier.size(56.dp),
            shape = CircleShape,
            placeholderIcon = Icons.Rounded.Person,
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (artist.albumCount > 0) {
                Text(
                    text = albumCountText(artist.albumCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Compact artist tile for horizontal rows (search results, "artists" carousels): a circular avatar of
 * [size] with the name centered below.
 *
 * @param artist the artist to show.
 * @param onClick called on tap.
 * @param modifier extra modifiers.
 * @param size avatar diameter, which is also the tile width.
 */
@Composable
fun ArtistAvatar(
    artist: Artist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
) {
    val coverUri = remember(artist.sourceId, artist.coverArtId) { artist.coverUri() }
    Column(
        modifier = modifier
            .width(size)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CoverArt(
            uri = coverUri,
            modifier = Modifier.size(size),
            shape = CircleShape,
            placeholderIcon = Icons.Rounded.Person,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = artist.name,
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Full-width list row for a playlist: rounded cover, name and "N brani • durata".
 *
 * @param playlist the playlist to show.
 * @param onClick called on tap (usually `nav.openPlaylist(playlist.sourceId, playlist.id)`).
 * @param modifier extra modifiers.
 */
@Composable
fun PlaylistRow(
    playlist: Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverUri = remember(playlist.sourceId, playlist.coverArtId) { playlist.coverUri() }
    ListRow(onClick = onClick, modifier = modifier) {
        CoverArt(
            uri = coverUri,
            modifier = Modifier.size(56.dp),
            shape = MaterialTheme.shapes.small,
            placeholderIcon = Icons.AutoMirrored.Rounded.QueueMusic,
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = joinMeta(songCountText(playlist.songCount), formatTotalDuration(playlist.durationMs)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Shared layout of the full-width rows: 72dp min height, 16dp side padding, ripple on the whole row. */
@Composable
private fun ListRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
