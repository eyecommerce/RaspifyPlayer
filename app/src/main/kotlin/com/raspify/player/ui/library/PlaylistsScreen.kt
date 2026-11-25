package com.raspify.player.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.core.model.Playlist
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.prefs.AlbumGridSize
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.LibraryViewMode
import com.raspify.player.ui.components.CoverArt
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.components.PlaylistRow
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.coverUri
import com.raspify.player.ui.util.formatTotalDuration
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.screenContentPadding
import com.raspify.player.ui.util.songCountText

/**
 * The Playlists tab: the playlists of the active source as a compact list (cover, name, number of tracks and length)
 * or as a grid of covers, switched from the top bar and remembered (`AppSettings.playlistViewMode`), with the total
 * under the title. The grid follows the cover size of Settings → "Aspetto". Tap a playlist to open it; pull down to
 * refresh. A source without
 * playlists support, or without playlists yet, shows an explanatory empty state. The tab reloads by itself
 * when the active source changes, and shows the audio permission prompt or an error with "Riprova" if needed.
 *
 * @param nav app navigation.
 */
@Composable
fun PlaylistsScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel { PlaylistsViewModel(container) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Defaults first (list view): the saved choice arrives a moment later, before any playlist does.
    // The app-lived state (already loaded once the activity composes), so a recreation or a return to this screen
    // never composes a frame of the default layout.
    val savedSettings by container.settingsState.collectAsStateWithLifecycle()
    val settings = savedSettings ?: AppSettings()
    val saveSetting = rememberLibrarySettingsWriter()
    RefreshErrorSnackbars(viewModel.refreshErrors)

    val viewMode = settings.playlistViewMode
    // Every source has its own (saved) scroll position.
    val gridState = key(state.sourceId) { rememberLazyGridState() }
    val listState = key(state.sourceId) { rememberLazyListState() }
    val scrolled by remember(gridState, listState, viewMode) {
        derivedStateOf {
            if (viewMode == LibraryViewMode.LIST) listState.canScrollBackward else gridState.canScrollBackward
        }
    }
    val content = state.content
    val count = if (content is ListContent.Ready) content.data.playlists.size else 0
    val resources = LocalResources.current

    LibraryScaffold(
        title = stringResource(R.string.library_playlists_title),
        subtitle = if (count > 0) resources.getQuantityString(R.plurals.library_playlist_count, count, count) else null,
        nav = nav,
        scrolled = scrolled && content is ListContent.Ready,
        actions = {
            ViewModeToggle(mode = viewMode, onToggle = { mode -> saveSetting { it.setPlaylistViewMode(mode) } })
        },
    ) {
        when (content) {
            ListContent.Loading -> LoadingState()
            is ListContent.Failed -> LibraryError(error = content.error, onRetry = viewModel::retry)
            is ListContent.Ready -> {
                val data = content.data
                when {
                    !data.supported -> EmptyState(
                        icon = Icons.Rounded.PlaylistRemove,
                        title = stringResource(R.string.library_playlists_unsupported_title),
                        message = stringResource(R.string.library_playlists_unsupported_message),
                    )
                    data.playlists.isEmpty() -> EmptyState(
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        title = stringResource(R.string.library_playlists_empty_title),
                        message = stringResource(
                            if (state.sourceKind == SourceKind.LOCAL) {
                                R.string.library_playlists_empty_message_local
                            } else {
                                R.string.library_playlists_empty_message_server
                            },
                        ),
                        actionLabel = stringResource(R.string.library_refresh),
                        onAction = viewModel::retry,
                    )
                    else -> LibraryRefreshBox(refreshing = content.refreshing, onRefresh = viewModel::refresh) {
                        val onPlaylistClick = { playlist: Playlist -> nav.openPlaylist(playlist.sourceId, playlist.id) }
                        if (viewMode == LibraryViewMode.LIST) {
                            PlaylistList(playlists = data.playlists, listState = listState, onPlaylistClick = onPlaylistClick)
                        } else {
                            PlaylistGrid(
                                playlists = data.playlists,
                                gridSize = settings.albumGridSize,
                                gridState = gridState,
                                onPlaylistClick = onPlaylistClick,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The playlists as compact rows: cover, name, then "N brani • durata". */
@Composable
private fun PlaylistList(
    playlists: List<Playlist>,
    listState: LazyListState,
    onPlaylistClick: (Playlist) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = screenContentPadding(top = 4.dp, extraBottom = 24.dp),
    ) {
        items(items = playlists, key = { "playlist:${it.id}" }, contentType = { "playlistRow" }) { playlist ->
            PlaylistRow(playlist = playlist, onClick = { onPlaylistClick(playlist) })
        }
    }
}

@Composable
private fun PlaylistGrid(
    playlists: List<Playlist>,
    gridSize: AlbumGridSize,
    gridState: LazyGridState,
    onPlaylistClick: (Playlist) -> Unit,
) {
    LazyVerticalGrid(
        columns = coverGridCells(gridSize),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = coverGridContentPadding(),
        horizontalArrangement = Arrangement.spacedBy(CoverGridHorizontalSpacing),
        verticalArrangement = Arrangement.spacedBy(CoverGridVerticalSpacing),
    ) {
        items(items = playlists, key = { "playlist:${it.id}" }, contentType = { "playlist" }) { playlist ->
            PlaylistCard(playlist = playlist, onClick = { onPlaylistClick(playlist) })
        }
    }
}

/** Playlist tile matching the album cards: square rounded cover, name, then "N brani • durata". */
@Composable
private fun PlaylistCard(
    playlist: Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverUri = remember(playlist.sourceId, playlist.coverArtId) { playlist.coverUri() }
    Column(
        modifier = modifier
            .fillMaxWidth()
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
            placeholderIcon = Icons.AutoMirrored.Rounded.QueueMusic,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = playlist.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Text(
            text = joinMeta(songCountText(playlist.songCount), formatTotalDuration(playlist.durationMs)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}
