@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.raspify.player.AppContainer
import com.raspify.player.MainActivity
import com.raspify.player.R
import com.raspify.player.RaspifyApp
import com.raspify.player.core.MediaIds
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.data.downloads.OfflineAwareSource
import com.raspify.player.core.model.StarTarget
import com.raspify.player.playback.audio.AudioEffectsController
import com.raspify.player.playback.audio.FadeController
import com.raspify.player.playback.audio.RaspifyRenderersFactory
import com.raspify.player.playback.audio.ReplayGainProcessor
import com.raspify.player.widget.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * The Media3 playback service: one ExoPlayer and one [MediaLibrarySession] serving the phone UI
 * ([PlayerConnection]), the media notification, Bluetooth/wired controls and Android Auto.
 *
 * - Media items arrive without URIs; [MediaResolver] expands and resolves them.
 * - [LibraryTree] serves the Android Auto browse tree and search.
 * - [QueueStore] persists the queue for playback resumption; it is restored (paused) when the service starts.
 * - [Scrobbler] reports listens to the source.
 * - A heart button ([PlaybackCommands.TOGGLE_STAR]) is published as a media button preference.
 * - Controllers see the player through [SessionPlayer] (Italian error messages); the service uses the ExoPlayer.
 * - Shuffle follows [QueueShuffleOrder]; network failures are retried in place by [StreamRecovery].
 *
 * Components driven from here:
 * - the player reads through `MediaCache.playbackDataSourceFactory` (stream cache, downloads);
 * - [EndlessShuffle] ([onQueueReplaced], restore, the STOP_ENDLESS_SHUFFLE command, published in the session extras);
 * - [AudioEffectsController] (audio session), [ReplayGainProcessor] (in the renderers), [FadeController];
 * - [WidgetUpdater] (player changes); [AppLifecyclePolicy] (task removed, the EXIT command);
 * - radio: live titles (ICY) shown in place of the station name ([applyLiveTitle]);
 * - Android Auto Home groups from [DownloadsNodes] and [RadioNodes], refreshed on their `changes`.
 *
 * Every session callback is answered with a future from [serviceScope]; nothing blocks the main or binder threads.
 */
class PlaybackService : MediaLibraryService() {

    private val container: AppContainer get() = (application as RaspifyApp).container

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private lateinit var resolver: MediaResolver
    private lateinit var tree: LibraryTree
    private lateinit var downloadsNodes: DownloadsNodes
    private lateinit var radioNodes: RadioNodes
    private lateinit var queueStore: QueueStore
    private lateinit var scrobbler: Scrobbler
    private lateinit var recovery: StreamRecovery
    private lateinit var notificationProvider: DefaultMediaNotificationProvider
    private lateinit var endlessShuffle: EndlessShuffle
    private lateinit var audioEffects: AudioEffectsController
    private lateinit var fades: FadeController
    private lateinit var widgetUpdater: WidgetUpdater
    private lateinit var lifecyclePolicy: AppLifecyclePolicy

    /** Media button preferences currently published (the heart, or nothing). */
    private var mediaButtons: List<CommandButton> = emptyList()

    /** Consecutive automatic skips after playback errors; reset when something actually plays. */
    private var errorSkips = 0

    /** The media id last reloaded after its cached data vanished (see [reloadAfterCacheLoss]): once per song. */
    private var cacheLossReloadedId: String? = null

    /** Live-edge restarts after `ERROR_CODE_BEHIND_LIVE_WINDOW`; reset when something actually plays. */
    private var liveEdgeRestarts = 0

    /** The pending move to the next downloaded song after a connectivity failure (see [scheduleOfflineSkip]). */
    private var offlineSkipJob: Job? = null

    /** Media ids whose star change is on its way to the server: one change at a time per song. */
    private val starsInFlight = HashSet<String>()

    /** Counts requests that replace the queue, so a slow play request never overrides a later one. */
    private var playGeneration = 0L

    /**
     * True when a media button started the service in the foreground (see [RaspifyMediaButtonReceiver]) and nothing
     * plays yet: if playback resumption then fails, Android still requires the service to enter the foreground.
     */
    private var buttonStartPending = false

