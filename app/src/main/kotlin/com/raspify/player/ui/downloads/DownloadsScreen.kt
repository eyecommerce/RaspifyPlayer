package com.raspify.player.ui.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.data.downloads.DownloadedSong
import com.raspify.player.data.downloads.DownloadsRepository
import com.raspify.player.ui.components.CoverArt
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.coverUri
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.screenContentPadding
import com.raspify.player.ui.util.showMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

private const val KEY_SUMMARY = "summary"
private const val KEY_ACTIVE = "header_active"
private const val KEY_WAITING = "waiting"
private const val KEY_FAILED = "header_failed"
private const val KEY_COMPLETED = "header_completed"
private const val CONTENT_HEADER = "header"
private const val CONTENT_ROW = "row"

/**
 * The downloads screen (`Routes.DOWNLOADS`), reached from Settings → "Download e offline": a summary
 * (songs downloaded, space used), then the downloads in progress with their progress, the failed ones (with "Riprova")
 * and the downloaded songs, most recent first. Each row can be removed (or its download cancelled); "Rimuovi tutti" in
 * the top bar removes everything after a confirmation. Tapping a downloaded song plays the downloaded songs from there.
 * An Italian empty state shows when there is nothing.
 *
 * The lists are derived off the main thread, so thousands of downloads and the progress ticks never block the UI.
 *
 * @param nav app navigation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val downloads = container.downloads
    val player = container.player
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    val overviewFlow = remember(downloads) {
        downloads.downloads.map(::downloadsOverview).distinctUntilChanged().flowOn(Dispatchers.Default)
    }
    val overview by overviewFlow.collectAsStateWithLifecycle(initialValue = null)
    val loaded by downloads.isLoaded.collectAsStateWithLifecycle()
    val usage by downloads.usage.collectAsStateWithLifecycle()
    val notMet by downloads.notMetRequirements.collectAsStateWithLifecycle()
    val online by container.network.isOnline.collectAsStateWithLifecycle()
    val metered by container.network.isMetered.collectAsStateWithLifecycle()
    val savedSettings by container.settingsState.collectAsStateWithLifecycle()
    val waitReason = downloadWaitReason(notMet, online, metered, savedSettings?.downloadWifiOnly ?: true)
    var confirmRemoveAll by rememberSaveable { mutableStateOf(false) }

    val current = overview
    val hasAny = current != null && !current.isEmpty

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.downloads_title)) },
                navigationIcon = {
                    IconButton(onClick = nav::back) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.downloads_back),
                        )
                    }
                },
                actions = {
                    if (hasAny) {
                        IconButton(onClick = { confirmRemoveAll = true }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = stringResource(R.string.downloads_remove_all),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        // The bottom inset is part of screenContentPadding(); the sides (landscape with 3-button navigation, cutouts)
        // are applied here, so the trailing buttons never sit under the navigation bar.
        val contentModifier = Modifier
            .padding(padding)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        if (current == null || (!loaded && current.isEmpty)) {
            LoadingState(modifier = contentModifier)
        } else if (current.isEmpty) {
            EmptyState(
                icon = Icons.Rounded.Download,
                title = stringResource(R.string.downloads_empty_title),
                message = stringResource(R.string.downloads_empty_message),
                modifier = contentModifier,
            )
        } else {
            DownloadsList(
                overview = current,
                downloadsBytes = maxOf(usage.downloadsBytes, current.completedBytes),
                waitReason = waitReason,
                modifier = contentModifier,
                onPlay = { entry ->
                    val songs = current.completed.map { it.song }
                    val index = current.completed.indexOf(entry).coerceAtLeast(0)
                    player.playSongs(songs, index)
                },
                onRetry = { entry -> downloads.download(listOf(entry.song)) },
                onRemove = { entry ->
                    downloads.remove(listOf(entry.song))
                    if (entry.state == DownloadState.COMPLETED) {
                        snackbar.showMessage(
                            scope,
                            resources.getString(R.string.downloads_snack_song_removed, entry.song.title),
                        )
                    }
                },
            )
        }
    }

    if (confirmRemoveAll) {
        DownloadConfirmDialog(
            title = stringResource(R.string.downloads_remove_all_title),
            message = stringResource(R.string.downloads_remove_all_message),
            confirmLabel = stringResource(R.string.downloads_confirm_remove),
            dismissLabel = stringResource(R.string.downloads_dismiss),
            icon = Icons.Rounded.DeleteSweep,
            onConfirm = {
                confirmRemoveAll = false
                downloads.removeAll()
                snackbar.showMessage(scope, resources.getString(R.string.downloads_snack_all_removed))
            },
            onDismiss = { confirmRemoveAll = false },
        )
    }
}

@Composable
private fun DownloadsList(
    overview: DownloadsOverview,
    downloadsBytes: Long,
    waitReason: DownloadWaitReason,
    modifier: Modifier,
    onPlay: (DownloadedSong) -> Unit,
    onRetry: (DownloadedSong) -> Unit,
    onRemove: (DownloadedSong) -> Unit,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = screenContentPadding(),
    ) {
        item(key = KEY_SUMMARY, contentType = KEY_SUMMARY) {
            DownloadsSummaryCard(songCount = overview.completed.size, bytes = downloadsBytes)
        }
        val waiting = waitReason != DownloadWaitReason.NONE &&
            overview.active.any { it.state == DownloadState.QUEUED }
        if (waiting) {
            item(key = KEY_WAITING, contentType = KEY_WAITING) {
                DownloadsWaitingNotice(reason = waitReason)
            }
        }
        if (overview.active.isNotEmpty()) {
            item(key = KEY_ACTIVE, contentType = CONTENT_HEADER) {
                SectionTitle(stringResource(R.string.downloads_section_active))
            }
            items(items = overview.active, key = ::rowKey, contentType = { CONTENT_ROW }) { entry ->
                DownloadRow(entry = entry, onClick = null, onRetry = null, onRemove = { onRemove(entry) })
            }
        }
        if (overview.failed.isNotEmpty()) {
            item(key = KEY_FAILED, contentType = CONTENT_HEADER) {
                SectionTitle(stringResource(R.string.downloads_section_failed))
            }
            items(items = overview.failed, key = ::rowKey, contentType = { CONTENT_ROW }) { entry ->
                DownloadRow(
                    entry = entry,
                    onClick = null,
                    onRetry = { onRetry(entry) },
                    onRemove = { onRemove(entry) },
                )
            }
        }
        if (overview.completed.isNotEmpty()) {
            item(key = KEY_COMPLETED, contentType = CONTENT_HEADER) {
                SectionTitle(stringResource(R.string.downloads_section_completed))
            }
            items(items = overview.completed, key = ::rowKey, contentType = { CONTENT_ROW }) { entry ->
                DownloadRow(
                    entry = entry,
                    onClick = { onPlay(entry) },
                    onRetry = null,
                    onRemove = { onRemove(entry) },
                )
            }
        }
    }
}

/** Lazy list key of a download row: the download id, unique in the repository's map. */
private fun rowKey(entry: DownloadedSong): String = DownloadsRepository.keyOf(entry.song.sourceId, entry.song.id)

