package com.raspify.player.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.raspify.player.data.source.SourceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Reports listening to the song's source (Subsonic `scrobble`), driven by player events:
 *
 *  - "now playing" (`submission = false`) when a track starts playing;
 *  - one submission once the track has really been listened to for half its duration or 4 minutes,
 *    whichever comes first. Only time spent playing counts, so seeking never triggers a submission;
 *  - never a submission for tracks shorter than 30 seconds.
 *
 * Nothing is sent unless the user enabled scrobbling and the source supports it. Network failures are logged
 * and ignored. Must be used on the player's application (main) thread; [timerScope] runs on that thread too,
 * while [networkScope] should outlive the service so a final submission still goes out.
 */
class Scrobbler(
    private val player: Player,
    private val sources: SourceManager,
    private val timerScope: CoroutineScope,
    private val networkScope: CoroutineScope,
) : Player.Listener {

    /** One play-through of one queue item. */
    private class Listen(val mediaId: String, val sourceId: String, val songId: String, var durationMs: Long) {
        /** Wall-clock start (ms since epoch), set when it first starts playing. */
        var startedAtMillis = 0L
        var listenedMs = 0L

        /** `elapsedRealtime` when the current playing stretch began, or -1 while not playing. */
        var playingSince = -1L
        var nowPlayingSent = false
        var submitted = false
    }

    private var current: Listen? = null
    private var timer: Job? = null

    /** Starts listening to the player (picks up a track that is already playing). */
    fun attach() {
        player.addListener(this)
        current = newListen(player.currentMediaItem)
        if (player.isPlaying) resume()
    }

    /** Stops listening; a submission already due is still sent. */
    fun release() {
        pause()
        player.removeListener(this)
        current = null
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val listen = current
        // The queue was edited (e.g. star toggled) but the same song keeps playing: same play-through.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && listen != null &&
            mediaItem?.mediaId == listen.mediaId
        ) {
            return
        }
        pause()
        current = newListen(mediaItem)
        if (player.isPlaying) resume()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) resume() else pause()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        // The real duration becomes known once the stream is prepared.
        if (playbackState == Player.STATE_READY) {
            val listen = current ?: return
            if (listen.durationMs <= 0L) {
                knownPlayerDuration(listen)?.let { listen.durationMs = it }
                if (listen.playingSince >= 0) scheduleCheck(listen)
            }
        }
    }

    private fun newListen(item: MediaItem?): Listen? {
        if (item == null) return null
        // Internet radio is never scrobbled (its ids are not songs anyway).
        if (MediaItemFactory.isRadio(item)) return null
        val ref = MediaItemFactory.songRef(item) ?: return null
        return Listen(item.mediaId, ref.sourceId, ref.songId, item.mediaMetadata.durationMs ?: 0L)
    }

    private fun resume() {
        val listen = current ?: return
        if (listen.playingSince >= 0) return
        listen.playingSince = SystemClock.elapsedRealtime()
        if (listen.startedAtMillis == 0L) listen.startedAtMillis = System.currentTimeMillis()
        if (!listen.nowPlayingSent) {
            listen.nowPlayingSent = true
            send(listen, submission = false)
        }
        scheduleCheck(listen)
    }

    private fun pause() {
        timer?.cancel()
        timer = null
        val listen = current ?: return
        if (listen.playingSince < 0) return
        listen.listenedMs += SystemClock.elapsedRealtime() - listen.playingSince
        listen.playingSince = -1L
        maybeSubmit(listen)
    }

    /** Wakes up when the threshold should be reached, so the submission happens while the track still plays. */
    private fun scheduleCheck(listen: Listen) {
        timer?.cancel()
        timer = null
        if (listen.submitted) return
        val threshold = threshold(listen) ?: return
        val remaining = (threshold - listened(listen)).coerceAtLeast(0L)
        timer = timerScope.launch {
            delay(remaining + TIMER_SLACK_MS)
            timer = null
            maybeSubmit(listen)
            if (!listen.submitted && current === listen && listen.playingSince >= 0) scheduleCheck(listen)
        }
    }

    private fun maybeSubmit(listen: Listen) {
        if (listen.submitted) return
        val threshold = threshold(listen) ?: return
        if (listened(listen) >= threshold) {
            listen.submitted = true
            send(listen, submission = true)
        }
    }

    private fun listened(listen: Listen): Long {
        val running = if (listen.playingSince >= 0) SystemClock.elapsedRealtime() - listen.playingSince else 0L
        return listen.listenedMs + running
    }

    /** Listening time needed for a submission, or null when the track is too short to ever count. */
    private fun threshold(listen: Listen): Long? {
        val duration = listen.durationMs.takeIf { it > 0L } ?: knownPlayerDuration(listen) ?: 0L
        if (duration in 1L until MIN_TRACK_MS) return null
        if (duration <= 0L) return MAX_THRESHOLD_MS // Unknown duration: the 4 minute rule still applies.
        return minOf(duration / 2, MAX_THRESHOLD_MS)
    }

    private fun knownPlayerDuration(listen: Listen): Long? {
        if (player.currentMediaItem?.mediaId != listen.mediaId) return null
        return player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
    }

    private fun send(listen: Listen, submission: Boolean) {
        val sourceId = listen.sourceId
        val songId = listen.songId
        val time = if (submission) listen.startedAtMillis else System.currentTimeMillis()
        networkScope.launch {
            try {
                if (!sources.awaitReady().scrobbling) return@launch
                val source = sources.get(sourceId) ?: return@launch
                if (!source.capabilities.scrobbling) return@launch
                source.scrobble(songId, submission, time)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Scrobble failed (submission=$submission)", e)
            }
        }
    }

    private companion object {
        const val TAG = "Scrobbler"
        const val MIN_TRACK_MS = 30_000L
        const val MAX_THRESHOLD_MS = 4 * 60_000L
        const val TIMER_SLACK_MS = 250L
    }
}