    override fun onCreate() {
        super.onCreate()
        val appContainer = container

        notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelName(R.string.playback_notification_channel)
            .build()
            .apply { setSmallIcon(R.drawable.ic_stat_raspify) }
        setMediaNotificationProvider(notificationProvider)

        resolver = MediaResolver(this, appContainer.sources, appContainer.radio, RadioResolver(appContainer.okHttp))
        downloadsNodes = DownloadsNodes(this, appContainer.downloads, appContainer.sources)
        radioNodes = RadioNodes(this, appContainer.radio)
        tree = LibraryTree(this, appContainer.sources, downloadsNodes, radioNodes)
        val dataSourceFactory = mediaDataSourceFactory(appContainer)
        val replayGain = ReplayGainProcessor(appContainer.settings, serviceScope)
        player = buildPlayer(dataSourceFactory, RaspifyRenderersFactory(this, replayGain))
        // The playlist is still empty, as setShuffleOrder requires; every later shuffle order is cloned from this one.
        player.setShuffleOrder(QueueShuffleOrder())
        recovery = StreamRecovery(player, appContainer.network, serviceScope)
        // A controller preparing the player (play after an error) starts the automatic retries afresh.
        val sessionPlayer = SessionPlayer(this, player) { recovery.reset() }
        session = MediaLibrarySession.Builder(this, sessionPlayer, SessionCallback())
            .setSessionActivity(sessionActivityIntent())
            // Artwork for notification / lock screen / Android Auto, pre-sized so the framework never rescales it
            // (works around the "recycled source in createBitmap" crash on some Android 15 ROMs).
            .setBitmapLoader(SessionBitmapLoader(this, dataSourceFactory))
            .build()

        endlessShuffle = EndlessShuffle(player, appContainer.sources, serviceScope)
        queueStore = QueueStore(this, appContainer.appScope).also {
            it.attach(player, serviceScope, endlessSource = { endlessShuffle.activeSourceId })
        }
        scrobbler = Scrobbler(player, appContainer.sources, serviceScope, appContainer.appScope).also { it.attach() }
        audioEffects = AudioEffectsController(this, appContainer.settings, serviceScope)
            .also { it.attach(player.audioSessionId) }
        fades = FadeController(player, appContainer.settings, serviceScope).also { it.attach() }
        widgetUpdater = WidgetUpdater(this, appContainer.appScope)
        player.addListener(playerListener)
        lifecyclePolicy = AppLifecyclePolicy(
            service = this,
            player = player,
            queueStore = queueStore,
            settings = appContainer.settings,
            emitAppEvent = appContainer::emitAppEvent,
            scope = serviceScope,
        ).also { it.attach() }

        restoreQueue()
        observeActiveSource()
        observeBrowseRecovery()
        observeEndlessShuffle()
        observeBrowseProviders()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started in the foreground by a media button (receiver, or Media3's own intent before Android 12).
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON && !isPlaybackOngoing) buttonStartPending = true
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        if (::session.isInitialized) session else null

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!::player.isInitialized) {
            stopSelf()
            return
        }
        // "Close when done" (closeOnTaskRemoved, a connected car) decides first; otherwise the default rule below.
        if (lifecyclePolicy.onTaskRemoved()) return
        val state = player.playbackState
        val playing = player.playWhenReady && player.mediaItemCount > 0 &&
            state != Player.STATE_IDLE && state != Player.STATE_ENDED
        // Keep playing in the background (and in the car) when the user swipes the app away mid-song.
        if (!playing) pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        if (::player.isInitialized) {
            lifecyclePolicy.release()
            recovery.reset()
            queueStore.saveNow()
            queueStore.detach()
            endlessShuffle.release()
            fades.release()
            audioEffects.release()
            widgetUpdater.onServiceStopped()
            scrobbler.release()
            player.removeListener(playerListener)
            session.release()
            player.release()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------------------------
    // Setup

    /**
     * http(s) through the app's OkHttp client; content:// (local files, ArtworkProvider) and android.resource://
     * through DefaultDataSource. Server streams use the stream quality in force when each song starts loading
     * ([StreamQualityDataSourceFactory]), wrapped by the media cache (stream cache and downloads, see `MediaCache`).
     *
     * Streams connect with a shorter timeout than the API calls: ExoPlayer tries a failing load several times, and a
     * server that silently drops connections (a home address while on mobile data, a dead tunnel) would otherwise keep
     * a song "buffering" for about a minute before the error shows.
     */
    private fun mediaDataSourceFactory(appContainer: AppContainer): DefaultDataSource.Factory {
        val streamClient = appContainer.okHttp.newBuilder()
            .connectTimeout(STREAM_CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            .build()
        val http = OkHttpDataSource.Factory(streamClient)
        val network = appContainer.network
        val streams = appContainer.mediaCache.playbackDataSourceFactory(
            upstream = http,
            requalify = appContainer.sources::withCurrentQuality,
            // Offline or on mobile data, a song cached complete at another quality plays from the cache.
            preferCachedCopy = { !network.isOnline.value || network.isMeteredNow() },
        )
        return DefaultDataSource.Factory(this, streams)
    }

    private fun buildPlayer(dataSourceFactory: DataSource.Factory, renderersFactory: RenderersFactory): ExoPlayer {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        // Transcoded server streams have no length: see streamExtractorsFactory for how they stay seekable.
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, streamExtractorsFactory())
            // A song that cannot load fails after a few quick tries; StreamRecovery then waits and tries again.
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(LOAD_RETRY_COUNT))
        return ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private fun sessionActivityIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** Puts the last queue back (paused, not prepared: Media3 prepares on play) so every UI shows the last song. */
    private fun restoreQueue() {
        serviceScope.launch {
            val saved = queueStore.load() ?: return@launch
            if (player.mediaItemCount > 0) return@launch
            val resolved = attempt { resolver.resolveSaved(saved) }.getOrElse { error ->
                Log.w(TAG, "Could not restore the saved queue", error)
                // Nothing in it can be played any more (e.g. its server was removed).
                if (error is PlayRequestException) queueStore.discard()
                return@launch
            }
            // A controller may have started something while we were loading.
            if (player.mediaItemCount > 0) return@launch
            // Before the items, as on every path: the timeline change that follows is the restored queue.
            endlessShuffle.restore(saved.endlessSourceId)
            player.setMediaItems(resolved.mediaItems, resolved.startIndex, resolved.startPositionMs)
            player.shuffleModeEnabled = saved.shuffle
            player.repeatMode = saved.repeatMode
        }
    }

    /** Android Auto caches the browse tree: refresh it whenever the user switches source on the phone. */
    private fun observeActiveSource() {
        serviceScope.launch {
            // Server sources resolve only once settings are loaded; the heart depends on them.
            container.sources.awaitReady()
            refreshMediaButtons()
        }
        serviceScope.launch {
            container.sources.active.drop(1).collect {
                tree.invalidate()
                session.notifyChildrenChanged(MediaIds.ROOT, LibraryTree.TABS.size, null)
                LibraryTree.TABS.forEach { tab ->
                    session.notifyChildrenChanged(MediaIds.node(tab), Int.MAX_VALUE, null)
                }
                refreshMediaButtons()
            }
        }
        serviceScope.launch {
            // "Album in elenco su Android Auto": the tabs carry the style, so have the car reload them.
            container.sources.settingsState
                .map { it?.autoAlbumViewMode }
                .filterNotNull()
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    session.notifyChildrenChanged(MediaIds.ROOT, LibraryTree.TABS.size, null)
                    LibraryTree.TABS.forEach { tab ->
                        session.notifyChildrenChanged(MediaIds.node(tab), Int.MAX_VALUE, null)
                    }
                }
        }
    }

