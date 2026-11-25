package com.raspify.player.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.raspify.player.core.MediaIds
import com.raspify.player.core.model.Song
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Endless shuffle of a whole collection, driven by [PlaybackService]:
 * while active, when fewer than 10 songs remain after the current one (in play order) it appends 50 more random songs
 * of the same source (dropping the last 300 played and those already queued), and, while shuffle is off, trims what
 * lies more than 50 songs behind. The rules themselves live in [EndlessShufflePlanner].
 *
 * How the service drives it (main thread only):
 *  - [onQueueReplaced] for every successful play request that replaces the queue, from the phone
 *    (`PlayRequests`) and from controllers (`onSetMediaItems`), with the source to shuffle endlessly or null.
 *    `MediaResolver` decides: a single `SHUFFLE_ALL` action, or a voice request with an empty query. On every path
 *    it runs **before** the new items are set, so the hook never inspects or edits the queue: planning starts at the
 *    next `onTimelineChanged(TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)`, which is the new queue;
 *  - [onMediaItemTransition] from the service's player listener: feeds the recently played memory and checks whether a
 *    top-up is due. Its own [Player.Listener] (added in the constructor, removed in [release]) follows playlist,
 *    shuffle-mode and playback-state changes;
 *  - [restore] when the saved queue is about to be put back (`restoreQueue`, `onPlaybackResumption` for playback),
 *    with the source saved by `QueueStore` (null = endless mode was off); like [onQueueReplaced] it runs **before**
 *    the items are set;
 *  - [stop] for `PlaybackCommands.STOP_ENDLESS_SHUFFLE` (the phone's chip): the queue stays, only the mode ends. It
 *    also ends by itself when the queue is cleared. Adding to the queue never ends it.
 *
 * The service publishes [isActive] to controllers (session extras, `PlaybackCommands.EXTRA_ENDLESS_SHUFFLE`) and
 * saves [activeSourceId] with the queue whenever it changes.
 *
 * Queue edits keep `QueueShuffleOrder` working: with shuffle off, append with `addMediaItems(items)` at the end of
 * the list; with shuffle on, insert right after the last song **in play order**
 * (`addMediaItems(lastInPlayOrder + 1, items)`, as `PlayerConnection.addToQueue` does), because `QueueShuffleOrder`
 * plays inserted songs after their list predecessor, and the last list item has usually played already. Trim with
 * `removeMediaItems(0, n)`; never `setShuffleOrder`, never touching shuffle mode. Failed top-ups (offline without
 * downloads, a server error) are quiet and back off exponentially; so does a top-up that did not lengthen what is
 * left to play (a safety net against tight fetch loops). Every fetch is tied to a generation, so a late answer never
 * lands in a queue that replaced the endless one.
 *
 * @param player the ExoPlayer (not the session wrapper).
 * @param sources where random songs come from (offline-aware for servers).
 * @param scope the service's main-thread scope.
 */
class EndlessShuffle(
    private val player: Player,
    private val sources: SourceManager,
    private val scope: CoroutineScope,
) {
    private val active = MutableStateFlow(false)

    /** True while endless mode is on. */
    val isActive: StateFlow<Boolean> = active.asStateFlow()

    private var sourceId: String? = null

    /** The source endless mode draws from; null while inactive. Saved with the queue. */
    val activeSourceId: String? get() = sourceId

    /** The songs played lately (keys `"<src>/<songId>"`), fed by every transition, endless or not. */
    private val recent = EndlessRecentIds(EndlessShufflePlanner.RECENT_CAPACITY)

    /** Bumped by every start, stop, restore and release: work of an older generation is dropped. */
    private var generation = 0L

    /** Started or restored, and the queue it refers to has not been set yet: the current queue is not ours. */
    private var awaitingQueue = false

    /** The id of the fetch in flight (null = none); see [fetch]. */
    private var inFlightFetch: Long? = null
    private var nextFetchId = 0L
    private var fetchJob: Job? = null
    private var retryJob: Job? = null
    private var checkJob: Job? = null

    /** Failed top-ups in a row, and when the next one may run ([SystemClock.elapsedRealtime]). */
    private var failures = 0
    private var nextAttemptAtMs = 0L

    private var released = false

    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) onPlaylistChanged(timeline)
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = postCheck()

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) postCheck()
        }
    }

    init {
        player.addListener(listener)
    }

    /**
     * Turns endless mode on for [sourceId]. Called (through [onQueueReplaced]) just before the resolver's first random
     * songs are set as the queue: top-ups start once that queue has arrived.
     */
    fun start(sourceId: String) {
        if (released) return
        newGeneration()
        failures = 0
        nextAttemptAtMs = 0L
        awaitingQueue = true
        // The source first: the service saves the queue (reading activeSourceId) when isActive flips.
        this.sourceId = sourceId
        active.value = true
    }

    /** Turns endless mode off; the queue is left as it is. */
    fun stop() {
        newGeneration()
        awaitingQueue = false
        failures = 0
        nextAttemptAtMs = 0L
        sourceId = null
        active.value = false
    }

    /** A play request replaced the queue: start for [endlessSourceId], or stop when it is null. */
    fun onQueueReplaced(endlessSourceId: String?) {
        if (endlessSourceId != null) start(endlessSourceId) else stop()
    }

    /** Forwarded from the service's player listener. */
    fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (released) return
        mediaItem?.let(::keyOf)?.let(recent::touch)
        postCheck()
    }

    /** The saved queue is back: resume endless mode for [sourceId], or stay off when it is null. */
    fun restore(sourceId: String?) {
        if (sourceId.isNullOrEmpty()) stop() else start(sourceId)
    }

    /** The service is being destroyed: cancel work and remove listeners. The saved flag is left as it is. */
    fun release() {
        if (released) return
        released = true
        newGeneration()
        player.removeListener(listener)
    }

    // ---------------------------------------------------------------------------------------------------------

    /** Cancels pending fetches and retries; their results, if any, are dropped. */
    private fun newGeneration() {
        generation++
        fetchJob?.cancel()
        fetchJob = null
        inFlightFetch = null
        retryJob?.cancel()
        retryJob = null
        checkJob?.cancel()
        checkJob = null
    }

    private fun onPlaylistChanged(timeline: Timeline) {
        if (released || !active.value) return
        if (awaitingQueue) {
            // Still the old queue being emptied, or no queue yet: the next change is the one we wait for.
            if (timeline.isEmpty) return
            awaitingQueue = false
        } else if (timeline.isEmpty) {
            // The queue was cleared: nothing left to continue.
            stop()
            return
        }
        postCheck()
    }

    /**
     * Runs [maybeTopUp] once, from a fresh main-thread message: never inside a player callback (the queue is not
     * edited while the player notifies), and after the caller has finished (e.g. `restoreQueue` sets the saved
     * shuffle mode right after the items). Bursts of events coalesce into one check.
     */
    private fun postCheck() {
        if (released || !active.value || checkJob?.isActive == true) return
        checkJob = scope.launch(Dispatchers.Main) {
            checkJob = null
            maybeTopUp()
        }
    }

    /** Trims and, when fewer than 10 songs remain, starts a top-up (unless one runs or the backoff holds). */
    private fun maybeTopUp() {
        if (released || !active.value || awaitingQueue) return
        if (player.mediaItemCount == 0) return
        trimBehind()
        val remaining = remainingInPlayOrder(EndlessShufflePlanner.REFILL_THRESHOLD).size
        if (!EndlessShufflePlanner.needsRefill(remaining)) return
        if (inFlightFetch != null) return
        val waitMs = nextAttemptAtMs - SystemClock.elapsedRealtime()
        if (waitMs > 0) {
            scheduleRetry(waitMs)
            return
        }
        fetch()
    }

    /** Removes what lies more than 50 list positions behind the current item (shuffle off only). */
    private fun trimBehind() {
        val current = player.currentMediaItemIndex
        val end = EndlessShufflePlanner.trimEnd(current, player.shuffleModeEnabled)
            .coerceAtMost(player.mediaItemCount)
        if (end > 0) player.removeMediaItems(0, end)
    }

    /** The list positions after the current one in play order, at most [limit] (repeat ignored). */
    private fun remainingInPlayOrder(limit: Int): List<Int> {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return emptyList()
        val shuffle = player.shuffleModeEnabled
        val windows = timeline.windowCount
        val current = player.currentMediaItemIndex
        if (current !in 0 until windows) return emptyList()
        return EndlessShufflePlanner.upcomingIndices(current, limit) { index ->
            timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
        }
    }

    private fun fetch() {
        val src = sourceId ?: return
        val gen = generation
        val id = nextFetchId++
        // Set before launching: with Main.immediate the body may run (and append) before launch returns.
        inFlightFetch = id
        fetchJob = scope.launch {
            try {
                val batch = try {
                    val source = sources.require(src)
                    source to source.getRandomSongs(EndlessShufflePlanner.BATCH_SIZE)
                } catch (e: CancellationException) {
                    // Our own cancellation ends here; a timeout inside the source is just a failure.
                    currentCoroutineContext().ensureActive()
                    Log.i(TAG, "Endless shuffle top-up timed out", e)
                    null
                } catch (e: Exception) {
                    Log.i(TAG, "Endless shuffle top-up failed: ${e.message}")
                    null
                }
                if (gen != generation || released || !active.value || awaitingQueue) return@launch
                val progressed = batch?.let { (source, songs) -> append(source, songs) } ?: false
                // Only a top-up that lengthened what is left to play resets the backoff: anything else (no songs,
                // or songs that landed where they will never play) waits, so no ordering bug becomes a tight loop.
                if (progressed) onTopUpDone() else onTopUpFailed()
            } finally {
                if (inFlightFetch == id) inFlightFetch = null
            }
        }
    }

    /**
     * Adds the fresh [songs] at the end of the play order. Returns true when that lengthened what is left to play
     * (or restarted a queue that had ended), false when nothing useful was added.
     */
    private fun append(source: MusicSource, songs: List<Song>): Boolean {
        val count = player.mediaItemCount
        if (count == 0 || songs.isEmpty()) return false
        val queueKeys = (0 until count).map { keyOf(player.getMediaItemAt(it)) }
        val plan = EndlessShufflePlanner.plan(
            queueKeys = queueKeys,
            currentIndex = player.currentMediaItemIndex,
            shuffleEnabled = player.shuffleModeEnabled,
            upcomingIndices = remainingInPlayOrder(count),
            recent = recent,
            candidates = songs,
            keyOf = { MediaIds.cacheKey(it.sourceId, it.id) },
        )
        val items = plan.append.mapNotNull { song ->
            runCatching { MediaItemFactory.song(song, streamUrl = source.streamUrl(song.id)) }
                .onFailure { Log.w(TAG, "No stream for song ${song.id}", it) }
                .getOrNull()
        }
        if (items.isEmpty()) return false
        val wasEnded = player.playbackState == Player.STATE_ENDED
        val remainingBefore = remainingInPlayOrder(player.mediaItemCount).size
        val shuffle = player.shuffleModeEnabled
        val lastInPlayOrder = if (shuffle) player.currentTimeline.getLastWindowIndex(true) else C.INDEX_UNSET
        val at = EndlessShufflePlanner.insertionIndex(count, shuffle, lastInPlayOrder)
        if (at >= count) player.addMediaItems(items) else player.addMediaItems(at, items)
        // The queue ran out while we were waiting: carry on with the first new song.
        if (wasEnded && player.playbackState == Player.STATE_ENDED && player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            return true
        }
        val remainingAfter = remainingInPlayOrder(player.mediaItemCount).size
        if (remainingAfter <= remainingBefore) {
            Log.w(TAG, "Endless shuffle top-up did not reach the play order ($remainingBefore -> $remainingAfter)")
            return false
        }
        return true
    }

    private fun onTopUpDone() {
        failures = 0
        nextAttemptAtMs = 0L
    }

    /** Quiet failure: wait longer each time, retry on a later transition or when the wait is over. */
    private fun onTopUpFailed() {
        failures++
        val waitMs = EndlessShufflePlanner.backoffMs(failures)
        nextAttemptAtMs = SystemClock.elapsedRealtime() + waitMs
        scheduleRetry(waitMs)
    }

    /** One delayed check (unless one is already pending), so a queue that ran out still continues. */
    private fun scheduleRetry(waitMs: Long) {
        if (retryJob?.isActive == true) return
        val gen = generation
        retryJob = scope.launch {
            delay(waitMs.coerceAtLeast(MIN_RETRY_MS))
            if (gen != generation) return@launch
            retryJob = null
            maybeTopUp()
        }
    }

    /** The song key (`"<src>/<songId>"`) of a queue item, or null for anything that is not a song (stations). */
    private fun keyOf(item: MediaItem): String? {
        if (MediaItemFactory.isRadio(item)) return null
        val ref = MediaItemFactory.songRef(item) ?: return null
        return MediaIds.cacheKey(ref.sourceId, ref.songId)
    }

    private companion object {
        const val TAG = "EndlessShuffle"

        /** Never re-check sooner than this, whatever the clock says. */
        const val MIN_RETRY_MS = 1_000L
    }
}
