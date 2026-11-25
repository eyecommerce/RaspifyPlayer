package com.raspify.player.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.radio.RadioDeleteDialog
import com.raspify.player.ui.radio.radioHostLabel

/**
 * Settings → "Radio": a row opening every station (the Radio screen), then "Le mie radio"
 * (`settings.customRadios`), each opening the station editor ([AppNavigator.openRadioEditor]) with a delete button
 * (after confirmation), and "Aggiungi una radio".
 *
 * @param settings the current settings.
 * @param onUpdate saves a change, e.g. `onUpdate { it.removeCustomRadio(id) }`.
 * @param nav app navigation.
 */
@Composable
fun SettingsRadioSection(settings: AppSettings, onUpdate: SettingsUpdate, nav: AppNavigator) {
    val stations by LocalAppContainer.current.radio.stations.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    var pendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val custom = settings.customRadios

    SettingsSection(
        title = stringResource(R.string.radio_settings_title),
        footer = stringResource(R.string.radio_settings_footer),
    ) {
        SettingsRow(
            title = stringResource(R.string.radio_settings_all),
            subtitle = if (stations.isEmpty()) {
                stringResource(R.string.radio_settings_all_none)
            } else {
                resources.getQuantityString(R.plurals.radio_station_count, stations.size, stations.size)
            },
            icon = Icons.Rounded.Radio,
            onClick = nav::openRadio,
        )
        custom.forEach { station ->
            SettingsRow(
                title = station.name,
                subtitle = radioHostLabel(station.streamUrl),
                icon = Icons.Rounded.Podcasts,
                onClick = { nav.openRadioEditor(station.id) },
                onClickLabel = stringResource(R.string.radio_settings_edit_label),
                trailing = {
                    IconButton(onClick = { pendingDeleteId = station.id }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.radio_delete_station, station.name),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        }
        SettingsRow(
            title = stringResource(R.string.radio_add),
            subtitle = if (custom.isEmpty()) stringResource(R.string.radio_settings_add_summary) else null,
            icon = Icons.Rounded.Add,
            onClick = { nav.openRadioEditor(null) },
        )
    }

    val pending = pendingDeleteId?.let { id -> custom.firstOrNull { it.id == id } }
    if (pending != null) {
        RadioDeleteDialog(
            name = pending.name,
            onConfirm = {
                pendingDeleteId = null
                onUpdate { it.removeCustomRadio(pending.id) }
            },
            onDismiss = { pendingDeleteId = null },
        )
    }
}
