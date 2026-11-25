package com.raspify.player.ui.util

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The app-wide [SnackbarHostState], provided by `AppRoot`. Its host sits above the bottom bar and the mini
 * player, and over the Now Playing overlay, so messages are always visible. Playback errors are shown
 * there automatically; screens can use it for short confirmations (see [showMessage]).
 */
val LocalSnackbarHostState = staticCompositionLocalOf { SnackbarHostState() }

/**
 * Shows [message] right away, replacing the snackbar currently on screen instead of queueing behind it.
 * Returns immediately; the snackbar is shown in [scope] (e.g. `rememberCoroutineScope()`).
 */
fun SnackbarHostState.showMessage(
    scope: CoroutineScope,
    message: String,
    duration: SnackbarDuration = SnackbarDuration.Short,
) {
    currentSnackbarData?.dismiss()
    scope.launch { showSnackbar(message = message, duration = duration) }
}
