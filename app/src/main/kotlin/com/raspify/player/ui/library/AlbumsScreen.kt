package com.raspify.player.ui.library

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.prefs.AlbumGridSize
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.LibraryViewMode
import com.raspify.player.ui.components.AlbumCard
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.screenContentPadding
import kotlinx.coroutines.launch

/** The next page is requested when the last visible album is this close to the end of the grid or list. */
private const val LOAD_MORE_THRESHOLD = 20

/**
 * The Albums tab: the albums of the active source as an adaptive grid of covers, or as a compact list.
 *
 * The top bar has the grid/list toggle (the choice is saved in `AppSettings.albumViewMode`, so every album list
 * remembers it, the "Mostra tutto" lists from Home included) and the sort menu listing the orders the active source
 * supports; the current order is shown under the title. The grid follows the cover size of Settings → "Aspetto". On a
 * server the "Solo scaricati" chip next to the source switcher shows only the downloaded albums. Further pages load
 * while scrolling (with a spinner at the bottom); the random order shows one selection with a "Ricarica" button
 * instead. Pull down to refresh; tap an album to open it. The tab reloads by itself when the active source changes,
 * and shows the audio permission prompt, an error with "Riprova" or an empty state when there are no albums to show.
 *
 * @param nav app navigation.
 * @param initialType order to show first (e.g. from a "Mostra tutto" link on Home). Null, or an order the
 *   source does not support, means alphabetical by title (newest first where that is not available).
 */
