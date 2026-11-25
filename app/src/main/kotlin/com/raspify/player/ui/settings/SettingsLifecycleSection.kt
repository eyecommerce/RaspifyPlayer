package com.raspify.player.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.SwipeUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.raspify.player.R
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.ui.components.lifecycleExitApp
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer

/**
 * Settings → closing the app: "Chiudi quando Android Auto si disconnette" (`closeOnCarDisconnect`)
 * and "Chiudi quando rimuovi l'app dalle recenti" (`closeOnTaskRemoved`), each with a short explanation. Placed
 * before "Informazioni".
 *
 * @param settings the current settings.
 * @param onUpdate saves a change, e.g. `onUpdate { it.setCloseOnTaskRemoved(false) }`.
 * @param nav app navigation (unused: the section has no sub-screen).
 */
@Composable
fun SettingsLifecycleSection(settings: AppSettings, onUpdate: SettingsUpdate, nav: AppNavigator) {
    SettingsSection(
        title = stringResource(R.string.lifecycle_section_title),
        footer = stringResource(R.string.lifecycle_section_footer),
    ) {
        SettingsSwitchRow(
            title = stringResource(R.string.lifecycle_close_on_car_disconnect),
            subtitle = stringResource(R.string.lifecycle_close_on_car_disconnect_summary),
            icon = Icons.Rounded.DirectionsCar,
            checked = settings.closeOnCarDisconnect,
            onCheckedChange = { enabled -> onUpdate { repo -> repo.setCloseOnCarDisconnect(enabled) } },
        )
        SettingsSwitchRow(
            title = stringResource(R.string.lifecycle_close_on_task_removed),
            subtitle = stringResource(R.string.lifecycle_close_on_task_removed_summary),
            icon = Icons.Rounded.SwipeUp,
            checked = settings.closeOnTaskRemoved,
            onCheckedChange = { enabled -> onUpdate { repo -> repo.setCloseOnTaskRemoved(enabled) } },
        )
    }
}

/**
 * The "Esci" button at the very bottom of Settings, after "Informazioni": exits like
 * `ExitMenuItem` (pause, save the queue, stop the service, close the UI).
 *
 * @param modifier extra modifiers.
 */
@Composable
fun SettingsExitButton(modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OutlinedButton(
            onClick = { lifecycleExitApp(container) },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.Logout,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.lifecycle_exit))
        }
        Text(
            text = stringResource(R.string.lifecycle_exit_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}
