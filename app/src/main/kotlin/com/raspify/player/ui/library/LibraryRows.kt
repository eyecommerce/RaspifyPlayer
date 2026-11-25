package com.raspify.player.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raspify.player.R
import com.raspify.player.core.model.Album
import com.raspify.player.data.prefs.AlbumGridSize
import com.raspify.player.data.prefs.LibraryViewMode
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.ui.components.CoverArt
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.coverUri
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.showMessage
import com.raspify.player.ui.util.songCountText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Cover size of the compact library rows. */
private val RowCoverSize = 56.dp

/** The adaptive grid columns of the album and playlist grids for the user's grid size. */
internal fun coverGridCells(size: AlbumGridSize): GridCells = GridCells.Adaptive(minSize = coverGridMinCellWidth(size))

/** Minimum cell width of the cover grids for the user's grid size (see [coverGridMinCellWidthDp]). */
internal fun coverGridMinCellWidth(size: AlbumGridSize): Dp = coverGridMinCellWidthDp(size).dp

/**
 * Compact, full-width album row of the list view: a small rounded cover, the title, and below it the artist and the
 * year (or the number of songs when the year is unknown).
 *
 * @param album the album.
 * @param onClick called on tap (usually `nav.openAlbum(album.sourceId, album.id)`).
 * @param modifier extra modifiers.
 * @param showArtist false on an artist's own page, where the artist would repeat on every row.
 */
@Composable
internal fun AlbumListRow(
    album: Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showArtist: Boolean = true,
) {
    val coverUri = remember(album.sourceId, album.coverArtId) { album.coverUri() }
    val detail = when (val info = albumRowDetail(album.year, album.songCount)) {
        is AlbumRowDetail.Year -> info.year.toString()
        is AlbumRowDetail.Songs -> songCountText(info.count)
        AlbumRowDetail.None -> null
    }
    val artist = if (showArtist) album.artist ?: stringResource(R.string.ui_unknown_artist) else null
    val secondLine = joinMeta(artist, detail)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(
            uri = coverUri,
            modifier = Modifier.size(RowCoverSize),
            shape = MaterialTheme.shapes.small,
            placeholderIcon = Icons.Rounded.Album,
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (secondLine.isNotEmpty()) {
                Text(
                    text = secondLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Top-bar action switching a library list between the cover grid and the compact list. It shows the mode it switches
 * to and announces it ("Mostra come elenco" / "Mostra come griglia").
 *
 * @param mode the mode shown now.
 * @param onToggle called with the other mode.
 */
@Composable
internal fun ViewModeToggle(mode: LibraryViewMode, onToggle: (LibraryViewMode) -> Unit) {
    val next = if (mode == LibraryViewMode.GRID) LibraryViewMode.LIST else LibraryViewMode.GRID
    IconButton(onClick = { onToggle(next) }) {
        Icon(
            imageVector = if (next == LibraryViewMode.LIST) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
            contentDescription = stringResource(
                if (next == LibraryViewMode.LIST) R.string.library_view_list else R.string.library_view_grid,
            ),
        )
    }
}

/**
 * The "Solo scaricati" filter chip of the Albums tab (server sources only).
 *
 * @param selected the filter is on.
 * @param onSelectedChange called with the new value.
 */
@Composable
internal fun DownloadedFilterChip(selected: Boolean, onSelectedChange: (Boolean) -> Unit) {
    FilterChip(
        selected = selected,
        onClick = { onSelectedChange(!selected) },
        label = { Text(stringResource(R.string.library_filter_downloaded), maxLines = 1) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.DownloadDone,
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
        },
    )
}

/**
 * Saves a library display preference (view mode) from a screen: the write runs in the app scope, so it completes even
 * if the screen goes away, and a failure shows "Impossibile salvare l'impostazione" instead of crashing.
 */
@Composable
internal fun rememberLibrarySettingsWriter(): ((suspend (SettingsRepository) -> Unit) -> Unit) {
    val container = LocalAppContainer.current
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val uiScope = rememberCoroutineScope()
    return remember(container, snackbar, resources, uiScope) {
        { write ->
            container.appScope.launch {
                try {
                    write(container.settings)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val message = resources.getString(R.string.settings_error_save)
                    withContext(Dispatchers.Main) { snackbar.showMessage(uiScope, message) }
                }
            }
        }
    }
}
