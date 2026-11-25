package com.raspify.player.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import com.raspify.player.data.net.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Brings a song back after the network or the server dropped out (a tunnel, a dead zone, the Pi restarting),
 * instead of skipping it: the song is fine, and so is every other song of the same server.
 *
 * When a load fails, ExoPlayer stops with an error but keeps the song and the position; preparing it again resumes
 * playback right there, because the play request ("playWhenReady") is still on. So each failure schedules one more
 * try, after a growing pause ([BACKOFF_MS]: 5 s, 10 s, 20 s, then every 30 s) or as soon as the phone's connection
 * changes (back online, Wi-Fi <-> mobile data); while the phone is offline it simply waits for a network. A failure
 * streak gives up after [RETRY_WINDOW_MS] and leaves the error showing, on the same song and position: pressing play
 * later resumes there.
 *
 * Retries happen only while playback is still wanted: a pause, another song or a "play" from a controller (which
 * prepares the player itself) cancels them ([reset]).
 *
 * Main thread only (the player's application thread). [scope] must run on it too.
 */
internal class StreamRecovery(
    private val player: Player,
    private val network: NetworkMonitor,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null

    /** Tries made in the current failure streak, and when the streak started (`elapsedRealtime`, 0 = none). */
    private var attempts = 0
    private var streakStartMs = 0L

    /** The song the streak is about: another song current means the user (or Android Auto) moved on. */
    var mediaId: String? = null
        private set

    /**
     * Schedules another try of the current song after a load failure. Returns false, scheduling nothing, once this
     * streak has made [maxAttempts] tries or lasted [RETRY_WINDOW_MS]: the caller then skips the song or stops.
     */
    fun scheduleRetry(maxAttempts: Int = Int.MAX_VALUE): Boolean {
        val now = SystemClock.elapsedRealtime()
        val currentId = player.currentMediaItem?.mediaId
        if (streakStartMs == 0L || currentId != mediaId) {
            streakStartMs = now
            attempts = 0
            mediaId = currentId
        }
        val deadline = streakStartMs + RETRY_WINDOW_MS
        if (attempts >= maxAttempts || now >= deadline) return false
        val pauseMs = BACKOFF_MS[attempts.coerceAtMost(BACKOFF_MS.lastIndex)]
        attempts++
        job?.cancel()
        job = scope.launch {
            if (!network.isOnline.value) {
                // No network at all: nothing to try until one comes back.
                withTimeoutOrNull(deadline - SystemClock.elapsedRealtime()) { network.isOnline.first { it } }
                    ?: return@launch
                delay(NETWORK_SETTLE_MS)
            } else {
                // Wake up early when the connection changes (e.g. the car leaves a tunnel, or Wi-Fi -> mobile data).
                val changed = withTimeoutOrNull(pauseMs) { connectivityChanges() }
                if (changed != null) delay(NETWORK_SETTLE_MS)
            }
            job = null
            retryIfStillFailed(currentId)
        }
        return true
    }

    /** Forgets the failure streak and cancels a pending try (playback works again, or the user did something). */
    fun reset() {
        job?.cancel()
        job = null
        attempts = 0
        streakStartMs = 0L
        mediaId = null
    }

    private fun retryIfStillFailed(failedId: String?) {
        val stillFailed = player.playerError != null &&
            player.playWhenReady &&
            player.playbackState == Player.STATE_IDLE &&
            player.currentMediaItem?.mediaId == failedId
        if (!stillFailed) return
        Log.i(TAG, "Retrying $failedId after a connection failure (try $attempts)")
        // A station is live: the old position means nothing to it (HLS would fail behind its live window, and a
        // progressive stream that looks seekable would make the server replay minutes of audio). Start at the edge.
        if (MediaItemFactory.isRadio(player.currentMediaItem)) player.seekToDefaultPosition()
        player.prepare()
    }

    /** Suspends until the phone's connection changes (online state or Wi-Fi/mobile data). */
    private suspend fun connectivityChanges() {
        combine(network.isOnline, network.isMetered) { online, metered -> online to metered }.drop(1).first()
    }

    private companion object {
        const val TAG = "StreamRecovery"

        /** Pause before each try of a streak; the last value repeats. */
        val BACKOFF_MS = longArrayOf(5_000L, 10_000L, 20_000L, 30_000L)

        /** How long a failure streak keeps trying, offline waits included. */
        const val RETRY_WINDOW_MS = 15 * 60_000L

        /** Lets routes and DNS settle after a network change before loading again. */
        const val NETWORK_SETTLE_MS = 1_500L
    }
}
