package com.raspify.player.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.raspify.player.R
import com.raspify.player.core.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Repeat mode as shown by the UI (mirrors `Player.REPEAT_MODE_*`). */
enum class RepeatMode { OFF, ALL, ONE }

/** One entry of the play queue as shown by the UI. */
data class QueueItem(
    /**
     * Index of the item in the player's underlying media item list (not its position on screen).
     * This is the value to pass to [PlayerConnection.skipToQueueIndex], [PlayerConnection.removeFromQueue]
     * and [PlayerConnection.moveInQueue].
     */
    val index: Int,
    val mediaId: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val artworkUri: Uri?,
    val durationMs: Long,
)

/**
 * The song (or internet radio station) currently loaded in the player. For a station, [title] is the station name,
 * [stationName] is set, [songId] and the album/artist fields are null, and the live title is
 * [PlaybackUiState.liveTitle].
 */
data class NowPlaying(
    val mediaId: String,
    val sourceId: String?,
    val songId: String?,
    val title: String,
    val artist: String?,
    val artistId: String?,
    val album: String?,
    val albumId: String?,
    /** Large artwork content URI (see ArtworkUris.SIZE_LARGE). */
    val artworkUri: Uri?,
    val starred: Boolean,
    /** The station name when an internet radio station is playing; null for songs. */
    val stationName: String? = null,
)

/** Snapshot of the player as seen by the UI. Produced by [PlayerConnection.state]. */
data class PlaybackUiState(
    val connected: Boolean = false,
    val nowPlaying: NowPlaying? = null,
    /**
     * True while playback is requested (the play/pause button should show "pause"), including while
     * buffering. This follows Media3's own play/pause button logic, so the button does not flicker
     * while a stream buffers; use [isBuffering] to show a spinner.
     */
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    /** Queue in play order (shuffle order when shuffle is on). */
    val queue: List<QueueItem> = emptyList(),
    /** Position of the current item inside [queue] (play order), or -1 when the queue is empty. */
    val currentIndex: Int = -1,
    /**
     * Last playback error, user readable (Italian); cleared by [PlayerConnection.dismissError], and also when playback
     * recovers while no screen is showing the state (so an error from a car trip does not pop up hours later).
     */
    val errorMessage: String? = null,
    /** Endless shuffle is on ("Casuale continuo"); stop it with [PlayerConnection.stopEndlessShuffle]. */
    val endlessShuffle: Boolean = false,
    /**
     * The current item is a live stream: an internet radio station. Show "IN DIRETTA" instead of a seek bar, the
     * [liveTitle] (when known) and the station name ([NowPlaying.stationName]); hide the heart.
     */
    val isLive: Boolean = false,
    /** What the station is playing now (its ICY `StreamTitle`), or null when unknown or not live. */
    val liveTitle: String? = null,
)

/**
 * App-scoped bridge between the Compose UI and [PlaybackService]: wraps a Media3 [MediaController].
 * The UI never touches ExoPlayer directly. All methods are safe to call before the controller is connected
 * (they are queued until connection, or connect lazily) and from any thread: every controller call is
 * made on the main thread, in the order the methods were called.
 *
 * Items are sent to the session without a URI; [PlaybackService] resolves stream URLs itself.
 *
 * Other parts of the app rely on the public signatures in this file: keep them stable.
 */
