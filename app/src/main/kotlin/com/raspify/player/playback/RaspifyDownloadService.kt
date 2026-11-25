@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import com.raspify.player.MainActivity
import com.raspify.player.R
import com.raspify.player.RaspifyApp

/**
 * The download service: a Media3 [DownloadService] running the app's single `DownloadManager`
 * (`AppContainer.downloads.downloadManager`) as a `dataSync` foreground service while songs download, with a
 * progress notification on the "Download" channel that opens the app.
 *
 * - Requirements ("Scarica solo con Wi-Fi": `NETWORK_UNMETERED`, otherwise `NETWORK`) are set on the manager by
 *   `DownloadsRepository`, never through service intents.
 * - It is started only in the foreground (`DownloadService.startForeground`) and only while the network meets the
 *   requirements (`DownloadsRepository.startDownloadService`): a service left running as a plain started service while
 *   it waits for Wi-Fi would later call `startForeground` from the background and crash.
 * - The manager runs only while this service does. Media3 resumes it in `onCreate`, but never pauses it again, so
 *   [onDestroy] and [onTimeout] (Android 15's dataSync time limit, where Media3 only calls `stopSelf`) pause it.
 *   Otherwise downloads would go on in-process with no foreground service (frozen in a cached process until they
 *   fail), and Media3 would restart the service from the background for the next download, whose
 *   `startForeground(dataSync)` throws once the time limit is used up: a crash that also stops the music. Paused
 *   downloads continue at the next foreground start ([onCreate] resumes them), i.e. when the app is opened again or
 *   the network meets the requirements again. A first `startForeground` that Android refuses ([onStartCommand]) is
 *   caught the same way: the manager pauses and the service stops.
 * - Scheduler (the safe option): [PlatformScheduler] only below Android 12. From Android 12
 *   on, Media3 1.11.1 never asks for a scheduler (verified in `DownloadService.onCreate`), and a job could not start a
 *   foreground service from the background anyway; there, waiting downloads resume when the app comes to the
 *   foreground (`DownloadsRepository.resumePendingDownloads`), or at once while the process is alive (Media3 restarts
 *   the service when the requirements are met again, ignoring a refused start).
 *
 * The manifest declares it (`foregroundServiceType="dataSync"`, not exported, Media3's RESTART action) together with
 * the `PlatformScheduler$PlatformSchedulerService` job service.
 */
class RaspifyDownloadService : DownloadService(
    FOREGROUND_NOTIFICATION_ID,
    DownloadService.DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL_ID,
    R.string.downloadservice_channel,
    0,
) {
    private val notificationHelper: DownloadNotificationHelper by lazy { DownloadNotificationHelper(this, CHANNEL_ID) }

    private val contentIntent: PendingIntent by lazy {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** The app's single manager (created on the main thread, as this call is). */
    override fun getDownloadManager(): DownloadManager = (application as RaspifyApp).container.downloads.downloadManager

    override fun getScheduler(): Scheduler? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) PlatformScheduler(this, JOB_ID) else null

    /** Pauses the manager before Media3 stops the service on Android 15's dataSync time limit. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        pauseManager()
        super.onTimeout(startId, fgsType)
    }

    /** Pauses the manager: no download runs without this service (see the class KDoc). */
    override fun onDestroy() {
        pauseManager()
        super.onDestroy()
    }

    /**
     * Media3's own handling, except that a refused `startForeground` (`ForegroundServiceStartNotAllowedException`, an
     * [IllegalStateException], e.g. the dataSync time limit already used up) pauses the downloads and stops the
     * service instead of crashing the process.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        try {
            super.onStartCommand(intent, flags, startId)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Download service could not enter the foreground; downloads paused", e)
            pauseManager()
            stopSelf()
            START_NOT_STICKY
        }

    private fun pauseManager() {
        try {
            getDownloadManager().pauseDownloads()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not pause the downloads", e)
        }
    }

    override fun getForegroundNotification(downloads: List<Download>, notMetRequirements: Int): Notification {
        val pending = downloads.count { !it.isTerminalState && it.state != Download.STATE_REMOVING }
        val message = if (pending > 0) {
            resources.getQuantityString(R.plurals.downloadservice_progress, pending, pending)
        } else {
            null
        }
        return notificationHelper.buildProgressNotification(
            this,
            R.drawable.ic_stat_raspify,
            contentIntent,
            message,
            downloads,
            notMetRequirements,
        )
    }

    private companion object {
        const val TAG = "RaspifyDownloadService"

        /** Not 1001 (Media3's playback notification), 1002 (the playback service's placeholder) or 20938. */
        const val FOREGROUND_NOTIFICATION_ID = 2001

        const val CHANNEL_ID = "download"

        /** JobScheduler id of the PlatformScheduler job (far from WorkManager's ids, which count up from 0). */
        const val JOB_ID = 0x52_44_4C_01
    }
}