    /**
     * Android Auto keeps showing a tab that failed to load ("Server non raggiungibile", "consenti l'accesso alla
     * musica") until the app tells it to reload, and offers no way to retry. While some tab Android Auto is showing
     * has failed, check the source again whenever the phone's connection changes, and at least every 15 s to 2 min
     * (that also covers a permission granted on the phone); once it answers, ask Android Auto to reload those tabs.
     * A reload that works removes the tab from [LibraryTree.failedNodes]; one that fails again keeps the loop going.
     */
    private fun observeBrowseRecovery() {
        serviceScope.launch {
            tree.failedNodes.collectLatest { failed ->
                if (failed.isEmpty()) return@collectLatest
                val network = container.network
                val connectivity = combine(network.isOnline, network.isMetered) { online, metered -> online to metered }
                var waitMs = BROWSE_RETRY_FIRST_MS
                while (true) {
                    withTimeoutOrNull(waitMs) { connectivity.drop(1).first() }
                    val shown = failed.filter { session.getSubscribedControllers(it).isNotEmpty() }
                    if (shown.isEmpty()) {
                        // Nobody is looking at them any more (Android Auto disconnected): a new visit reloads them.
                        tree.forgetFailures(failed)
                        return@collectLatest
                    }
                    if (attempt { container.sources.activeSource().ping() }.isSuccess) {
                        shown.forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
                    }
                    waitMs = (waitMs * 2).coerceAtMost(BROWSE_RETRY_MAX_MS)
                }
            }
        }
    }

    /**
     * Publishes endless shuffle to every controller (session extras, read by [PlayerConnection]) and saves the queue
     * whenever it is turned on or off, so resumption continues the same way.
     */
    private fun observeEndlessShuffle() {
        serviceScope.launch {
            var first = true
            endlessShuffle.isActive.collect {
                session.setSessionExtras(sessionExtras())
                if (!first) queueStore.requestSave()
                first = false
            }
        }
    }

