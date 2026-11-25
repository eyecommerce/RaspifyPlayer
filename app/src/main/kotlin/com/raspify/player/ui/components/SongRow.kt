package com.raspify.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileDownloadOff
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.core.model.Song
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.data.downloads.DownloadsRepository
import com.raspify.player.ui.downloads.DownloadIndicator
import com.raspify.player.ui.downloads.downloadStartMessage
import com.raspify.player.ui.downloads.isDownloadable
import com.raspify.player.ui.downloads.rememberDownloadStarter
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.coverUri
import com.raspify.player.ui.util.formatTrackTime
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.showMessage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The entries of a song's overflow menu. Every null action is simply not shown, so screens can drop an
 * entry with `copy(...)`, e.g. `actions(song).copy(onGoToAlbum = null)` inside that album's own page.
 * Build the standard set with [rememberSongMenuActions].
 *
 * @property onPlayNext "Riproduci dopo".
 * @property onAddToQueue "Aggiungi alla coda".
 * @property onGoToAlbum "Vai all'album".
 * @property onGoToArtist "Vai all'artista".
 * @property extraItems screen-specific entries appended at the end (e.g. "Rimuovi dalla coda").
 * @property download "Scarica" / "Annulla download" / "Rimuovi download", chosen from the song's download state when
 *   the menu opens; null for songs that cannot be downloaded (local files).
 */
@Immutable
data class SongMenuActions(
    val onPlayNext: (() -> Unit)? = null,
    val onAddToQueue: (() -> Unit)? = null,
    val onGoToAlbum: (() -> Unit)? = null,
    val onGoToArtist: (() -> Unit)? = null,
    val extraItems: List<SongMenuItem> = emptyList(),
    val download: SongDownloadActions? = null,
) {
    /** True when there is nothing to show (the overflow button is then hidden). */
    val isEmpty: Boolean
        get() = onPlayNext == null && onAddToQueue == null && onGoToAlbum == null && onGoToArtist == null &&
            extraItems.isEmpty() && download == null
}

/**
 * The download entries of a server song's menu. Which one shows depends on the song's state in
 * `AppContainer.downloads` when the menu opens: "Scarica" (not downloaded or failed), "Annulla download" (queued or
 * downloading) or "Rimuovi download" (downloaded).
 *
 * @property sourceId the song's source.
 * @property songId the song.
 * @property onDownload queues the download.
 * @property onRemove cancels or removes the download.
 */
@Immutable
data class SongDownloadActions(
    val sourceId: String,
    val songId: String,
    val onDownload: () -> Unit,
    val onRemove: () -> Unit,
)

/**
 * A custom overflow menu entry.
 *
 * @property label Italian label.
 * @property icon optional leading icon.
 * @property onClick action; the menu closes before it runs.
 */
@Immutable
data class SongMenuItem(
    val label: String,
    val icon: ImageVector? = null,
    val onClick: () -> Unit,
)

/**
 * Returns a factory of the standard song menu: "Riproduci dopo" ([com.raspify.player.playback.PlayerConnection.playNext]),
 * "Aggiungi alla coda" ([com.raspify.player.playback.PlayerConnection.addToQueue]), both confirmed with a short
 * snackbar, plus "Vai all'album" / "Vai all'artista" when the song has an album/artist id, and for server songs the
 * download entries ([SongDownloadActions]; the first download may ask for the notification permission, see
 * [rememberDownloadStarter]).
 *
 * Usage in a list: `val menu = rememberSongMenuActions(nav)` then `SongRow(song, ..., actions = menu(song))`.
 *
 * @param nav the navigator used for the "go to" entries.
 */
@Composable
fun rememberSongMenuActions(nav: AppNavigator): (Song) -> SongMenuActions {
    val player = LocalAppContainer.current.player
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val downloads = LocalAppContainer.current.downloads
    val starter = rememberDownloadStarter()
    return remember(nav, player, snackbar, resources, scope, downloads, starter) {
        { song: Song ->
            SongMenuActions(
                onPlayNext = {
                    player.playNext(listOf(song))
                    snackbar.showMessage(scope, resources.getString(R.string.ui_snack_play_next, song.title))
                },
                onAddToQueue = {
                    player.addToQueue(listOf(song))
                    snackbar.showMessage(scope, resources.getString(R.string.ui_snack_added_to_queue, song.title))
                },
                onGoToAlbum = song.albumId?.let { albumId -> { nav.openAlbum(song.sourceId, albumId) } },
                onGoToArtist = song.artistId?.let { artistId -> { nav.openArtist(song.sourceId, artistId) } },
                download = if (isDownloadable(song)) {
                    SongDownloadActions(
                        sourceId = song.sourceId,
                        songId = song.id,
                        onDownload = {
                            val result = starter.download(listOf(song))
                            downloadStartMessage(resources, result, count = 1, songTitle = song.title)
                                ?.let { snackbar.showMessage(scope, it) }
                        },
                        onRemove = {
                            downloads.remove(listOf(song))
                            snackbar.showMessage(
                                scope,
                                resources.getString(R.string.downloads_snack_song_removed, song.title),
                            )
                        },
                    )
                } else {
                    null
                },
            )
        }
    }
}

