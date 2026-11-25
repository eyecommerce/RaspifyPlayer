@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/**
 * Media buttons (car stereo, Bluetooth headphones, headset) that arrive while the playback service is not running:
 * the play button restarts playback from the saved queue (playback resumption).
 *
 * Media3's receiver always starts the service in the foreground for it. With no saved queue there is nothing to
 * play and so no notification, and Android kills an app whose foreground service never shows one; so the service is
 * started only when a queue was saved. (The service also protects itself when a saved queue turns out to be
 * unplayable: see PlaybackService.onPlaybackResumption.)
 */
class RaspifyMediaButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean =
        QueueStore.hasSavedQueue(context)
}
