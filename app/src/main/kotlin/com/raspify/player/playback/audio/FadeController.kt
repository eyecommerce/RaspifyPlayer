@file:OptIn(UnstableApi::class)

package com.raspify.player.playback.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.playback.MediaItemFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Fade transitions: on natural transitions it fades the last N seconds out and the next
 * song in over N seconds; a manual skip (or a new queue) only fades in over min(N, 1 s). "Non sfumare tra brani dello
 * stesso album" (`fadeSkipSameAlbum`) keeps gapless albums intact. Radio items are never faded. The rules are in
 * [FadePolicy].
 *
 * It owns `player.volume` of the ExoPlayer (never the session wrapper); nothing else sets it
 * (ReplayGain is applied in the audio sink, not through the volume). With fades off the volume is 1.
 *
 * The volume is a function of the playback position (see [FadePolicy]): pausing mid-fade holds it, resuming carries
 * on, a seek inside the song ends a running fade-in and moves the fade-out to the new position, and a transition to
 * another item always recomputes it. While playing with fades on, a main-thread tick updates it every 50 ms during a
 * fade and about once a second otherwise; it does not run while paused or with fades off.
 *
 * How the service drives it (main thread): [attach] once in `onCreate`, [onMediaItemTransition] from the service's
 * player listener, [release] in `onDestroy` (the volume goes back to 1 there).
 *
 * @param player the ExoPlayer.
 * @param settings the fade settings.
 * @param scope the service's main-thread scope.
 */
class FadeController(
    private val player: ExoPlayer,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private var fadeMs = 0
    private var skipSameAlbum = true
    private var attached = false
    private var settingsJob: Job? = null
    private var tickJob: Job? = null

    /** The item of the last transition, the "previous" one at the next natural transition. */
    private var lastItem: MediaItem? = null

    /** The running fade-in of the current item (0 = none) and the position it started from. */
    private var fadeInMs = 0L
    private var fadeInAnchorMs = 0L

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = refresh()

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val seek = reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            // A seek inside the song ends its fade-in (a seek to another item gets its own one in the transition).
            if (seek && oldPosition.mediaItemIndex == newPosition.mediaItemIndex) fadeInMs = 0L
            refresh()
        }
    }

    /** Starts observing the settings and the player. */
    fun attach() {
        if (attached) return
        attached = true
        lastItem = player.currentMediaItem
        player.addListener(listener)
        settingsJob = scope.launch {
            settings.flow
                .map { it.fadeDurationMs to it.fadeSkipSameAlbum }
                .distinctUntilChanged()
                .collect { (ms, skip) ->
                    fadeMs = ms.coerceAtLeast(0)
                    skipSameAlbum = skip
                    if (fadeMs == 0) fadeInMs = 0L else if (fadeInMs > fadeMs) fadeInMs = fadeMs.toLong()
                    refresh()
                }
        }
        refresh()
    }

    /** Forwarded from the service's player listener: decides the fade-in of the item just reached. */
    fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (!attached) return
        val previous = lastItem
        lastItem = mediaItem
        val transition = when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> FadeTransition.NATURAL
            else -> FadeTransition.MANUAL // SEEK (skip, queue pick) and PLAYLIST_CHANGED (new or restored queue)
        }
        fadeInMs = FadePolicy.fadeInMs(transition, fadeMs, skipSameAlbum, previous?.let(::fadeItem), mediaItem?.let(::fadeItem))
        fadeInAnchorMs = player.currentPosition.coerceAtLeast(0L)
        refresh()
    }

    /** Stops fading and puts the volume back to 1. */
    fun release() {
        if (!attached) return
        attached = false
        settingsJob?.cancel()
        settingsJob = null
        stopTicking()
        player.removeListener(listener)
        fadeInMs = 0L
        setVolume(1f)
    }

    /** Applies the volume for now and starts or stops the tick. */
    private fun refresh() {
        if (!attached) return
        val state = currentState()
        setVolume(state.volume)
        if (fadeMs > 0 && player.isPlaying) startTicking() else stopTicking()
    }

    private fun startTicking() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (isActive && attached) {
                val state = currentState()
                setVolume(state.volume)
                if (fadeMs <= 0 || !player.isPlaying) break
                delay(state.nextDelayMs)
            }
        }
    }

    private fun stopTicking() {
        tickJob?.cancel()
        tickJob = null
    }

    /** The volume the position calls for, and when to look again. */
    private class FadeState(val volume: Float, val nextDelayMs: Long)

    private fun currentState(): FadeState {
        val item = player.currentMediaItem
        if (fadeMs <= 0 || item == null || MediaItemFactory.isRadio(item)) {
            return FadeState(1f, FadePolicy.TICK_IDLE_MS)
        }
        val position = player.currentPosition.coerceAtLeast(0L)
        val duration = player.duration.let { if (it == C.TIME_UNSET || it <= 0L) 0L else it }
        val current = fadeItem(item)
        val fadeIn = FadePolicy.capToDuration(fadeInMs, duration)
        val elapsed = position - fadeInAnchorMs
        val fadeOut = FadePolicy.fadeOutMs(fadeMs, skipSameAlbum, current, nextItem()?.let(::fadeItem), duration)
        val volume = FadePolicy.fadeInGain(elapsed, fadeIn) * FadePolicy.fadeOutGain(position, duration, fadeOut)
        val fadeInRemaining = if (fadeIn > 0L) fadeIn - elapsed else 0L
        if (fadeIn > 0L && elapsed >= fadeIn) fadeInMs = 0L // Over: no fast ticking for it any more.
        val delayMs = FadePolicy.nextTickDelayMs(position, duration, fadeOut, fadeInRemaining, player.playbackParameters.speed)
        return FadeState(volume, delayMs)
    }

    /** The item a natural transition would reach next (the same one with repeat-one), or null at the end. */
    private fun nextItem(): MediaItem? {
        if (player.repeatMode == Player.REPEAT_MODE_ONE) return player.currentMediaItem
        val index = player.nextMediaItemIndex
        if (index == C.INDEX_UNSET || index !in 0 until player.mediaItemCount) return null
        return player.getMediaItemAt(index)
    }

    private fun fadeItem(item: MediaItem): FadeItem {
        val extras = item.mediaMetadata.extras
        val album = AlbumKey.of(
            extras?.getString(MediaItemFactory.EXTRA_SOURCE_ID),
            extras?.getString(MediaItemFactory.EXTRA_ALBUM_ID),
        )
        return FadeItem(isRadio = MediaItemFactory.isRadio(item), album = album)
    }

    private fun setVolume(volume: Float) {
        val target = if (volume.isFinite()) volume.coerceIn(0f, 1f) else 1f
        val now = player.volume
        if (now == target) return
        // Small steps are skipped, but the ends of a fade (silence, full volume) are always reached exactly.
        if (abs(now - target) > VOLUME_EPSILON || target == 0f || target == 1f) player.volume = target
    }

    private companion object {
        const val VOLUME_EPSILON = 0.002f
    }
}
