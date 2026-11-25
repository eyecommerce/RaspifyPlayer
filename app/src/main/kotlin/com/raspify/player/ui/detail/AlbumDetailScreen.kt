package com.raspify.player.ui.detail

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.model.AlbumDetail
import com.raspify.player.core.model.Song
import com.raspify.player.ui.components.DetailHeader
import com.raspify.player.ui.components.SongRow
import com.raspify.player.ui.components.rememberSongMenuActions
import com.raspify.player.ui.downloads.DownloadListAction
import com.raspify.player.ui.downloads.hasDownloadableSongs
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.theme.ArtworkTheme
import com.raspify.player.ui.util.formatTotalDuration
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.screenContentPadding
import com.raspify.player.ui.util.songCountText

/**
 * Scroll distance after which the top bar turns opaque: the header title (below the 232dp cover and a 24dp
 * gap) then starts sliding under the bar.
 */
private val AlbumHeaderCollapseThreshold = 256.dp

private const val KEY_HEADER = "header"
private const val KEY_EMPTY = "empty"
private const val CONTENT_DISC = "disc"
private const val CONTENT_TRACK = "track"

/**
 * Album page: the artwork header (cover, title, the artist linking to their page, "anno • N brani • durata",
 * "Riproduci", "Casuale", a heart when the source supports favourites and, for server albums, the "Scarica" action
 * ([DownloadListAction])), then the tracks with their numbers and their download indicators,
 * under a "Disco N" title for each disc when the album has more than one. The song loaded in the player is
 * highlighted, and every track has the standard song menu.
 *
 * The page is tinted with the cover colors through [ArtworkTheme], which follows the user's artwork theming
 * setting.
 *
 * @param sourceId source the album belongs to (from the route; it may differ from the active source).
 * @param albumId album id within that source.
 * @param nav app navigation.
 */
@Composable
fun AlbumDetailScreen(sourceId: String, albumId: String, nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel(key = "album/$sourceId/$albumId") {
        AlbumDetailViewModel(container, sourceId, albumId)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val collapsed by listState.rememberHeaderCollapsed(AlbumHeaderCollapseThreshold)
    DetailMessagesEffect(viewModel.messages)

    val detail = state.contentOrNull
    val coverUri = remember(detail) { detail?.headerArtworkUri() }

    ArtworkTheme(artworkUri = coverUri) {
        DetailFrame(
            state = state,
            title = detail?.album?.name,
            collapsed = collapsed,
            onBack = nav::back,
            onRetry = viewModel::reload,
        ) { loaded ->
            AlbumContent(
                detail = loaded.content,
                canStar = loaded.canStar,
                coverUri = coverUri,
                listState = listState,
                nav = nav,
                onToggleStar = viewModel::toggleStar,
            )
        }
    }
}

@Composable
private fun AlbumContent(
    detail: AlbumDetail,
    canStar: Boolean,
    coverUri: Uri?,
    listState: LazyListState,
    nav: AppNavigator,
    onToggleStar: () -> Unit,
) {
    val player = LocalAppContainer.current.player
    val playback by player.state.collectAsStateWithLifecycle()
    val songMenu = rememberSongMenuActions(nav)
    val album = detail.album
    val songs = detail.songs
    val entries = remember(songs, album.artist) { buildAlbumEntries(songs, album.artist) }
    val songsDurationMs = remember(songs) { songs.sumOf { it.durationMs } }
    val totalDurationMs = if (songsDurationMs > 0L) songsDurationMs else album.durationMs
    val nowPlaying = playback.nowPlaying
    val isPlaying = playback.isPlaying
    val hasSongs = songs.isNotEmpty()
    val downloadable = remember(songs) { hasDownloadableSongs(songs) }

    LazyColumn(
        state = listState,
        contentPadding = screenContentPadding(),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = KEY_HEADER, contentType = KEY_HEADER) {
            DetailHeader(
                artworkUri = coverUri,
                title = album.name,
                subtitle = album.artist,
                meta = joinMeta(
                    album.year?.toString(),
                    songCountText(songs.size),
                    formatTotalDuration(totalDurationMs),
                ),
                onPlay = if (hasSongs) ({ player.playSongs(songs, 0) }) else null,
                onShuffle = if (hasSongs) ({ player.playSongs(songs, 0, shuffle = true) }) else null,
                starred = if (canStar) album.starred else null,
                onToggleStar = onToggleStar,
                onSubtitleClick = album.artistId?.let { artistId -> { nav.openArtist(album.sourceId, artistId) } },
                topBarHeight = DetailTopBarHeight,
                extraActions = if (downloadable) {
                    { DownloadListAction(songs = songs) }
                } else {
                    null
                },
            )
        }
        if (!hasSongs) {
            item(key = KEY_EMPTY, contentType = KEY_EMPTY) {
                DetailEmptyState(
                    icon = Icons.Rounded.MusicOff,
                    title = stringResource(R.string.detail_album_empty_title),
                    message = stringResource(R.string.detail_album_empty_message),
                )
            }
        }
        items(items = entries, contentType = { entry -> entry.contentType }) { entry ->
            when (entry) {
                is AlbumEntry.Disc -> DiscHeader(number = entry.number)
                is AlbumEntry.Track -> {
                    val song = entry.song
                    SongRow(
                        song = entry.displaySong,
                        onClick = { player.playSongs(songs, entry.index) },
                        showCover = false,
                        trackNumber = entry.number,
                        isCurrent = nowPlaying != null &&
                            nowPlaying.sourceId == song.sourceId &&
                            nowPlaying.songId == song.id,
                        isPlaying = isPlaying,
                        // "Vai all'album" would lead right back here.
                        actions = songMenu(song).copy(onGoToAlbum = null),
                    )
                }
            }
        }
    }
}

