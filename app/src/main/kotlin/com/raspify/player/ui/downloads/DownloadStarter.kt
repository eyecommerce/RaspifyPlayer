package com.raspify.player.ui.downloads

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.core.model.Song
import com.raspify.player.data.downloads.DownloadsRepository
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.ui.navigation.LocalAppContainer
import java.util.concurrent.atomic.AtomicBoolean

/** What happened when downloads were requested through [DownloadStarter.download]. */
enum class DownloadStartResult {
    /** Nothing to do (no server song in the request). */
    NOTHING,

    /** Queued; they start now. */
    STARTED,

    /** Queued; they wait for a Wi-Fi network ("Scarica solo con Wi-Fi" is on and the network is metered). */
    WAITING_FOR_WIFI,

    /** Queued; they wait for a network (none right now). */
    WAITING_FOR_NETWORK,

    /**
     * Queued; a network is connected but Android has not validated its internet access (a Wi-Fi without internet,
     * e.g. a LAN-only server during an ISP outage), and the download manager only runs on a validated network.
     */
    WAITING_FOR_INTERNET,
}

/**
 * Starts downloads from the UI. Besides queueing them in [DownloadsRepository], the first download of the process asks
 * for `POST_NOTIFICATIONS` on Android 13+ when it is missing, so the download progress notification can show. The
 * request is optional: downloads run whatever the answer, and a refusal is never asked again in the same process (the
 * system itself stops showing the dialog after two refusals).
 *
 * Create it with [rememberDownloadStarter]; call [download] on the main thread (a click handler).
 */
@Stable
class DownloadStarter internal constructor(
    private val context: Context,
    private val downloads: DownloadsRepository,
    private val launcher: ManagedActivityResultLauncher<String, Boolean>,
    private val settings: State<AppSettings?>,
    private val online: State<Boolean>,
    private val metered: State<Boolean>,
) {
    /**
     * Queues the server songs of [songs] (local songs are dropped) and returns how they will proceed, so the caller can
     * say it ("Il download partirà con il Wi-Fi").
     */
    fun download(songs: List<Song>): DownloadStartResult {
        val remote = songs.filter(::isDownloadable)
        if (remote.isEmpty()) return DownloadStartResult.NOTHING
        downloads.download(remote)
        askNotificationPermissionOnce()
        val wifiOnly = settings.value?.downloadWifiOnly ?: true
        return when (downloadWaitReason(downloads.notMetRequirements.value, online.value, metered.value, wifiOnly)) {
            DownloadWaitReason.NETWORK -> DownloadStartResult.WAITING_FOR_NETWORK
            DownloadWaitReason.WIFI -> DownloadStartResult.WAITING_FOR_WIFI
            DownloadWaitReason.INTERNET -> DownloadStartResult.WAITING_FOR_INTERNET
            DownloadWaitReason.NONE -> DownloadStartResult.STARTED
        }
    }

    private fun askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val granted = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        if (granted || !notificationPermissionAsked.compareAndSet(false, true)) return
        // No activity able to handle the request (unusual ROMs): downloads still run, just without a notification.
        runCatching { launcher.launch(permission) }
    }

    private companion object {
        /** The permission is asked at most once per process. */
        val notificationPermissionAsked = AtomicBoolean(false)
    }
}

/**
 * Remembers a [DownloadStarter] for this screen. It observes the settings and the network to tell whether new
 * downloads start now or wait for Wi-Fi.
 */
@Composable
fun rememberDownloadStarter(): DownloadStarter {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    // The answer needs no handling: downloads run either way, the notification simply shows or not.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val settings = container.settings.flow.collectAsStateWithLifecycle<AppSettings?>(initialValue = null)
    val online = container.network.isOnline.collectAsStateWithLifecycle()
    val metered = container.network.isMetered.collectAsStateWithLifecycle()
    return remember(container, context, launcher, settings, online, metered) {
        DownloadStarter(context, container.downloads, launcher, settings, online, metered)
    }
}