@Composable
fun AlbumsScreen(nav: AppNavigator, initialType: AlbumListType? = null) {
    val container = LocalAppContainer.current
    val viewModel = viewModel { AlbumsViewModel(container, initialType) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Defaults first (grid, medium covers): the saved choice arrives a moment later, before any album does.
    // The app-lived state (already loaded once the activity composes), so a recreation or a return to this screen
    // never composes a frame of the default layout.
    val savedSettings by container.settingsState.collectAsStateWithLifecycle()
    val settings = savedSettings ?: AppSettings()
    val saveSetting = rememberLibrarySettingsWriter()
    RefreshErrorSnackbars(viewModel.refreshErrors)

    val viewMode = settings.albumViewMode
    // Every source, order, filter and view has its own (saved) scroll position: a different list starts from the top.
    val listKey = "${state.sourceId}/${state.sort?.name}/${state.downloadedOnly}"
    val gridState = key(listKey) { rememberLazyGridState() }
    val listState = key(listKey) { rememberLazyListState() }
    val scrolled by remember(gridState, listState, viewMode) {
        derivedStateOf {
            if (viewMode == LibraryViewMode.LIST) listState.canScrollBackward else gridState.canScrollBackward
        }
    }
    val content = state.content
    val sort = state.sort
    val sortLabel = sort?.let { stringResource(it.labelRes) }
    val subtitle = if (state.downloadedOnly) {
        joinMeta(stringResource(R.string.library_filter_downloaded), sortLabel)
    } else {
        sortLabel
    }

    LibraryScaffold(
        title = stringResource(R.string.library_albums_title),
        subtitle = subtitle,
        nav = nav,
        scrolled = scrolled && content is AlbumsContent.Loaded,
        actions = {
            ViewModeToggle(mode = viewMode, onToggle = { mode -> saveSetting { it.setAlbumViewMode(mode) } })
            if (state.sortOptions.size > 1) {
                SortMenu(selected = sort, options = state.sortOptions, onSelect = viewModel::selectSort)
            }
        },
        headerAccessory = {
            // Servers only: the on-device library has nothing to download.
            if (state.canFilterDownloaded) {
                DownloadedFilterChip(selected = state.downloadedOnly, onSelectedChange = viewModel::setDownloadedOnly)
            }
        },
    ) {
        when (content) {
            AlbumsContent.Loading -> LoadingState()
            AlbumsContent.Unsupported -> EmptyState(
                icon = Icons.Rounded.Album,
                title = stringResource(R.string.library_albums_unsupported_title),
                message = stringResource(R.string.library_albums_unsupported_message),
            )
            is AlbumsContent.Failed -> LibraryError(error = content.error, onRetry = viewModel::retry)
            is AlbumsContent.Loaded -> when {
                content.albums.isEmpty() && state.downloadedOnly -> EmptyState(
                    icon = Icons.Rounded.DownloadDone,
                    title = stringResource(R.string.library_downloaded_empty_title),
                    message = stringResource(R.string.library_downloaded_empty_message),
                    actionLabel = stringResource(R.string.library_downloaded_show_all),
                    onAction = { viewModel.setDownloadedOnly(false) },
                )
                content.albums.isEmpty() ->
                    AlbumsEmptyState(sort = sort, sourceKind = state.sourceKind, nav = nav, onReload = viewModel::retry)
                else -> AlbumCollection(
                    content = content,
                    viewMode = viewMode,
                    gridSize = settings.albumGridSize,
                    showReload = sort == AlbumListType.RANDOM,
                    gridState = gridState,
                    listState = listState,
                    onAlbumClick = { album -> nav.openAlbum(album.sourceId, album.id) },
                    onRefresh = viewModel::refresh,
                    onLoadMore = viewModel::loadMore,
                    onRetryLoadMore = viewModel::retryLoadMore,
                )
            }
        }
    }
}

/**
 * The albums as a cover grid or a compact list, with pull-to-refresh, infinite paging and its footer: a spinner
 * while more pages exist, "Riprova" after a failed page, or "Ricarica" ([showReload]) at the end of a random
 * selection.
 */
@Composable
private fun AlbumCollection(
    content: AlbumsContent.Loaded,
    viewMode: LibraryViewMode,
    gridSize: AlbumGridSize,
    showReload: Boolean,
    gridState: LazyGridState,
    listState: LazyListState,
    onAlbumClick: (Album) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    val nearEnd by remember(gridState, listState, viewMode) {
        derivedStateOf {
            val (lastVisible, total) = if (viewMode == LibraryViewMode.LIST) {
                val layout = listState.layoutInfo
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
            } else {
                val layout = gridState.layoutInfo
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
            }
            lastVisible >= 0 && lastVisible >= total - LOAD_MORE_THRESHOLD
        }
    }
    // Checked again after every new page, so a screen showing a whole page at once keeps filling up.
    LaunchedEffect(nearEnd, content.albums.size) {
        if (nearEnd) currentOnLoadMore()
    }
    val footer = when {
        content.loadMoreError != null -> AlbumsFooter.LOAD_MORE_FAILED
        !content.endReached -> AlbumsFooter.LOADING_MORE
        showReload -> AlbumsFooter.RELOAD
        else -> null
    }
    val onReload = {
        // A new random selection replaces the whole list: show it from the top.
        scope.launch {
            if (viewMode == LibraryViewMode.LIST) listState.scrollToItem(0) else gridState.scrollToItem(0)
        }
        onRefresh()
    }

    LibraryRefreshBox(refreshing = content.refreshing, onRefresh = onRefresh) {
        if (viewMode == LibraryViewMode.LIST) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = screenContentPadding(top = 4.dp, extraBottom = 24.dp),
            ) {
                items(items = content.albums, key = { "album:${it.id}" }, contentType = { "albumRow" }) { album ->
                    AlbumListRow(album = album, onClick = { onAlbumClick(album) })
                }
                if (footer != null) {
                    item(key = "footer", contentType = "footer") {
                        FooterBox(footer = footer, onRetryLoadMore = onRetryLoadMore, onReload = onReload)
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = coverGridCells(gridSize),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = coverGridContentPadding(),
                horizontalArrangement = Arrangement.spacedBy(CoverGridHorizontalSpacing),
                verticalArrangement = Arrangement.spacedBy(CoverGridVerticalSpacing),
            ) {
                items(items = content.albums, key = { "album:${it.id}" }, contentType = { "album" }) { album ->
                    AlbumCard(album = album, onClick = { onAlbumClick(album) })
                }
                if (footer != null) {
                    item(key = "footer", span = { GridItemSpan(maxLineSpan) }, contentType = "footer") {
                        FooterBox(footer = footer, onRetryLoadMore = onRetryLoadMore, onReload = onReload)
                    }
                }
            }
        }
    }
}

/** What the footer below the last album shows. */
private enum class AlbumsFooter {
    /** The next page failed: "Riprova". */
    LOAD_MORE_FAILED,

    /** More pages exist: a spinner. */
    LOADING_MORE,

    /** The end of a random selection: "Ricarica". */
    RELOAD,
}

/** A full-width, centered footer below the last album. */
@Composable
private fun FooterBox(footer: AlbumsFooter, onRetryLoadMore: () -> Unit, onReload: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        when (footer) {
            AlbumsFooter.LOAD_MORE_FAILED -> LoadMoreError(onRetry = onRetryLoadMore)
            AlbumsFooter.LOADING_MORE -> FooterSpinner()
            AlbumsFooter.RELOAD -> ReloadButton(onClick = onReload)
        }
    }
}