    /** The extras every controller sees: today only the endless shuffle flag. */
    private fun sessionExtras(): Bundle = Bundle().apply {
        putBoolean(PlaybackCommands.EXTRA_ENDLESS_SHUFFLE, endlessShuffle.isActive.value)
    }

    /** Asks Android Auto to reload the nodes the Home providers report as changed (downloads done, stations loaded). */
    private fun observeBrowseProviders() {
        serviceScope.launch {
            merge(downloadsNodes.changes, radioNodes.changes).collect { ids ->
                ids.forEach { id -> session.notifyChildrenChanged(id, Int.MAX_VALUE, null) }
            }
        }
    }

    /**
     * The single hook run when a resolved play request is about to replace the queue: from the phone ([playRequest])
     * and from controllers (`onSetMediaItems`), only when the request resolved. Not run for additions
     * (`onAddMediaItems`), restores or playback resumption (those call `EndlessShuffle.restore`).
     *
     * On every path it runs **before** the new items are set (the phone path sets them right after it returns; for
     * controllers Media3 applies them once the future completes), so the next `onTimelineChanged` with
     * `TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED` is the new queue. `EndlessShuffle.restore` follows the same order.
     */
    private fun onQueueReplaced(resolved: ResolvedQueue) {
        endlessShuffle.onQueueReplaced(resolved.endlessSourceId)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Player events: heart button, shuffle order and error recovery

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) errorSkips = 0
            // Another song (picked by the user, Android Auto or a new queue): retries were about the previous one.
            if (mediaItem?.mediaId != recovery.mediaId) recovery.reset()
            if (mediaItem?.mediaId != cacheLossReloadedId) cacheLossReloadedId = null
            cancelOfflineSkip()
            refreshMediaButtons()
            endlessShuffle.onMediaItemTransition(mediaItem, reason)
            fades.onMediaItemTransition(mediaItem, reason)
            widgetUpdater.onPlayerChanged(player)
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            refreshMediaButtons()
            widgetUpdater.onPlayerChanged(player)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) = refreshMediaButtons()

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                errorSkips = 0
                liveEdgeRestarts = 0
                recovery.reset()
                cancelOfflineSkip()
                buttonStartPending = false
            }
            widgetUpdater.onPlayerChanged(player)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Paused (by the user, a disconnected headset...): no automatic retry until playback is wanted again.
            if (!playWhenReady) recovery.reset()
            // Play/pause wanted changed while isPlaying did not (paused while buffering, play while waiting for the
            // network): the widget shows playWhenReady, so it must hear about it too.
            widgetUpdater.onPlayerChanged(player)
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            // Turning shuffle on only flips a flag: the shuffle order was made when the queue was set, with the current
            // song anywhere in it, so the songs before it would never play. Start a fresh order from the current song.
            val count = player.mediaItemCount
            if (shuffleModeEnabled && count >= 2) {
                player.setShuffleOrder(QueueShuffleOrder.startingWith(count, player.currentMediaItemIndex))
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) = audioEffects.attach(audioSessionId)

        /** Timed metadata of the current stream: a radio station's ICY `StreamTitle` becomes its live title. */
        override fun onMetadata(metadata: Metadata) = applyLiveTitle(metadata)

        override fun onPlayerError(error: PlaybackException) = handlePlayerError(error)
    }

    /**
     * Shows the title an internet radio stream announces (ICY `StreamTitle`, or ID3 frames in HLS) as the title of the
     * current station, with the station name as artist and subtitle, everywhere (phone, notification, Android Auto).
     * The item's metadata is replaced in place (same URI, so playback goes on). Songs are never touched.
     */
    private fun applyLiveTitle(metadata: Metadata) {
        val index = player.currentMediaItemIndex
        val item = player.currentMediaItem ?: return
        if (!MediaItemFactory.isRadio(item)) return
        val parsed = MediaMetadata.Builder()
        for (i in 0 until metadata.length()) metadata.get(i).populateMediaMetadata(parsed)
        val fields = parsed.build()
        val title = fields.title?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val artist = fields.artist?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val live = if (artist != null && !title.contains(artist, ignoreCase = true)) "$artist – $title" else title
        if (live == MediaItemFactory.liveTitleOf(item)) return
        player.replaceMediaItem(index, MediaItemFactory.withLiveTitle(item, live))
    }

    /**
     * Recovers from a playback error, depending on what failed ([PlaybackFailure]):
     *  - the connection (network lost, server unreachable): the song is fine, so it is not skipped at once.
     *    [StreamRecovery] loads it again where it stopped once the network is back (a short dropout keeps the rest of
     *    this song). But a song that needs the server, while the phone is offline or the server unreachable, does not
     *    block a queue that also holds downloads: after [OFFLINE_SKIP_GRACE_MS] without recovery (or once
     *    [StreamRecovery] gives up), playback moves on to the next song that plays without the server
     *    ([scheduleOfflineSkip]);
     *  - the server answered 5xx: a few retries the same way, then the song is skipped;
     *  - the song itself (refused, missing, unsupported): it is skipped, at most [MAX_ERROR_SKIPS] times in a row;
     *  - a live stream (HLS radio) fell behind its live window, after a dropout or a long pause: it restarts at the
     *    live edge, at most [MAX_LIVE_EDGE_RESTARTS] times before something plays again;
     *  - anything else: playback stops and the error stays visible.
     *
     * Before all that: when the song's cached data vanished while it played (its download was removed), it is
     * loaded again where it stopped, once ([reloadAfterCacheLoss]), instead of being skipped.
     */
    private fun handlePlayerError(error: PlaybackException) {
        Log.w(TAG, "Playback error ${error.errorCodeName}", error)
        if (reloadAfterCacheLoss(error)) return
        when (error.failureKind()) {
            PlaybackFailure.CONNECTIVITY -> {
                if (recovery.scheduleRetry()) {
                    scheduleOfflineSkip()
                } else {
                    Log.w(TAG, "Giving up after repeated connection failures")
                    // Like skipFailedTrack: let the error finish dispatching first.
                    serviceScope.launch(Dispatchers.Main) {
                        if (player.playerError != null) skipToNextPlayableOffline()
                    }
                }
            }
            PlaybackFailure.SERVER -> if (!recovery.scheduleRetry(MAX_SERVER_RETRIES)) skipFailedTrack()
            PlaybackFailure.TRACK -> skipFailedTrack()
            PlaybackFailure.LIVE_WINDOW -> restartAtLiveEdge()
            PlaybackFailure.OTHER -> Unit
        }
    }

    /**
     * The playing song was read from a cache that can no longer serve it (its download was removed meanwhile, or a
     * stream-cache copy at another quality was evicted): its data source cannot fill the hole, and every retry of
     * the same media period would fail the same way. Preparing again at the current position makes a new data
     * source, which picks its route afresh (streaming, or a clean connectivity failure offline that [StreamRecovery]
     * handles). Once per song, and only while that song is not a completed download any more. Returns true when a
     * reload was scheduled.
     */
    private fun reloadAfterCacheLoss(error: PlaybackException): Boolean {
        if (!isCacheOnlyReadFailure(error)) return false
        val item = player.currentMediaItem ?: return false
        val ref = MediaItemFactory.songRef(item) ?: return false
        if (cacheLossReloadedId == item.mediaId) return false
        if (container.downloads.isCompleted(ref.sourceId, ref.songId)) return false
        cacheLossReloadedId = item.mediaId
        val mediaId = item.mediaId
        // Like skipFailedTrack: let the error finish dispatching first.
        serviceScope.launch(Dispatchers.Main) {
            if (player.playerError == null || player.currentMediaItem?.mediaId != mediaId) return@launch
            player.seekTo(player.currentMediaItemIndex, player.currentPosition)
            player.prepare()
            player.play()
        }
        return true
    }

    /**
     * After a connectivity failure of an item that needs the server (a song neither downloaded nor on the device, or
     * a station) while the phone is offline or the server unreachable: unless playback recovers within
     * [OFFLINE_SKIP_GRACE_MS] (a short tunnel), moves on to the next song in play order that plays without the server.
     * [StreamRecovery] keeps waiting when no such song follows. Cancelled by a transition or by playback starting
     * ([cancelOfflineSkip]). Nothing happens before the downloads index has loaded (unknown state).
     */
    private fun scheduleOfflineSkip() {
        val item = player.currentMediaItem ?: return
        if (offlineSkipJob?.isActive == true) return
        if (!container.downloads.isLoaded.value || playsWithoutServer(item)) return
        val mediaId = item.mediaId
        offlineSkipJob = serviceScope.launch(Dispatchers.Main) {
            delay(OFFLINE_SKIP_GRACE_MS)
            offlineSkipJob = null
            val stillStuck = player.playWhenReady && !player.isPlaying && player.currentMediaItem?.mediaId == mediaId
            if (!stillStuck || !serverOutOfReach(item)) return@launch
            skipToNextPlayableOffline()
        }
    }

    private fun cancelOfflineSkip() {
        offlineSkipJob?.cancel()
        offlineSkipJob = null
    }

    /** Seeks to the next queue item in play order that plays without the server; false when there is none. */
    private fun skipToNextPlayableOffline(): Boolean {
        val timeline = player.currentTimeline
        val count = player.mediaItemCount
        val current = player.currentMediaItemIndex
        if (timeline.isEmpty || count != timeline.windowCount || current !in 0 until count) return false
        if (!container.downloads.isLoaded.value) return false
        // Repeat one would only find the same song again: walk the queue as with repeat off.
        val repeat = if (player.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else player.repeatMode
        val shuffle = player.shuffleModeEnabled
        val target = PlaybackOfflineSkip.nextPlayableIndex(
            current = current,
            count = count,
            next = { index -> timeline.getNextWindowIndex(index, repeat, shuffle) },
            playable = { index -> playsWithoutServer(player.getMediaItemAt(index)) },
        )
        if (target == PlaybackOfflineSkip.NONE) return false
        Log.i(TAG, "Server out of reach: moving on to the next song that plays offline")
        recovery.reset()
        errorSkips = 0
        player.seekTo(target, 0L)
        player.prepare()
        player.play()
        return true
    }

    /** True for an on-device song or a completed download (in-memory index, main-safe); false for stations. */
    private fun playsWithoutServer(item: MediaItem): Boolean {
        if (MediaItemFactory.isRadio(item)) return false
        val ref = MediaItemFactory.songRef(item) ?: return false
        if (ref.sourceId == LOCAL_SOURCE_ID) return true
        return container.downloads.isCompleted(ref.sourceId, ref.songId)
    }

    /** The phone is offline, or the item's server is known to be unreachable (its library serves from downloads). */
    private fun serverOutOfReach(item: MediaItem): Boolean {
        if (!container.network.isOnline.value) return true
        val ref = MediaItemFactory.songRef(item) ?: return false
        val source = runCatching { container.sources.get(ref.sourceId) }.getOrNull()
        return (source as? OfflineAwareSource)?.servingFromDownloads?.value == true
    }

    private fun restartAtLiveEdge() {
        if (liveEdgeRestarts >= MAX_LIVE_EDGE_RESTARTS) return
        liveEdgeRestarts++
        // Like skipFailedTrack: let the error finish dispatching first.
        serviceScope.launch(Dispatchers.Main) {
            if (player.playerError == null) return@launch
            player.seekToDefaultPosition()
            player.prepare()
        }
    }

    private fun skipFailedTrack() {
        if (errorSkips >= MAX_ERROR_SKIPS || !player.hasNextMediaItem()) return
        errorSkips++
        // Let the error finish dispatching to every listener before changing the playlist position.
        serviceScope.launch(Dispatchers.Main) {
            if (player.playerError == null || !player.hasNextMediaItem()) return@launch
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }
    }

    private fun refreshMediaButtons() {
        if (!::session.isInitialized) return
        val buttons = buildMediaButtons()
        if (buttons == mediaButtons) return
        mediaButtons = buttons
        session.setMediaButtonPreferences(buttons)
    }

    /** The heart for the current song, only when its source supports starring (never for radio stations). */
    private fun buildMediaButtons(): List<CommandButton> {
        val item = player.currentMediaItem ?: return emptyList()
        val ref = MediaItemFactory.songRef(item) ?: return emptyList()
        val canStar = attempt { container.sources.get(ref.sourceId)?.capabilities?.starring == true }
            .getOrDefault(false)
        if (!canStar) return emptyList()
        val starred = item.mediaMetadata.extras?.getBoolean(MediaItemFactory.EXTRA_STARRED) == true
        return listOf(heartButton(starred))
    }

    private fun heartButton(starred: Boolean): CommandButton =
        CommandButton.Builder(if (starred) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setDisplayName(getString(if (starred) R.string.playback_unstar else R.string.playback_star))
            .setCustomIconResId(if (starred) R.drawable.ic_auto_favorite else R.drawable.ic_auto_favorite_border)
            .setSessionCommand(PlaybackCommands.TOGGLE_STAR)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    /**
     * Toggles the star of the current song. The UI updates at once (metadata replaced in place, same URI, so
     * playback is not interrupted) and is reverted if the source rejects the change.
     *
     * One change per song at a time: a second tap while the first is on its way is refused with
     * [SessionError.ERROR_INVALID_STATE]. Two requests in flight could reach the server in either order (leaving it
     * opposite to what is shown), and a failed one would roll back to a state that was never confirmed.
     */
    private suspend fun toggleStar(controller: MediaSession.ControllerInfo): SessionResult {
        val item = player.currentMediaItem ?: return SessionResult(SessionError.ERROR_INVALID_STATE)
        val ref = MediaItemFactory.songRef(item) ?: return SessionResult(SessionError.ERROR_NOT_SUPPORTED)
        val wasStarred = item.mediaMetadata.extras?.getBoolean(MediaItemFactory.EXTRA_STARRED) == true
        if (!starsInFlight.add(item.mediaId)) return SessionResult(SessionError.ERROR_INVALID_STATE)

        try {
            return attempt {
                val source = container.sources.require(ref.sourceId)
                if (!source.capabilities.starring) return SessionResult(SessionError.ERROR_NOT_SUPPORTED)
                applyStarred(item.mediaId, !wasStarred)
                source.setStarred(StarTarget.SONG, ref.songId, !wasStarred)
            }.fold(
                onSuccess = { SessionResult(SessionResult.RESULT_SUCCESS) },
                onFailure = { error ->
                    Log.w(TAG, "Toggling star failed", error)
                    applyStarred(item.mediaId, wasStarred)
                    val sessionError = SessionError(SessionError.ERROR_IO, getString(R.string.playback_error_star_failed))
                    session.sendError(controller, sessionError)
                    SessionResult(sessionError)
                },
            )
        } finally {
            starsInFlight.remove(item.mediaId)
        }
    }

    /** Updates the starred flag of every queue entry of [mediaId] without touching its URI. */
    private fun applyStarred(mediaId: String, starred: Boolean) {
        for (index in 0 until player.mediaItemCount) {
            val entry = player.getMediaItemAt(index)
            if (entry.mediaId != mediaId) continue
            val extras = Bundle(entry.mediaMetadata.extras ?: Bundle.EMPTY).apply {
                putBoolean(MediaItemFactory.EXTRA_STARRED, starred)
            }
            val metadata = entry.mediaMetadata.buildUpon().setExtras(extras).build()
            player.replaceMediaItem(index, entry.buildUpon().setMediaMetadata(metadata).build())
        }
        refreshMediaButtons()
    }

    /**
     * A play request from the phone UI ([PlayRequests]): resolves it first, and only then replaces the queue (shuffle
     * off: the list is already in play order) and starts playing. On failure the queue is left alone and the Italian
     * reason goes back in the result, which the phone shows.
     */
    private suspend fun playRequest(args: Bundle): SessionResult {
        val request = PlayRequests.requestItem(args) ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
        val generation = ++playGeneration
        val resolved = try {
            resolver.resolveSet(listOf(request), C.INDEX_UNSET, C.TIME_UNSET)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Play request failed", e)
            return SessionResult(describeFailure(this, e).toSessionError())
        }
        // Something else replaced the queue while this one was resolving: the later request wins. INFO_CANCELLED is
        // positive (not an error), so the phone shows nothing for the superseded request.
        if (generation != playGeneration) return SessionResult(SessionError.INFO_CANCELLED)
        val queue = resolved.queue
        player.shuffleModeEnabled = false
        // Before the items, as for controllers (see onQueueReplaced).
        onQueueReplaced(resolved)
        if (queue.startIndex == C.INDEX_UNSET) {
            player.setMediaItems(queue.mediaItems, /* resetPosition = */ true)
        } else {
            player.setMediaItems(queue.mediaItems, queue.startIndex, queue.startPositionMs)
        }
        player.prepare()
        player.play()
        return SessionResult(SessionResult.RESULT_SUCCESS)
    }

    /** Runs a play request; on failure tells the requesting controller (Android Auto shows the message). */
    private suspend fun <T> resolveOrReport(controller: MediaSession.ControllerInfo, block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Play request from ${controller.packageName} failed", e)
            session.sendError(controller, describeFailure(this, e).toSessionError())
            throw e
        }

    /**
     * A media button started the service in the foreground, but playback resumption found nothing to play. Android
     * kills an app whose foreground service never calls startForeground, so enter the foreground with a silent
     * placeholder notification (deferred: never actually shown) and leave it at once, as Media3 does for its own
     * start intents.
     */
    private fun abandonButtonStart() {
        if (!buttonStartPending || isPlaybackOngoing) return
        buttonStartPending = false
        try {
            val channel = notificationProvider.notificationChannelInfo
            Util.ensureNotificationChannel(getSystemService(NotificationManager::class.java), channel.id, channel.name)
            val notification = NotificationCompat.Builder(this, channel.id)
                .setSmallIcon(R.drawable.ic_stat_raspify)
                .setContentTitle(getString(R.string.playback_error_no_queue))
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
                .build()
            Util.setForegroundServiceNotification(
                this,
                STOP_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                FOREGROUND_SERVICE_TYPE_NAME,
            )
            Util.stopForeground(this, /* removeNotification = */ true)
        } catch (e: IllegalStateException) {
            // Not allowed into the foreground (Android 12+ background restrictions): then nothing is expected of us.
            Log.w(TAG, "Could not enter the foreground to stop cleanly", e)
        } finally {
            stopSelf()
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Session callback

    private inner class SessionCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(PlaybackCommands.TOGGLE_STAR)
                .apply {
                    if (isOwnApp(controller)) {
                        add(PlayRequests.COMMAND)
                        add(PlaybackCommands.EXIT)
                        add(PlaybackCommands.STOP_ENDLESS_SHUFFLE)
                    }
                }
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(sessionCommands)
                .setMediaButtonPreferences(mediaButtons)
                .setSessionExtras(sessionExtras())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> = when (customCommand.customAction) {
            PlaybackCommands.ACTION_TOGGLE_STAR -> serviceScope.future { toggleStar(controller) }
            PlayRequests.ACTION -> if (isOwnApp(controller)) {
                serviceScope.future { playRequest(args) }
            } else {
                Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            PlaybackCommands.ACTION_EXIT -> ownAppOnly(controller) { lifecyclePolicy.onExitRequested() }
            PlaybackCommands.ACTION_STOP_ENDLESS_SHUFFLE -> ownAppOnly(controller) { endlessShuffle.stop() }
            else -> Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = serviceScope.future {
            resolveOrReport(controller) { resolver.resolveAdd(mediaItems).toMutableList() }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = serviceScope.future {
            playGeneration++
            val resolved = resolveOrReport(controller) { resolver.resolveSet(mediaItems, startIndex, startPositionMs) }
            // A song tapped in Android Auto, a voice request or an action expands into a list that is already in play
            // order (the shuffle actions are shuffled in advance). A shuffle mode left on from the phone or a restored
            // queue must not reorder it: the car has no shuffle button to turn it off. Media3 applies the items only
            // after this future completes, so they are never reordered; a failed request leaves shuffle untouched.
            if (resolver.isExpandedRequest(mediaItems)) player.shuffleModeEnabled = false
            onQueueReplaced(resolved)
            resolved.queue
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = serviceScope.future {
            try {
                val saved = queueStore.load()
                    ?: throw PlayRequestException(getString(R.string.playback_error_no_queue))
                val resolved = try {
                    resolver.resolveSaved(saved)
                } catch (e: PlayRequestException) {
                    // Nothing in it can be played any more (e.g. its server was removed).
                    queueStore.discard()
                    throw e
                }
                if (isForPlayback) {
                    player.shuffleModeEnabled = saved.shuffle
                    player.repeatMode = saved.repeatMode
                    buttonStartPending = false
                    endlessShuffle.restore(saved.endlessSourceId)
                }
                resolved
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // After Media3 has handled the failure (it then tries to play the empty player).
                if (isForPlayback && buttonStartPending) serviceScope.launch(Dispatchers.Main) { abandonButtonStart() }
                throw e
            }
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(tree.root(params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceScope.future {
            tree.children(parentId, page, pageSize)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = serviceScope.future { tree.item(mediaId) }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = serviceScope.future {
            val count = tree.search(query)
            session.notifySearchResultChanged(browser, query, count, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceScope.future {
            tree.searchResult(query, page, pageSize)
        }

        private fun isOwnApp(controller: MediaSession.ControllerInfo): Boolean = controller.packageName == packageName

        /** Runs [action] (main thread) for the app's own controller; refuses every other one. */
        private fun ownAppOnly(controller: MediaSession.ControllerInfo, action: () -> Unit): ListenableFuture<SessionResult> {
            if (!isOwnApp(controller)) return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            action()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private companion object {
        const val TAG = "PlaybackService"
        const val MAX_ERROR_SKIPS = 3

        /** How long an item that needs the server may stay stuck offline before a downloaded song plays instead. */
        const val OFFLINE_SKIP_GRACE_MS = 25_000L

        /** Restarts at the live edge in a row before a live stream's error is left showing. */
        const val MAX_LIVE_EDGE_RESTARTS = 3

        /** Retries of a song the server answered with a 5xx status before it is skipped. */
        const val MAX_SERVER_RETRIES = 3

        /** Load attempts after the first before a song fails (ExoPlayer's default is 3). */
        const val LOAD_RETRY_COUNT = 2

        /** Connect timeout for streams (API calls use the app client's 15 s). */
        const val STREAM_CONNECT_TIMEOUT_S = 8L

        /** Browse recovery: first wait, then doubled up to the maximum. */
        const val BROWSE_RETRY_FIRST_MS = 15_000L
        const val BROWSE_RETRY_MAX_MS = 120_000L

        /** Placeholder notification of [abandonButtonStart]; Media3 uses 1001 for its own and reserves 20938. */
        const val STOP_NOTIFICATION_ID = 1002
        const val FOREGROUND_SERVICE_TYPE_NAME = "mediaPlayback"
    }
}
