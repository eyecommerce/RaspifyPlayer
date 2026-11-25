package com.raspify.player.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.raspify.player.R

/**
 * Runtime permission needed to read the on-device music library: `READ_MEDIA_AUDIO` on Android 13+,
 * `READ_EXTERNAL_STORAGE` below.
 */
fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

/**
 * State of the audio permission, created by [rememberAudioPermissionState]. Observable from composition.
 */
@Stable
class AudioPermissionState internal constructor(
    private val context: Context,
    private val activity: Activity?,
) {
    /** The permission this state tracks (see [audioPermission]). */
    val permission: String = audioPermission()

    /** True when the permission is granted. Re-checked every time the screen resumes. */
    var granted: Boolean by mutableStateOf(checkGranted())
        private set

    /**
     * True when the system will not show the permission dialog anymore (denied for good). [request] then
     * opens the app's system settings instead, so label the button accordingly ("Apri impostazioni").
     */
    var permanentlyDenied: Boolean by mutableStateOf(false)
        private set

    internal var launcher: ManagedActivityResultLauncher<String, Boolean>? = null

    /** Shows the system permission dialog, or opens the app settings when it was denied for good. */
    fun request() {
        if (granted) return
        val currentLauncher = launcher
        if (permanentlyDenied || currentLauncher == null) openAppSettings() else currentLauncher.launch(permission)
    }

    /** Opens the system settings page of the app, where the user can grant the permission manually. */
    fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
        if (activity == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { (activity ?: context).startActivity(intent) }
    }

    /** Handles the dialog result; returns true if the permission just became granted. */
    internal fun onRequestResult(isGranted: Boolean): Boolean {
        val becameGranted = isGranted && !granted
        granted = isGranted
        permanentlyDenied = !isGranted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        return becameGranted
    }

    /** Re-reads the permission (the user may have changed it in the settings); true if it just became granted. */
    internal fun refresh(): Boolean {
        val now = checkGranted()
        val becameGranted = now && !granted
        granted = now
        if (now) permanentlyDenied = false
        return becameGranted
    }

    private fun checkGranted(): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/**
 * Remembers an [AudioPermissionState] for screens browsing the local library. Use it when the active
 * source is local and loading fails with `SourceException.Reason.PERMISSION` (see `Throwable.isPermissionError`),
 * or simply show [AudioPermissionPrompt].
 *
 * @param onResult called with the outcome of a [AudioPermissionState.request], and with `true` when the
 *   permission becomes granted while the app was in the background (e.g. from the system settings).
 *   Typically retries loading. Only changes seen by this state are reported: a state created after the permission
 *   was granted elsewhere starts out granted and reports nothing, so a screen holding a "permission missing" result
 *   from before must check [AudioPermissionState.granted] itself.
 */
@Composable
fun rememberAudioPermissionState(onResult: (granted: Boolean) -> Unit = {}): AudioPermissionState {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val state = remember(context, activity) { AudioPermissionState(context, activity) }
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        val becameGranted = state.onRequestResult(isGranted)
        if (!isGranted || becameGranted) currentOnResult(isGranted)
    }
    SideEffect { state.launcher = launcher }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (state.refresh()) currentOnResult(true)
    }
    return state
}

/**
 * Ready-made full-area prompt explaining why Raspify needs access to the on-device music, with a
 * "Consenti accesso" button (or "Apri impostazioni" once the permission was denied for good).
 *
 * @param onGranted called once the permission is granted (from the dialog or the system settings), or
 *   right away on tap when it already is; typically retries loading the screen.
 * @param modifier extra modifiers.
 * @param retryIfGranted also call [onGranted] as soon as the prompt appears with the permission already granted:
 *   it was granted elsewhere (Settings, another screen) after this screen's load failed, and a fresh permission state
 *   never sees that change. Pass `error.isMissingPermission` (see `com.raspify.player.ui.util.isMissingPermission`):
 *   only a load that failed because the permission was missing is sure to work now, while retrying a failure that
 *   happened with the permission granted could fail again and show the prompt again, in a loop.
 */
@Composable
fun AudioPermissionPrompt(
    onGranted: () -> Unit,
    modifier: Modifier = Modifier,
    retryIfGranted: Boolean = false,
) {
    val currentOnGranted by rememberUpdatedState(onGranted)
    val state = rememberAudioPermissionState(onResult = { granted -> if (granted) currentOnGranted() })
    // Once per appearance: the dialog and the system settings are reported through onResult above.
    LaunchedEffect(Unit) {
        if (retryIfGranted && state.granted) currentOnGranted()
    }
    EmptyState(
        icon = Icons.Rounded.LibraryMusic,
        title = stringResource(R.string.ui_permission_title),
        message = stringResource(R.string.ui_permission_message),
        actionLabel = stringResource(
            if (state.permanentlyDenied) R.string.ui_permission_open_settings else R.string.ui_permission_grant,
        ),
        onAction = { if (state.granted) currentOnGranted() else state.request() },
        modifier = modifier,
    )
}