@Composable
private fun FooterSpinner() {
    val description = stringResource(R.string.ui_loading)
    CircularProgressIndicator(
        modifier = Modifier
            .padding(vertical = 8.dp)
            .size(28.dp)
            .semantics { contentDescription = description },
        strokeWidth = 3.dp,
    )
}

@Composable
private fun LoadMoreError(onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.library_load_more_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.ui_retry))
        }
    }
}

@Composable
private fun ReloadButton(onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.library_reload))
    }
}

/** Top bar action opening the list of [options]; the [selected] one is highlighted and checked. */
@Composable
private fun SortMenu(
    selected: AlbumListType?,
    options: List<AlbumListType>,
    onSelect: (AlbumListType) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.Sort,
                contentDescription = stringResource(R.string.library_sort),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Text(
                text = stringResource(R.string.library_sort_by),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            val accent = MaterialTheme.colorScheme.primary
            options.forEach { type ->
                val isSelected = type == selected
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(type.labelRes),
                            color = if (isSelected) accent else Color.Unspecified,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(type)
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = type.icon,
                            contentDescription = null,
                            tint = if (isSelected) accent else LocalContentColor.current,
                        )
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = stringResource(R.string.library_sort_selected),
                                tint = accent,
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/**
 * Empty grid: a message matching the order (no favourites, nothing played yet...), the "add a server" hint
 * for an empty on-device library, or a generic message for an empty server.
 */
@Composable
private fun AlbumsEmptyState(
    sort: AlbumListType?,
    sourceKind: SourceKind,
    nav: AppNavigator,
    onReload: () -> Unit,
) {
    val reload = stringResource(R.string.library_refresh)
    when (sort) {
        AlbumListType.STARRED -> EmptyState(
            icon = Icons.Rounded.FavoriteBorder,
            title = stringResource(R.string.library_albums_starred_empty_title),
            message = stringResource(R.string.library_albums_starred_empty_message),
            actionLabel = reload,
            onAction = onReload,
        )
        AlbumListType.RECENT -> EmptyState(
            icon = Icons.Rounded.History,
            title = stringResource(R.string.library_albums_recent_empty_title),
            message = stringResource(R.string.library_albums_recent_empty_message),
            actionLabel = reload,
            onAction = onReload,
        )
        AlbumListType.FREQUENT -> EmptyState(
            icon = Icons.AutoMirrored.Rounded.TrendingUp,
            title = stringResource(R.string.library_albums_frequent_empty_title),
            message = stringResource(R.string.library_albums_frequent_empty_message),
            actionLabel = reload,
            onAction = onReload,
        )
        else -> if (sourceKind == SourceKind.LOCAL) {
            LocalLibraryEmpty(nav = nav)
        } else {
            EmptyState(
                icon = Icons.Rounded.Album,
                title = stringResource(R.string.library_albums_empty_title),
                message = stringResource(R.string.library_albums_empty_message),
                actionLabel = reload,
                onAction = onReload,
            )
        }
    }
}

/** Italian label of an album order, as shown in the sort menu and under the title. */
@get:StringRes
private val AlbumListType.labelRes: Int
    get() = when (this) {
        AlbumListType.ALPHABETICAL_BY_NAME -> R.string.library_sort_alphabetical_by_name
        AlbumListType.ALPHABETICAL_BY_ARTIST -> R.string.library_sort_alphabetical_by_artist
        AlbumListType.NEWEST -> R.string.library_sort_newest
        AlbumListType.RECENT -> R.string.library_sort_recent
        AlbumListType.FREQUENT -> R.string.library_sort_frequent
        AlbumListType.STARRED -> R.string.library_sort_starred
        AlbumListType.RANDOM -> R.string.library_sort_random
    }

/** Icon of an album order in the sort menu. */
private val AlbumListType.icon: ImageVector
    get() = when (this) {
        AlbumListType.ALPHABETICAL_BY_NAME -> Icons.Rounded.SortByAlpha
        AlbumListType.ALPHABETICAL_BY_ARTIST -> Icons.Rounded.Person
        AlbumListType.NEWEST -> Icons.Rounded.NewReleases
        AlbumListType.RECENT -> Icons.Rounded.History
        AlbumListType.FREQUENT -> Icons.AutoMirrored.Rounded.TrendingUp
        AlbumListType.STARRED -> Icons.Rounded.FavoriteBorder
        AlbumListType.RANDOM -> Icons.Rounded.Shuffle
    }