class PlayerConnection(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PlaybackUiState())

    /** Player state for the UI. Updated on player events; the queue is rebuilt only when it changes. */
    val state: StateFlow<PlaybackUiState> = _state

    private val _position = MutableStateFlow(0L)
    /** Current position in ms; refreshed about 4 times per second while playing. */
    val position: StateFlow<Long> = _position

    // Everything below is confined to the main thread.

    private var controller: MediaController? = null
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    private var tickerJob: Job? = null
    private var reconnectAttempts = 0
    private var connectedAtMs = 0L

    /** Commands issued while no controller was connected, run in order once it is. */
    private val pendingCommands = mutableListOf<(MediaController) -> Unit>()

    /** Cached play-ordered queue; rebuilt only on timeline or shuffle changes. */
    private var playOrderQueue: List<QueueItem> = emptyList()

    /** Underlying media item index -> position in [playOrderQueue]. */
    private var playOrderPositions: IntArray = IntArray(0)

    /** Optimistic star value shown for the current item until the session reflects it. */
    private var starOverride: StarOverride? = null

    /** The star change on its way to the session; further taps wait for it (see [toggleStar]). */
    private var pendingStar: ListenableFuture<SessionResult>? = null

    /**
     * True after [exitApp] or [disconnect]: a lost connection is not re-established by itself (that would bind, and so
     * keep alive, the service the user just closed). Cleared by the next [connect] or command.
     */
    private var stayDisconnected = false

    private val window = Timeline.Window()

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val current = controller ?: return
            if (player !== current) return
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
                rebuildQueue(current)
            }
            if (events.contains(Player.EVENT_PLAYER_ERROR) && current.playerError == null &&
                _state.subscriptionCount.value == 0
            ) {
                // Playback recovered (a skipped song, a retry after the network came back, play from Android Auto)
                // while no screen was showing the state: the pending message no longer applies. With a screen
                // visible the message stays until it has been shown (the snackbar dismisses it).
                _state.update { it.copy(errorMessage = null) }
            }
            publishState(current)
            _position.value = current.currentPosition
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) syncTicker(current)
        }

        override fun onPlayerError(error: PlaybackException) {
            showError(errorMessageFor(error))
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(disconnected: MediaController) {
            handleDisconnect(disconnected)
        }

        /** Errors the session reports for one of our requests (a queue that could not be built, a star change...). */
        @OptIn(UnstableApi::class)
        override fun onError(controller: MediaController, sessionError: SessionError) {
            showError(sessionError.message.ifBlank { context.getString(R.string.connection_error_playback) })
        }

        /** The session's extras changed (endless shuffle turned on or off). */
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            val current = this@PlayerConnection.controller ?: return
            if (current === controller) publishState(current)
        }
    }

    /** Idempotent. Called from MainActivity.onStart; other methods also connect lazily. */
    fun connect() {
        scope.launch(Dispatchers.Main.immediate) { ensureConnecting() }
    }

    /**
     * "Esci": asks the session to pause, save the queue and stop (the custom command `PlaybackCommands.EXIT`, handled
     * by `AppLifecyclePolicy`), then drops the connection without reconnecting until the next [connect] or command,
     * so nothing keeps the service alive. When no session is connected nothing is sent: the caller should also close
     * the UI itself (emit `AppEvent.FinishUi`).
     */
    fun exitApp() {
        scope.launch(Dispatchers.Main.immediate) {
            pendingCommands.clear()
            stayDisconnected = true
            val c = controller
            if (c != null && c.isConnected) {
                try {
                    withTimeoutOrNull(EXIT_TIMEOUT_MS) { c.sendCustomCommand(PlaybackCommands.EXIT, Bundle.EMPTY).await() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Exit command failed", e)
                }
            }
            releaseController()
        }
    }

    /**
     * Releases the connection to the session and does not reconnect by itself until the next [connect] or command
     * (the app is closing, see `AppEvent.FinishUi`). Playback is not affected.
     */
    fun disconnect() {
        scope.launch(Dispatchers.Main.immediate) {
            pendingCommands.clear()
            stayDisconnected = true
            releaseController()
        }
    }

    /** Turns endless shuffle off; the queue stays as it is (`PlaybackCommands.STOP_ENDLESS_SHUFFLE`). */
    fun stopEndlessShuffle() {
        withController { c -> c.sendCustomCommand(PlaybackCommands.STOP_ENDLESS_SHUFFLE, Bundle.EMPTY) }
    }

    /**
     * Replace the queue with [songs] and start playing at [startIndex].
     *
     * With [shuffle] the player's shuffle mode is turned on and playback starts from the first item of the
     * new shuffle order (a random song), so every song is played once before the queue ends.
     * Without it, shuffle mode is turned off and playback starts at [startIndex].
     */
    fun playSongs(songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        val items = songs.map { MediaItemFactory.song(it) }
        withController { c -> startPlayback(c, items, startIndex, shuffle) }
    }

    /**
     * Play a media id resolved by the session (e.g. MediaIds.action(...) for "shuffle all").
     *
     * The session expands the id into a list that is already in play order (an artist "Riproduci" in album
     * order, a "Casuale" list already shuffled), so the player's own shuffle mode is turned off: a shuffle left
     * on from an earlier "Casuale" must not reorder it. The queue is replaced only once the request resolved;
     * when it cannot be played (e.g. no starred songs, server offline) the current queue stays and
     * [PlaybackUiState.errorMessage] says why.
     */
    fun playMediaId(mediaId: String) {
        withController { c -> sendPlayRequest(c, PlayRequests.mediaId(mediaId)) }
    }

    /**
     * Voice request ("Ok Google, play X on Raspify", `MEDIA_PLAY_FROM_SEARCH`): the session searches the active
     * source and plays the best match (album, artist, playlist or songs). An empty [query] means "play something"
     * (shuffle all). [hints] may carry the Assistant's structured `MediaStore.EXTRA_MEDIA_*` extras (focus, album,
     * artist, playlist). As with [playMediaId], nothing changes when nothing matches, and the error says so.
     */
    fun playFromSearch(query: String, hints: Bundle? = null) {
        withController { c -> sendPlayRequest(c, PlayRequests.search(query, hints)) }
    }

    /**
     * Insert [songs] right after the current item, so they play next, also with shuffle on (the player's shuffle
     * order puts inserted songs right after the song before them). When the queue is empty this behaves like
     * [playSongs].
     */
    fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        val items = songs.map { MediaItemFactory.song(it) }
        withController { c ->
            if (c.mediaItemCount == 0) {
                startPlayback(c, items, startIndex = 0, shuffle = false)
            } else {
                c.addMediaItems(c.currentMediaItemIndex + 1, items)
            }
        }
    }

    /**
     * Append [songs] to the end of the queue: the end of the play order, so with shuffle on they follow the last song
     * of the shuffled queue. When the queue is empty this behaves like [playSongs].
     */
    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        val items = songs.map { MediaItemFactory.song(it) }
        withController { c ->
            if (c.mediaItemCount == 0) {
                startPlayback(c, items, startIndex = 0, shuffle = false)
            } else if (c.shuffleModeEnabled) {
                // Inserted after the last song in play order, so they play last (see QueueShuffleOrder).
                val last = c.currentTimeline.getLastWindowIndex(/* shuffleModeEnabled = */ true)
                if (last == C.INDEX_UNSET) c.addMediaItems(items) else c.addMediaItems(last + 1, items)
            } else {
                c.addMediaItems(items)
            }
        }
    }

    /** Pause if playing; otherwise (re)start playback, preparing after an error or restarting after the end. */
    fun togglePlayPause() {
        withController { c ->
            if (c.mediaItemCount == 0) {
                // Let the session decide (it may resume the persisted queue).
                c.play()
                return@withController
            }
            if (isPlayRequested(c)) {
                c.pause()
            } else {
                when (c.playbackState) {
                    Player.STATE_IDLE -> c.prepare()
                    Player.STATE_ENDED -> c.seekToDefaultPosition()
                    else -> Unit // Buffering or ready: play() is enough.
                }
                c.play()
            }
        }
    }

    /** Skip to the next item in play order. */
    fun next() {
        withController { c -> c.seekToNext() }
    }

    /** Restart the current item, or go to the previous one when near its start (Media3 semantics). */
    fun previous() {
        withController { c -> c.seekToPrevious() }
    }

    /** Seek within the current item. */
    fun seekTo(positionMs: Long) {
        withController { c ->
            c.seekTo(positionMs.coerceAtLeast(0L))
            _position.value = c.currentPosition
        }
    }

    /** Jump to and play the item at the underlying media item [index] ([QueueItem.index]). */
    fun skipToQueueIndex(index: Int) {
        withController { c ->
            if (index !in 0 until c.mediaItemCount) return@withController
            c.seekToDefaultPosition(index)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
            _position.value = c.currentPosition
        }
    }

    /** Remove the item at the underlying media item [index] ([QueueItem.index]). */
    fun removeFromQueue(index: Int) {
        withController { c ->
            if (index in 0 until c.mediaItemCount) c.removeMediaItem(index)
        }
    }

    /**
     * Move an item from underlying media item index [from] to [to] (both are [QueueItem.index] values).
     *
     * This reorders the underlying list. With shuffle off the underlying order is the play order, so a
     * drag-and-drop in the queue maps directly to this call. With shuffle on, moving changes the underlying
     * order (and Media3 re-places the item in the shuffle order), not the visible play order: the UI should
     * disable drag-to-reorder while [PlaybackUiState.shuffle] is true.
     */
    fun moveInQueue(from: Int, to: Int) {
        withController { c ->
            val count = c.mediaItemCount
            if (from != to && from in 0 until count && to in 0 until count) c.moveMediaItem(from, to)
        }
    }

    /** Turn shuffle mode on or off. */
    fun toggleShuffle() {
        withController { c -> c.shuffleModeEnabled = !c.shuffleModeEnabled }
    }

    /** Cycle the repeat mode OFF -> ALL -> ONE -> OFF. */
    fun cycleRepeatMode() {
        withController { c ->
            c.repeatMode = when (c.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    /**
     * Sends PlaybackCommands.TOGGLE_STAR to the session. The heart flips immediately; if the session does not
     * report success it flips back and [PlaybackUiState.errorMessage] is set. Taps while the previous change is
     * still on its way are ignored: two changes in flight could reach the server in either order.
     */
    fun toggleStar() {
        withController { c ->
            val current = _state.value.nowPlaying ?: return@withController
            if (pendingStar?.isDone == false) return@withController
            val override = StarOverride(current.mediaId, !current.starred)
            starOverride = override
            publishState(c)
            val result = c.sendCustomCommand(PlaybackCommands.TOGGLE_STAR, Bundle.EMPTY)
            pendingStar = result
            scope.launch(Dispatchers.Main.immediate) {
                val resultCode = try {
                    result.await().resultCode
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Toggle star command failed", e)
                    SessionResult.RESULT_ERROR_UNKNOWN
                }
                when (resultCode) {
                    SessionResult.RESULT_SUCCESS -> Unit
                    // Refused without trying: another change of this song (notification, car) was still on its way.
                    SessionResult.RESULT_ERROR_INVALID_STATE -> revertStar(override, showError = false)
                    else -> revertStar(override, showError = true)
                }
            }
        }
    }

    /** Stop playback and empty the queue. */
    fun clearQueue() {
        withController { c ->
            c.stop()
            c.clearMediaItems()
            _position.value = 0L
        }
    }

    /** Clear [PlaybackUiState.errorMessage]. */
    fun dismissError() {
        _state.update { it.copy(errorMessage = null) }
    }

    /** Replaces the queue with [items] and starts playback (shared by [playSongs] and the empty-queue fallbacks). */
    private fun startPlayback(c: MediaController, items: List<MediaItem>, startIndex: Int, shuffle: Boolean) {
        c.shuffleModeEnabled = shuffle
        if (shuffle) {
            // resetPosition = true: the player starts from the first item of the new (random) shuffle order,
            // which is a random song, and then plays every other song once.
            c.setMediaItems(items, true)
        } else {
            c.setMediaItems(items, startIndex.coerceIn(0, items.lastIndex), 0L)
        }
        c.prepare()
        c.play()
    }

    /**
     * Asks the session to resolve a play request and, only if it can be played, to replace the queue with it (see
     * [PlayRequests]); shows the session's reason otherwise.
     */
    @OptIn(UnstableApi::class)
    private fun sendPlayRequest(c: MediaController, args: Bundle) {
        val result = c.sendCustomCommand(PlayRequests.COMMAND, args)
        scope.launch(Dispatchers.Main.immediate) {
            val sessionResult = try {
                result.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Play request failed", e)
                null
            }
            // Negative codes are errors; SessionError.INFO_CANCELLED means a later request replaced this one.
            if (sessionResult == null || sessionResult.resultCode < 0) {
                val reason = sessionResult?.sessionError?.message?.takeIf { it.isNotBlank() }
                showError(reason ?: context.getString(R.string.connection_error_playback))
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Connection

    /** Runs [command] on the main thread with a connected controller, connecting first if needed. */
    private fun withController(command: (MediaController) -> Unit) {
        scope.launch(Dispatchers.Main.immediate) {
            val current = controller
            if (current != null && current.isConnected) {
                runCommand(current, command)
            } else {
                pendingCommands += command
                ensureConnecting()
            }
        }
    }

    private fun runCommand(c: MediaController, command: (MediaController) -> Unit) {
        try {
            command(c)
        } catch (e: Exception) {
            Log.w(TAG, "Player command failed", e)
        }
    }

    private fun ensureConnecting() {
        // An explicit request (connect, a command) always connects, also after exitApp/disconnect.
        stayDisconnected = false
        val current = controller
        if (current != null) {
            if (current.isConnected) return
            handleDisconnect(current)
        }
        if (connectJob?.isActive == true) return
        connectJob = scope.launch(Dispatchers.Main.immediate) {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val future = MediaController.Builder(context, token)
                .setListener(controllerListener)
                .buildAsync()
            val connected = try {
                future.await()
            } catch (e: CancellationException) {
                MediaController.releaseFuture(future)
                throw e
            } catch (e: Exception) {
                onConnectionFailed(e)
                return@launch
            }
            onConnected(connected)
        }
    }

    private fun onConnected(c: MediaController) {
        controller = c
        connectedAtMs = SystemClock.elapsedRealtime()
        c.addListener(playerListener)
        rebuildQueue(c)
        publishState(c)
        _position.value = c.currentPosition
        syncTicker(c)
        val queued = pendingCommands.toList()
        pendingCommands.clear()
        queued.forEach { runCommand(c, it) }
    }

    private fun onConnectionFailed(error: Exception) {
        Log.w(TAG, "Unable to connect to PlaybackService", error)
        _state.update { it.copy(connected = false) }
        if (pendingCommands.isNotEmpty()) {
            // The user asked for something that cannot happen now; tell them instead of failing silently.
            pendingCommands.clear()
            showError(context.getString(R.string.connection_error_playback))
        }
    }

    /** Forget a controller that lost its session and schedule a reconnection (unless the app is closing). */
    private fun handleDisconnect(c: MediaController) {
        if (controller !== c) return
        controller = null
        c.removeListener(playerListener)
        c.release() // No-op if Media3 already released it; re-entrant onDisconnected is ignored above.
        stopTicker()
        _state.update { it.copy(connected = false, isPlaying = false, isBuffering = false) }
        if (SystemClock.elapsedRealtime() - connectedAtMs >= STABLE_CONNECTION_MS) reconnectAttempts = 0
        if (!stayDisconnected) scheduleReconnect()
    }

    /** Drops the controller (and any connection attempt) without scheduling a reconnection. Main thread. */
    private fun releaseController() {
        connectJob?.cancel()
        connectJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        val c = controller
        controller = null
        if (c != null) {
            c.removeListener(playerListener)
            c.release()
        }
        stopTicker()
        _state.update { it.copy(connected = false, isPlaying = false, isBuffering = false) }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        val delayMs = RECONNECT_BASE_DELAY_MS shl reconnectAttempts.coerceAtMost(RECONNECT_MAX_SHIFT)
        reconnectAttempts++
        reconnectJob = scope.launch(Dispatchers.Main.immediate) {
            delay(delayMs)
            ensureConnecting()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // State mapping

    private fun publishState(c: MediaController) {
        val item = c.currentMediaItem
        val nowPlaying = item?.let { nowPlayingOf(it, reconcileStarOverride(it)) }
        val currentIndex = if (playOrderQueue.isEmpty()) -1 else playOrderPositions.getOrElse(c.currentMediaItemIndex) { -1 }
        val playbackState = c.playbackState
        val live = MediaItemFactory.isRadio(item)
        _state.update {
            it.copy(
                connected = true,
                nowPlaying = nowPlaying,
                isPlaying = isPlayRequested(c),
                isBuffering = playbackState == Player.STATE_BUFFERING,
                durationMs = durationOf(c),
                shuffle = c.shuffleModeEnabled,
                repeatMode = repeatModeOf(c.repeatMode),
                queue = playOrderQueue,
                currentIndex = currentIndex,
                endlessShuffle = isEndlessShuffle(c),
                isLive = live,
                liveTitle = if (live) MediaItemFactory.liveTitleOf(item) else null,
            )
        }
    }

    /** Endless shuffle as published by the session (`PlaybackCommands.EXTRA_ENDLESS_SHUFFLE` in its extras). */
    @OptIn(UnstableApi::class)
    private fun isEndlessShuffle(c: MediaController): Boolean =
        c.sessionExtras.getBoolean(PlaybackCommands.EXTRA_ENDLESS_SHUFFLE, false)

    /**
     * Returns the star value to show for [item]: the optimistic one while the session has not caught up,
     * otherwise the value carried by the item's extras. Drops the override once it is no longer relevant.
     */
    private fun reconcileStarOverride(item: MediaItem): Boolean {
        val fromExtras = item.mediaMetadata.extras?.getBoolean(MediaItemFactory.EXTRA_STARRED, false) ?: false
        val override = starOverride ?: return fromExtras
        if (override.mediaId != item.mediaId || override.starred == fromExtras) {
            starOverride = null
            return fromExtras
        }
        return override.starred
    }

    private fun nowPlayingOf(item: MediaItem, starred: Boolean): NowPlaying {
        val metadata = item.mediaMetadata
        val extras = metadata.extras
        MediaItemFactory.stationName(item)?.let { station ->
            // A station: a stable title (the live one is PlaybackUiState.liveTitle), no song, album or heart.
            return NowPlaying(
                mediaId = item.mediaId,
                sourceId = extras?.getString(MediaItemFactory.EXTRA_SOURCE_ID),
                songId = null,
                title = station,
                artist = null,
                artistId = null,
                album = null,
                albumId = null,
                artworkUri = metadata.artworkUri,
                starred = false,
                stationName = station,
            )
        }
        val ref = MediaItemFactory.songRef(item)
        return NowPlaying(
            mediaId = item.mediaId,
            sourceId = ref?.sourceId ?: extras?.getString(MediaItemFactory.EXTRA_SOURCE_ID),
            songId = ref?.songId,
            title = (metadata.title ?: metadata.displayTitle)?.toString().orEmpty(),
            artist = metadata.artist?.toString(),
            artistId = extras?.getString(MediaItemFactory.EXTRA_ARTIST_ID),
            album = metadata.albumTitle?.toString(),
            albumId = extras?.getString(MediaItemFactory.EXTRA_ALBUM_ID),
            artworkUri = metadata.artworkUri,
            starred = starred,
        )
    }

    /**
     * Rebuilds the play-ordered queue by walking the timeline in shuffle order (when enabled).
     * Linear in the queue length; only called when the timeline or the shuffle mode changes.
     */
    private fun rebuildQueue(c: MediaController) {
        val timeline = c.currentTimeline
        val count = timeline.windowCount
        if (count == 0) {
            playOrderQueue = emptyList()
            playOrderPositions = IntArray(0)
            return
        }
        val shuffle = c.shuffleModeEnabled
        val items = ArrayList<QueueItem>(count)
        val positions = IntArray(count) { -1 }
        var index = timeline.getFirstWindowIndex(shuffle)
        // The visited check guards against a malformed shuffle order looping forever.
        while (index in 0 until count && positions[index] == -1) {
            positions[index] = items.size
            items += queueItemOf(index, timeline.getWindow(index, window))
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
        }
        playOrderQueue = items
        playOrderPositions = positions
    }

    private fun queueItemOf(index: Int, window: Timeline.Window): QueueItem {
        val item = window.mediaItem
        val metadata = item.mediaMetadata
        val windowDurationMs = window.durationMs
        val station = MediaItemFactory.stationName(item)
        return QueueItem(
            index = index,
            mediaId = item.mediaId,
            // A station keeps its name in the queue, whatever it is playing now.
            title = station ?: (metadata.title ?: metadata.displayTitle)?.toString().orEmpty(),
            artist = if (station != null) null else metadata.artist?.toString(),
            album = metadata.albumTitle?.toString(),
            artworkUri = metadata.artworkUri,
            durationMs = metadata.durationMs?.takeIf { it > 0 }
                ?: windowDurationMs.takeIf { it != C.TIME_UNSET && it > 0 }
                ?: 0L,
        )
    }

    private fun durationOf(c: MediaController): Long {
        val duration = c.duration
        if (duration != C.TIME_UNSET && duration > 0) return duration
        return c.currentMediaItem?.mediaMetadata?.durationMs?.takeIf { it > 0 } ?: 0L
    }

    /** Same rule as Media3's play/pause button: "pause" is shown while playback is requested and possible. */
    private fun isPlayRequested(c: MediaController): Boolean {
        val playbackState = c.playbackState
        return c.playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED
    }

    private fun repeatModeOf(mode: Int): RepeatMode = when (mode) {
        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
        Player.REPEAT_MODE_ALL -> RepeatMode.ALL
        else -> RepeatMode.OFF
    }

    // ---------------------------------------------------------------------------------------------
    // Position ticker

    private fun syncTicker(c: MediaController) {
        if (!c.isPlaying) {
            stopTicker()
            _position.value = c.currentPosition
            return
        }
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch(Dispatchers.Main.immediate) {
            while (isActive) {
                val current = controller ?: break
                _position.value = current.currentPosition
                val duration = durationOf(current)
                _state.update { if (it.durationMs == duration) it else it.copy(durationMs = duration) }
                delay(POSITION_TICK_MS)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    // ---------------------------------------------------------------------------------------------
    // Errors and favourites

    private fun revertStar(override: StarOverride, showError: Boolean) {
        if (starOverride === override) starOverride = null
        val message = context.getString(R.string.connection_error_star)
        _state.update { current ->
            val nowPlaying = current.nowPlaying
            current.copy(
                nowPlaying = if (nowPlaying != null && nowPlaying.mediaId == override.mediaId) {
                    nowPlaying.copy(starred = !override.starred)
                } else {
                    nowPlaying
                },
                errorMessage = if (showError) message else current.errorMessage,
            )
        }
    }

    private fun showError(message: String) {
        _state.update { it.copy(errorMessage = message) }
    }

    private fun errorMessageFor(error: PlaybackException): String =
        context.getString(playbackErrorMessageRes(error.errorCode))

    /** Optimistic star state for [mediaId]; compared by identity so overlapping toggles stay distinct. */
    private class StarOverride(val mediaId: String, val starred: Boolean)
}

private const val TAG = "PlayerConnection"

/** Position refresh period while playing. */
private const val POSITION_TICK_MS = 250L

/** First automatic reconnection delay after a disconnect; doubles on each quick retry (up to 32 s). */
private const val RECONNECT_BASE_DELAY_MS = 1_000L
private const val RECONNECT_MAX_SHIFT = 5

/** A connection that lasted at least this long resets the reconnection backoff. */
private const val STABLE_CONNECTION_MS = 30_000L

/** How long [PlayerConnection.exitApp] waits for the session to confirm before dropping the connection anyway. */
private const val EXIT_TIMEOUT_MS = 2_000L