/** "Disco N" title above the tracks of a disc, aligned with the track numbers and titles of [SongRow]. */
@Composable
private fun DiscHeader(number: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Same 32dp column and 10dp gap as the track number of SongRow.
        Box(modifier = Modifier.width(32.dp), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.Album,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.detail_disc, number),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One row of the album track list. */
private sealed interface AlbumEntry {
    /** Lazy list content type, so rows of the same kind are recycled together. */
    val contentType: String

    /** "Disco N" title, shown before the tracks of each disc only when the album has more than one. */
    data class Disc(val number: Int) : AlbumEntry {
        override val contentType: String get() = CONTENT_DISC
    }

    /**
     * A track.
     *
     * @property index position of the song in the album song list, i.e. in the queue started by a tap.
     * @property song the song itself (play queue, menu, current-song check).
     * @property displaySong what the row shows: without the artist line when it is the album artist.
     * @property number number shown on the left: the track tag, or the position in the disc without one.
     */
    data class Track(val index: Int, val song: Song, val displaySong: Song, val number: Int) : AlbumEntry {
        override val contentType: String get() = CONTENT_TRACK
    }
}

/**
 * Flattens [songs] into list entries, keeping their order (which is also the play order): a disc title before
 * each disc when there is more than one, then the tracks. Repeating the album artist on every row adds
 * nothing, so it is only shown for tracks by someone else (featurings, compilations).
 */
private fun buildAlbumEntries(songs: List<Song>, albumArtist: String?): List<AlbumEntry> {
    val multiDisc = songs.mapNotNullTo(HashSet()) { it.disc }.size > 1
    val entries = ArrayList<AlbumEntry>(songs.size + 4)
    var currentDisc: Int? = null
    var positionInDisc = 0
    songs.forEachIndexed { index, song ->
        val disc = song.disc
        if (multiDisc && disc != null && disc != currentDisc) {
            currentDisc = disc
            positionInDisc = 0
            entries += AlbumEntry.Disc(number = disc)
        }
        positionInDisc++
        val byAlbumArtist = albumArtist != null && song.artist.equals(albumArtist, ignoreCase = true)
        entries += AlbumEntry.Track(
            index = index,
            song = song,
            displaySong = if (byAlbumArtist) song.copy(artist = null) else song,
            number = song.track?.takeIf { it > 0 } ?: positionInDisc,
        )
    }
    return entries
}

/** Large cover of the header; falls back to the first track cover when the album has none of its own. */
private fun AlbumDetail.headerArtworkUri(): Uri? = ArtworkUris.cover(
    sourceId = album.sourceId,
    coverArtId = album.coverArtId ?: songs.firstNotNullOfOrNull { it.coverArtId },
    sizePx = ArtworkUris.SIZE_LARGE,
)
