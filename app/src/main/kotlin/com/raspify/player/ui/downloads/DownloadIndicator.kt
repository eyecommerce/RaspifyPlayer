package com.raspify.player.ui.downloads

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.data.downloads.DownloadsRepository
import com.raspify.player.ui.navigation.LocalAppContainer
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Size of [DownloadIndicator]. */
private val IndicatorSize = 16.dp

/**
 * The small download state of a song: a check when downloaded, a progress ring while queued or
 * downloading (indeterminate while the progress is unknown, e.g. a transcoded download), nothing otherwise (also for
 * local songs). It reads `AppContainer.downloads.downloads` itself, mapped to this song's entry, so a row recomposes
 * only when its own badge changes, not on every progress tick of other songs. Used in song rows and anywhere a song's
 * download state helps.
 *
 * @param sourceId the song's source.
 * @param songId the song.
 * @param modifier extra modifiers.
 */
@Composable
fun DownloadIndicator(sourceId: String, songId: String, modifier: Modifier = Modifier) {
    if (sourceId == LOCAL_SOURCE_ID) return
    val downloads = LocalAppContainer.current.downloads
    val key = DownloadsRepository.keyOf(sourceId, songId)
    val badgeFlow = remember(downloads, key) {
        downloads.downloads.map { map -> songDownloadBadge(map[key]) }.distinctUntilChanged()
    }
    val initial = remember(downloads, key) { songDownloadBadge(downloads.downloads.value[key]) }
    val badge by badgeFlow.collectAsStateWithLifecycle(initialValue = initial)
    DownloadBadge(badge = badge, modifier = modifier)
}

/**
 * Draws a [SongDownloadBadge]: nothing for [SongDownloadBadge.None], so it takes no space then.
 *
 * @param badge what to show.
 * @param modifier extra modifiers.
 */
@Composable
fun DownloadBadge(badge: SongDownloadBadge, modifier: Modifier = Modifier) {
    when (badge) {
        SongDownloadBadge.None -> Unit
        SongDownloadBadge.Done -> {
            Icon(
                imageVector = Icons.Rounded.DownloadDone,
                contentDescription = stringResource(R.string.downloads_indicator_done),
                tint = MaterialTheme.colorScheme.primary,
                modifier = modifier.size(IndicatorSize),
            )
        }
        is SongDownloadBadge.Active -> {
            val description = stringResource(R.string.downloads_indicator_active)
            Box(
                modifier = modifier
                    .size(IndicatorSize)
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                val progress = badge.progress
                val color = MaterialTheme.colorScheme.primary
                val track = MaterialTheme.colorScheme.surfaceContainerHighest
                if (progress == null) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(IndicatorSize - 2.dp),
                        color = color,
                        strokeWidth = 2.dp,
                        trackColor = track,
                    )
                } else {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(IndicatorSize - 2.dp),
                        color = color,
                        strokeWidth = 2.dp,
                        trackColor = track,
                    )
                }
            }
        }
    }
}
