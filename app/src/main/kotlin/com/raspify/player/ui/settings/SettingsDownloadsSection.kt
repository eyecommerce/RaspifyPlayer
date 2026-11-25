package com.raspify.player.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.STREAM_CACHE_SIZES_MB
import com.raspify.player.ui.downloads.DownloadConfirmDialog
import com.raspify.player.ui.downloads.completedCount
import com.raspify.player.ui.downloads.formatBytes
import com.raspify.player.ui.downloads.formatCacheSizeMb
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.showMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Which dialog of [SettingsDownloadsSection] is open. */
private enum class DownloadsSettingsDialog { NONE, QUALITY, CACHE_SIZE, REMOVE_ALL }

/**
 * Settings → "Download e offline": "Scarica solo con Wi-Fi", "Qualità download" (the streaming
 * choices through [QualityDialog], default Originale), the stream cache size (500 MB / 1 GB / 2 GB / 5 GB), the space
 * used, "Gestisci download" (the Downloads screen, [AppNavigator.openDownloads]), "Svuota cache" and "Rimuovi tutti i
 * download" (after a confirmation).
 *
 * @param settings the current settings.
 * @param onUpdate saves a change, e.g. `onUpdate { it.setDownloadWifiOnly(false) }`.
 * @param nav app navigation.
 */
@Composable
fun SettingsDownloadsSection(settings: AppSettings, onUpdate: SettingsUpdate, nav: AppNavigator) {
    val downloads = LocalAppContainer.current.downloads
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val usage by downloads.usage.collectAsStateWithLifecycle()
    val countFlow = remember(downloads) {
        downloads.downloads.map(::completedCount).distinctUntilChanged().flowOn(Dispatchers.Default)
    }
    val completed by countFlow.collectAsStateWithLifecycle(initialValue = 0)
    var dialog by rememberSaveable { mutableStateOf(DownloadsSettingsDialog.NONE) }
    // Anything in the index (also queued or failed) or anything on disk can be removed.
    val anyFlow = remember(downloads) { downloads.downloads.map { it.isNotEmpty() }.distinctUntilChanged() }
    val initialAny = remember(downloads) { downloads.downloads.value.isNotEmpty() }
    val anyDownload by anyFlow.collectAsStateWithLifecycle(initialValue = initialAny)
    val hasDownloads = anyDownload || completed > 0 || usage.downloadsBytes > 0L

    SettingsSection(
        title = stringResource(R.string.downloads_settings_section),
        footer = stringResource(R.string.downloads_settings_footer),
    ) {
        SettingsRow(
            title = stringResource(R.string.downloads_settings_manage),
            icon = Icons.Rounded.DownloadForOffline,
            subtitle = if (completed > 0) {
                pluralStringResource(R.plurals.downloads_summary_songs, completed, completed)
            } else {
                stringResource(R.string.downloads_settings_manage_empty)
            },
            onClick = nav::openDownloads,
            trailing = { DownloadsChevron() },
        )
        SettingsSwitchRow(
            title = stringResource(R.string.downloads_settings_wifi_only),
            subtitle = stringResource(R.string.downloads_settings_wifi_only_summary),
            icon = Icons.Rounded.Wifi,
            checked = settings.downloadWifiOnly,
            onCheckedChange = { enabled -> onUpdate { it.setDownloadWifiOnly(enabled) } },
        )
        SettingsRow(
            title = stringResource(R.string.downloads_settings_quality),
            icon = Icons.Rounded.HighQuality,
            subtitle = qualityLabel(settings.downloadQuality),
            onClick = { dialog = DownloadsSettingsDialog.QUALITY },
            trailing = { DownloadsChevron() },
        )
        SettingsRow(
            title = stringResource(R.string.downloads_settings_cache_size),
            icon = Icons.Rounded.SdStorage,
            subtitle = formatCacheSizeMb(settings.streamCacheMb),
            onClick = { dialog = DownloadsSettingsDialog.CACHE_SIZE },
            trailing = { DownloadsChevron() },
        )
        SettingsRow(
            title = stringResource(R.string.downloads_settings_usage),
            icon = Icons.Rounded.Storage,
            subtitle = stringResource(
                R.string.downloads_settings_usage_value,
                formatBytes(usage.downloadsBytes),
                formatBytes(usage.streamCacheBytes),
            ),
        )
        SettingsRow(
            title = stringResource(R.string.downloads_settings_clear_cache),
            icon = Icons.Rounded.CleaningServices,
            subtitle = stringResource(R.string.downloads_settings_clear_cache_summary),
            onClick = {
                downloads.clearStreamCache()
                snackbar.showMessage(scope, resources.getString(R.string.downloads_snack_cache_cleared))
            },
        )
        SettingsRow(
            title = stringResource(R.string.downloads_settings_remove_all),
            icon = Icons.Rounded.DeleteSweep,
            iconTint = MaterialTheme.colorScheme.error,
            subtitle = stringResource(R.string.downloads_settings_remove_all_summary),
            enabled = hasDownloads,
            onClick = if (hasDownloads) ({ dialog = DownloadsSettingsDialog.REMOVE_ALL }) else null,
        )
    }

    when (dialog) {
        DownloadsSettingsDialog.NONE -> Unit
        DownloadsSettingsDialog.QUALITY -> QualityDialog(
            title = stringResource(R.string.downloads_settings_quality),
            current = settings.downloadQuality,
            onSelect = { quality ->
                dialog = DownloadsSettingsDialog.NONE
                onUpdate { it.setDownloadQuality(quality) }
            },
            onDismiss = { dialog = DownloadsSettingsDialog.NONE },
        )
        DownloadsSettingsDialog.CACHE_SIZE -> DownloadsCacheSizeDialog(
            current = settings.streamCacheMb,
            onSelect = { mb ->
                dialog = DownloadsSettingsDialog.NONE
                onUpdate { it.setStreamCacheMb(mb) }
            },
            onDismiss = { dialog = DownloadsSettingsDialog.NONE },
        )
        DownloadsSettingsDialog.REMOVE_ALL -> DownloadConfirmDialog(
            title = stringResource(R.string.downloads_remove_all_title),
            message = stringResource(R.string.downloads_remove_all_message),
            confirmLabel = stringResource(R.string.downloads_confirm_remove),
            dismissLabel = stringResource(R.string.downloads_dismiss),
            icon = Icons.Rounded.DeleteSweep,
            onConfirm = {
                dialog = DownloadsSettingsDialog.NONE
                downloads.removeAll()
                snackbar.showMessage(scope, resources.getString(R.string.downloads_snack_all_removed))
            },
            onDismiss = { dialog = DownloadsSettingsDialog.NONE },
        )
    }
}

/** Picks the stream cache size among [STREAM_CACHE_SIZES_MB]; a saved value outside the list selects nothing. */
@Composable
private fun DownloadsCacheSizeDialog(current: Int, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Rounded.SdStorage, contentDescription = null) },
        title = { Text(stringResource(R.string.downloads_settings_cache_size)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.downloads_settings_cache_size_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Column(modifier = Modifier.selectableGroup()) {
                    STREAM_CACHE_SIZES_MB.forEach { mb ->
                        val selected = mb == current
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(mb) })
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = formatCacheSizeMb(mb),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.downloads_cancel))
            }
        },
    )
}

@Composable
private fun DownloadsChevron() {
    Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