/**
 * A song list row: cover (or track number), title, artist line, duration and an overflow menu.
 *
 * @param song the song to show.
 * @param onClick tap on the row, normally "play this list starting here".
 * @param modifier extra modifiers.
 * @param showCover show the 48dp cover on the left. Use false inside an album, together with [trackNumber].
 * @param trackNumber number shown instead of the cover when [showCover] is false (e.g. `song.track`).
 * @param isCurrent this song is the one loaded in the player: title in the accent color and a
 *   [PlayingIndicator] over the cover / in place of the track number.
 * @param isPlaying whether playback is running (animates the indicator); only used when [isCurrent].
 * @param actions overflow menu entries, or null for no menu (see [rememberSongMenuActions]).
 */
@Composable
fun SongRow(
    song: Song,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showCover: Boolean = true,
    trackNumber: Int? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    actions: SongMenuActions? = null,
) {
    val colors = MaterialTheme.colorScheme
    val menuActions = actions?.takeUnless { it.isEmpty }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = if (menuActions != null) 4.dp else 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCover) {
            SongCover(song = song, isCurrent = isCurrent, isPlaying = isPlaying)
            Spacer(Modifier.width(14.dp))
        } else if (trackNumber != null || isCurrent) {
            Box(modifier = Modifier.width(32.dp), contentAlignment = Alignment.Center) {
                if (isCurrent) {
                    PlayingIndicator(isPlaying = isPlaying)
                } else {
                    Text(
                        text = trackNumber?.toString().orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = if (isCurrent) colors.primary else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val supporting = if (showCover) joinMeta(song.artist, song.album) else song.artist.orEmpty()
            if (supporting.isNotEmpty()) {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (isDownloadable(song)) {
            // Takes no space unless the song is downloaded or downloading.
            DownloadIndicator(
                sourceId = song.sourceId,
                songId = song.id,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        if (song.durationMs > 0L) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = formatTrackTime(song.durationMs),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (menuActions != null) {
            SongMenuButton(actions = menuActions)
        }
    }
}

/** 48dp cover with a dark veil and the playing indicator on top when this is the current song. */
@Composable
private fun SongCover(song: Song, isCurrent: Boolean, isPlaying: Boolean) {
    val coverUri = remember(song.sourceId, song.coverArtId) { song.coverUri() }
    val shape = MaterialTheme.shapes.small
    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        CoverArt(
            uri = coverUri,
            modifier = Modifier.matchParentSize(),
            shape = shape,
            placeholderIcon = Icons.Rounded.MusicNote,
        )
        if (isCurrent) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(shape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                PlayingIndicator(isPlaying = isPlaying, modifier = Modifier.size(18.dp), color = Color.White)
            }
        }
    }
}

/**
 * The "⋮" button that opens the song menu described by [actions]. Used by [SongRow]; reusable wherever a
 * song needs the same menu (e.g. Now Playing).
 *
 * @param actions the entries to show.
 * @param modifier extra modifiers.
 */
@Composable
fun SongMenuButton(
    actions: SongMenuActions,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.ui_more_options),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val close = { expanded = false }
            actions.onPlayNext?.let { action ->
                MenuEntry(stringResource(R.string.ui_menu_play_next), Icons.Rounded.QueuePlayNext) { close(); action() }
            }
            actions.onAddToQueue?.let { action ->
                MenuEntry(stringResource(R.string.ui_menu_add_to_queue), Icons.AutoMirrored.Rounded.PlaylistAdd) { close(); action() }
            }
            actions.onGoToAlbum?.let { action ->
                MenuEntry(stringResource(R.string.ui_menu_go_to_album), Icons.Rounded.Album) { close(); action() }
            }
            actions.onGoToArtist?.let { action ->
                MenuEntry(stringResource(R.string.ui_menu_go_to_artist), Icons.Rounded.Person) { close(); action() }
            }
            actions.download?.let { download ->
                DownloadMenuEntry(download = download, close = close)
            }
            actions.extraItems.forEach { item ->
                MenuEntry(item.label, item.icon) { close(); item.onClick() }
            }
        }
    }
}

/** "Scarica", "Annulla download" or "Rimuovi download", following the song's current download state. */
@Composable
private fun DownloadMenuEntry(download: SongDownloadActions, close: () -> Unit) {
    val downloads = LocalAppContainer.current.downloads
    val key = DownloadsRepository.keyOf(download.sourceId, download.songId)
    val stateFlow = remember(downloads, key) {
        downloads.downloads.map { map -> map[key]?.state }.distinctUntilChanged()
    }
    val initial = remember(downloads, key) { downloads.downloads.value[key]?.state }
    val state by stateFlow.collectAsStateWithLifecycle(initialValue = initial)
    when (state) {
        null, DownloadState.FAILED ->
            MenuEntry(stringResource(R.string.downloads_menu_download), Icons.Rounded.Download) {
                close()
                download.onDownload()
            }
        DownloadState.QUEUED, DownloadState.DOWNLOADING ->
            MenuEntry(stringResource(R.string.downloads_menu_cancel), Icons.Rounded.FileDownloadOff) {
                close()
                download.onRemove()
            }
        DownloadState.COMPLETED ->
            MenuEntry(stringResource(R.string.downloads_menu_remove), Icons.Rounded.DeleteOutline) {
                close()
                download.onRemove()
            }
    }
}

@Composable
private fun MenuEntry(label: String, icon: ImageVector?, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        leadingIcon = if (icon != null) {
            { Icon(imageVector = icon, contentDescription = null) }
        } else {
            null
        },
    )
}
