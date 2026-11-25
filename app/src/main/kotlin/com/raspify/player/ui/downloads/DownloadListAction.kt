package com.raspify.player.ui.downloads

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.core.model.Song
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.showMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Which confirmation of [DownloadListAction] is open. */
private enum class ListDialog { NONE, STOP, REMOVE }

/**
 * The "Scarica" action of album and playlist pages, for `DetailHeader(extraActions = { ... })`. It cycles with the
 * state of [songs]' downloads:
 *  - nothing (or only part) downloaded: a download icon; a tap downloads the missing songs (failed ones again);
 *  - something queued or downloading: a progress ring over the whole list; a tap offers to stop (completed songs stay);
 *  - everything downloaded: a "downloaded" icon in the accent color; a tap offers to remove the downloads.
 *
 * Shows nothing when [songs] has no server song (local albums, empty lists): callers may still check
 * [hasDownloadableSongs] to pass no slot at all.
 *
 * @param songs the page's songs (local ones are ignored, duplicates counted once).
 * @param modifier extra modifiers.
 */
@Composable
fun DownloadListAction(songs: List<Song>, modifier: Modifier = Modifier) {
    val downloads = LocalAppContainer.current.downloads
    val starter = rememberDownloadStarter()
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    val summaryFlow = remember(downloads, songs) {
        downloads.downloads
            .map { map -> summarizeListDownloads(songs, map) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
    }
    val initial = remember(downloads, songs) { summarizeListDownloads(songs, downloads.downloads.value) }
    val summary by summaryFlow.collectAsStateWithLifecycle(initialValue = initial)
    var dialog by rememberSaveable { mutableStateOf(ListDialog.NONE) }

    if (summary.total == 0) return

    when (summary.status) {
        ListDownloadStatus.NONE, ListDownloadStatus.PARTIAL -> {
            val partial = summary.status == ListDownloadStatus.PARTIAL
            val description = if (partial) {
                stringResource(R.string.downloads_action_download_rest, summary.completed, summary.total)
            } else {
                stringResource(R.string.downloads_action_download)
            }
            IconButton(
                modifier = modifier,
                onClick = {
                    val missing = songsInStates(songs, downloads.downloads.value, STATES_TO_DOWNLOAD)
                    val result = starter.download(missing)
                    downloadStartMessage(resources, result, missing.size)?.let { snackbar.showMessage(scope, it) }
                },
            ) {
                Icon(
                    imageVector = if (partial) Icons.Rounded.DownloadForOffline else Icons.Rounded.Download,
                    contentDescription = description,
                    tint = if (partial) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        ListDownloadStatus.DOWNLOADING -> {
            val done = summary.completed
            IconButton(modifier = modifier, onClick = { dialog = ListDialog.STOP }) {
                ListProgressRing(
                    progress = summary.progress,
                    description = stringResource(R.string.downloads_action_progress, done, summary.total),
                )
            }
        }
        ListDownloadStatus.COMPLETE -> {
            IconButton(modifier = modifier, onClick = { dialog = ListDialog.REMOVE }) {
                Icon(
                    imageVector = Icons.Rounded.DownloadDone,
                    contentDescription = stringResource(R.string.downloads_action_remove),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    when (dialog) {
        ListDialog.NONE -> Unit
        ListDialog.STOP -> DownloadConfirmDialog(
            title = stringResource(R.string.downloads_cancel_title),
            message = stringResource(R.string.downloads_cancel_message),
            confirmLabel = stringResource(R.string.downloads_confirm_stop),
            dismissLabel = stringResource(R.string.downloads_dismiss_continue),
            icon = Icons.Rounded.Download,
            onConfirm = {
                dialog = ListDialog.NONE
                val running = songsInStates(songs, downloads.downloads.value, STATES_IN_PROGRESS)
                if (running.isNotEmpty()) {
                    downloads.remove(running)
                    snackbar.showMessage(scope, resources.getString(R.string.downloads_snack_stopped))
                }
            },
            onDismiss = { dialog = ListDialog.NONE },
        )
        ListDialog.REMOVE -> DownloadConfirmDialog(
            title = stringResource(R.string.downloads_remove_list_title),
            message = pluralStringResource(
                R.plurals.downloads_remove_list_message,
                summary.completed,
                summary.completed,
            ),
            confirmLabel = stringResource(R.string.downloads_confirm_remove),
            dismissLabel = stringResource(R.string.downloads_dismiss),
            onConfirm = {
                dialog = ListDialog.NONE
                val stored = songsInStates(
                    songs,
                    downloads.downloads.value,
                    setOf<DownloadState?>(DownloadState.COMPLETED, DownloadState.FAILED) + STATES_IN_PROGRESS,
                )
                if (stored.isNotEmpty()) {
                    downloads.remove(stored)
                    snackbar.showMessage(scope, resources.getString(R.string.downloads_snack_removed))
                }
            },
            onDismiss = { dialog = ListDialog.NONE },
        )
    }
}

/** True when [songs] holds at least one song that can be downloaded (a server song). */
fun hasDownloadableSongs(songs: List<Song>): Boolean = songs.any(::isDownloadable)

/** The 24dp ring of a list download: determinate with the overall progress, indeterminate while it is unknown. */
@Composable
private fun ListProgressRing(progress: Float?, description: String) {
    Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        val color = MaterialTheme.colorScheme.primary
        val track = MaterialTheme.colorScheme.surfaceContainerHighest
        if (progress == null) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = color,
                strokeWidth = 2.5.dp,
                trackColor = track,
            )
        } else {
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.size(22.dp),
                color = color,
                strokeWidth = 2.5.dp,
                trackColor = track,
            )
        }
        Icon(
            imageVector = Icons.Rounded.Download,
            contentDescription = description,
            tint = color,
            modifier = Modifier.size(12.dp),
        )
    }
}
