package com.raspify.player.ui.detail

import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.model.PlaylistDetail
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
private val PlaylistHeaderCollapseThreshold = 256.dp

/** Lines of the playlist description shown before it is expanded with a tap. */
private const val DESCRIPTION_COLLAPSED_LINES = 3

private const val KEY_HEADER = "header"
private const val KEY_DESCRIPTION = "description"
private const val KEY_EMPTY = "empty"
private const val CONTENT_SONG = "song"

/**
 * Playlist page: the artwork header (cover, name, owner, "N brani • durata", "Riproduci", "Casuale" and, for server
 * playlists, the "Scarica" action ([DownloadListAction])),
 * the playlist description when there is one, then the songs in playlist order with their covers. The song
 * loaded in the player is highlighted, and every song has the standard song menu.
 *
 * The page is tinted with the cover colors through [ArtworkTheme], which follows the user's artwork theming
 * setting.
 *
 * @param sourceId source the playlist belongs to (from the route; it may differ from the active source).
 * @param playlistId playlist id within that source.
 * @param nav app navigation.
 */
@Composable
fun PlaylistDetailScreen(sourceId: String, playlistId: String, nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel(key = "playlist/$sourceId/$playlistId") {
        PlaylistDetailViewModel(container, sourceId, playlistId)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val collapsed by listState.rememberHeaderCollapsed(PlaylistHeaderCollapseThreshold)

    val detail = state.contentOrNull
    val coverUri = remember(detail) { detail?.headerArtworkUri() }

    ArtworkTheme(artworkUri = coverUri) {
        DetailFrame(
            state = state,
            title = detail?.playlist?.name,
            collapsed = collapsed,
            onBack = nav::back,
            onRetry = viewModel::reload,
        ) { loaded ->
            PlaylistContent(
                detail = loaded.content,
                coverUri = coverUri,
                listState = listState,
                nav = nav,
            )
        }
    }
}

@Composable
private fun PlaylistContent(
    detail: PlaylistDetail,
    coverUri: Uri?,
    listState: LazyListState,
    nav: AppNavigator,
) {
    val player = LocalAppContainer.current.player
    val playback by player.state.collectAsStateWithLifecycle()
    val songMenu = rememberSongMenuActions(nav)
    val playlist = detail.playlist
    val songs = detail.songs
    val songsDurationMs = remember(songs) { songs.sumOf { it.durationMs } }
    val totalDurationMs = if (songsDurationMs > 0L) songsDurationMs else playlist.durationMs
    val owner = playlist.owner?.trim().takeUnless { it.isNullOrEmpty() }
    val description = playlist.comment?.trim().takeUnless { it.isNullOrEmpty() }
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
                title = playlist.name,
                subtitle = owner?.let { stringResource(R.string.detail_playlist_owner, it) },
                meta = joinMeta(songCountText(songs.size), formatTotalDuration(totalDurationMs)),
                onPlay = if (hasSongs) ({ player.playSongs(songs, 0) }) else null,
                onShuffle = if (hasSongs) ({ player.playSongs(songs, 0, shuffle = true) }) else null,
                placeholderIcon = Icons.AutoMirrored.Rounded.QueueMusic,
                topBarHeight = DetailTopBarHeight,
                extraActions = if (downloadable) {
                    { DownloadListAction(songs = songs) }
                } else {
                    null
                },
            )
        }
        if (description != null) {
            item(key = KEY_DESCRIPTION, contentType = KEY_DESCRIPTION) {
                PlaylistDescription(text = description)
            }
        }
        if (!hasSongs) {
            item(key = KEY_EMPTY, contentType = KEY_EMPTY) {
                DetailEmptyState(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    title = stringResource(R.string.detail_playlist_empty_title),
                    message = stringResource(R.string.detail_playlist_empty_message),
                )
            }
        }
        // No explicit keys: a playlist may list the same song more than once.
        itemsIndexed(items = songs, contentType = { _, _ -> CONTENT_SONG }) { index, song ->
            SongRow(
                song = song,
                onClick = { player.playSongs(songs, index) },
                isCurrent = nowPlaying != null &&
                    nowPlaying.sourceId == song.sourceId &&
                    nowPlaying.songId == song.id,
                isPlaying = isPlaying,
                actions = songMenu(song),
            )
        }
    }
}

/**
 * The playlist description (its comment), centered under the header. Long texts are cut after a few lines
 * and expand or collapse with a tap.
 */
@Composable
private fun PlaylistDescription(text: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var overflowing by remember { mutableStateOf(false) }
    val toggleLabel = stringResource(
        if (expanded) R.string.detail_description_collapse else R.string.detail_description_expand,
    )
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = if (expanded) Int.MAX_VALUE else DESCRIPTION_COLLAPSED_LINES,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout -> if (!expanded) overflowing = layout.hasVisualOverflow },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = expanded || overflowing, onClickLabel = toggleLabel) { expanded = !expanded }
            .animateContentSize()
            .padding(8.dp),
    )
}

/** Large cover of the header; falls back to the first song cover when the playlist has none of its own. */
private fun PlaylistDetail.headerArtworkUri(): Uri? = ArtworkUris.cover(
    sourceId = playlist.sourceId,
    coverArtId = playlist.coverArtId ?: songs.firstNotNullOfOrNull { it.coverArtId },
    sizePx = ArtworkUris.SIZE_LARGE,
)
