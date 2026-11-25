package com.raspify.player.widget

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the home screen widget ([RaspifyWidget]) in step with playback: stores
 * title, artist, play/pause, the artwork URI and "service live" in every widget's Glance state and redraws them,
 * at most about once a second ([UPDATE_INTERVAL_MS]; bursts are coalesced and the latest state always wins).
 *
 * How the service drives it (main thread): [onPlayerChanged] on every media item transition, metadata change,
 * `onIsPlayingChanged` and `onPlayWhenReadyChanged`, and [onServiceStopped] in `onDestroy`. The first
 * [onPlayerChanged] also registers a listener of its own on that player (playback state changes: idle, ended),
 * removed in [onServiceStopped]. The player is read synchronously on the main thread; the Glance writes run on
 * [scope] (the app scope, which outlives the service). Play/pause follows `playWhenReady` ([showsPause]), like
 * Media3's PLAY_PAUSE key. No bitmap is handed over: the widget loads its own small cover from the artwork URI.
 *
 * @param context any context (the application context is kept).
 * @param scope the app scope.
 */
class WidgetUpdater(context: Context, private val scope: CoroutineScope) {
    private val appContext: Context = context.applicationContext
    private val throttle = WidgetThrottle(UPDATE_INTERVAL_MS)

    /** The newest state, read by the pending push when it runs. */
    @Volatile
    private var latest: WidgetSnapshot? = null

    // Main thread only.
    private var pushJob: Job? = null
    private var listenedPlayer: Player? = null
    private var stopped = false

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_TIMELINE_CHANGED,
                )
            ) {
                onPlayerChanged(player)
            }
        }
    }

    /** The player's item, playing state or metadata changed. Main thread. */
    fun onPlayerChanged(player: Player) {
        if (stopped) return
        if (listenedPlayer == null) {
            listenedPlayer = player
            player.addListener(listener)
        }
        val snapshot = try {
            snapshotOf(player)
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the player", e)
            return
        }
        if (snapshot == latest) return
        latest = snapshot
        val wait = throttle.request(SystemClock.elapsedRealtime()) ?: return
        pushJob = scope.launch {
            try {
                if (wait > 0) delay(wait)
                WidgetStateStore.pushAll(appContext) {
                    throttle.pushed(SystemClock.elapsedRealtime())
                    latest ?: WidgetSnapshot.EMPTY
                }
            } catch (e: CancellationException) {
                throttle.cancel()
                throw e
            }
        }
    }

    /** The playback service is being destroyed: show the last song as paused, without previous/next. Main thread. */
    fun onServiceStopped() {
        stopped = true
        listenedPlayer?.removeListener(listener)
        listenedPlayer = null
        pushJob?.cancel()
        pushJob = null
        throttle.cancel()
        val last = latest?.stopped()
        latest = last
        scope.launch {
            WidgetStateStore.pushAll(appContext) {
                last ?: (WidgetStateStore.loadLast(appContext) ?: WidgetSnapshot.EMPTY).stopped()
            }
        }
    }

    private fun snapshotOf(player: Player): WidgetSnapshot {
        val item = player.currentMediaItem ?: return WidgetSnapshot(live = false, pid = Process.myPid())
        val metadata = player.mediaMetadata
        val own = item.mediaMetadata
        val title = metadata.title ?: metadata.displayTitle ?: own.title ?: own.displayTitle
        val artist = metadata.artist ?: metadata.subtitle ?: own.artist ?: own.subtitle
        val artwork = metadata.artworkUri ?: own.artworkUri
        val hasItems = player.mediaItemCount > 0
        return WidgetSnapshot(
            title = title?.toString(),
            artist = artist?.toString(),
            artworkUri = artwork?.toString(),
            playing = showsPause(player.playWhenReady, player.playbackState, hasItems),
            live = hasItems,
            pid = Process.myPid(),
        )
    }

    private companion object {
        const val TAG = "WidgetUpdater"

        /** At most one widget redraw per interval. */
        const val UPDATE_INTERVAL_MS = 1_000L
    }
}