/** "12 brani scaricati" and "1,2 GB occupati su questo dispositivo", on a rounded card. */
@Composable
private fun DownloadsSummaryCard(songCount: Int, bytes: Long) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(
                text = pluralStringResource(R.plurals.downloads_summary_songs, songCount, songCount),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.downloads_summary_space, formatBytes(bytes)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** Why the queued downloads do not start ([DownloadWaitReason]), on a tinted card under the summary. */
@Composable
private fun DownloadsWaitingNotice(reason: DownloadWaitReason) {
    val text = when (reason) {
        DownloadWaitReason.INTERNET -> stringResource(R.string.downloads_wait_internet)
        DownloadWaitReason.WIFI -> stringResource(R.string.downloads_wait_wifi)
        DownloadWaitReason.NETWORK -> stringResource(R.string.downloads_wait_network)
        DownloadWaitReason.NONE -> return
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(imageVector = Icons.Rounded.CloudOff, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp)
            .semantics { heading() },
    )
}

/**
 * One download: cover, title, "artista • album" (or the progress / failure), a progress bar while downloading, and
 * the retry and remove buttons.
 */
@Composable
private fun DownloadRow(
    entry: DownloadedSong,
    onClick: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    val song = entry.song
    val colors = MaterialTheme.colorScheme
    val coverUri = remember(song.sourceId, song.coverArtId) { song.coverUri() }
    val clickModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(clickModifier)
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(
            uri = coverUri,
            modifier = Modifier.size(48.dp),
            shape = MaterialTheme.shapes.small,
            placeholderIcon = Icons.Rounded.MusicNote,
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val (status, statusIsError) = rowStatus(entry)
            val supporting = when {
                status != null -> status
                else -> joinMeta(song.artist, song.album, formatBytes(entry.bytes).takeIf { entry.bytes > 0L })
            }
            if (supporting.isNotEmpty()) {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (statusIsError) colors.error else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (entry.state == DownloadState.DOWNLOADING || entry.state == DownloadState.QUEUED) {
                val progress = if (entry.state == DownloadState.DOWNLOADING) quantizedProgress(entry.progress) else null
                val barModifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, end = 8.dp)
                if (progress != null) {
                    LinearProgressIndicator(progress = { progress }, modifier = barModifier)
                } else {
                    LinearProgressIndicator(modifier = barModifier)
                }
            }
        }
        if (onRetry != null) {
            IconButton(onClick = onRetry) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.downloads_retry, song.title),
                )
            }
        }
        val inProgress = entry.state == DownloadState.DOWNLOADING || entry.state == DownloadState.QUEUED
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = if (inProgress) Icons.Rounded.Close else Icons.Rounded.DeleteOutline,
                contentDescription = stringResource(
                    if (inProgress) R.string.downloads_cancel_one else R.string.downloads_remove_one,
                    song.title,
                ),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

/** The status line of a row that is not simply downloaded, and whether it is an error; (null, false) otherwise. */
@Composable
private fun rowStatus(entry: DownloadedSong): Pair<String?, Boolean> = when (entry.state) {
    DownloadState.COMPLETED -> null to false
    DownloadState.FAILED -> stringResource(R.string.downloads_state_failed) to true
    DownloadState.QUEUED -> stringResource(R.string.downloads_state_queued) to false
    DownloadState.DOWNLOADING -> {
        val progress = quantizedProgress(entry.progress)
        val text = when {
            progress != null -> stringResource(R.string.downloads_state_progress, (progress * 100f).roundToInt())
            entry.bytes > 0L -> stringResource(R.string.downloads_state_progress_bytes, formatBytes(entry.bytes))
            else -> stringResource(R.string.downloads_state_starting)
        }
        text to false
    }
}
