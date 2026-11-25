package com.raspify.player.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.raspify.player.AppContainer
import com.raspify.player.AppEvent
import com.raspify.player.R
import com.raspify.player.ui.navigation.LocalAppContainer

/**
 * The "Esci" entry of an overflow menu: placed in the Home top-bar overflow
 * menu, inside a `DropdownMenu`. Tapping it closes the menu ([onDismissMenu]) and exits the app:
 * `PlayerConnection.exitApp()` (pause, save, stop the service) and `AppEvent.FinishUi` (close the UI, also when no
 * session is connected).
 *
 * @param onDismissMenu closes the menu it sits in.
 * @param modifier extra modifiers.
 */
@Composable
fun ExitMenuItem(onDismissMenu: () -> Unit, modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    DropdownMenuItem(
        text = { Text(stringResource(R.string.lifecycle_exit)) },
        onClick = {
            onDismissMenu()
            lifecycleExitApp(container)
        },
        modifier = modifier,
        leadingIcon = { Icon(imageVector = Icons.AutoMirrored.Rounded.Logout, contentDescription = null) },
    )
}

/**
 * Exits the app from the UI (main thread, e.g. a click): sends `PlaybackCommands.EXIT` through
 * `PlayerConnection.exitApp()` (the service pauses, saves the queue and stops), then emits [AppEvent.FinishUi] so the
 * activity finishes even when no session is connected. `exitApp()` hands the command to the session before it
 * returns, so the activity's `disconnect()` on `FinishUi` cannot swallow it; the service's own `FinishUi` that may
 * follow is harmless.
 */
internal fun lifecycleExitApp(container: AppContainer) {
    container.player.exitApp()
    container.emitAppEvent(AppEvent.FinishUi)
}
