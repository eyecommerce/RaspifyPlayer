@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * The player as the media session shows it to every controller (Android Auto, the notification, Bluetooth, the
 * phone UI). The service itself keeps using the ExoPlayer directly. Differences:
 *
 *  - errors carry an Italian message ([playbackErrorMessageRes]). Android Auto shows the session's error message as
 *    it is, and ExoPlayer's own messages are technical English ("Source error"). The translated error is cached per
 *    original error: Media3 compares errors to tell controllers about a new one, and a fresh copy on every read would
 *    look like a new error each time;
 *  - a song whose stream announces neither its length nor its duration (a transcode from a server that does not send
 *    `X-Content-Duration`) is not reported as live content when the library knows its duration. Otherwise Android
 *    Auto and the system media controls get no position, so they show no progress and cannot seek. An internet radio
 *    station ([MediaItemFactory.isRadio]) is always live: no seek bar anywhere, whatever its stream reports;
 *  - [onControllerPrepare] runs when a controller asks to prepare the player (for example "play" after an error), so
 *    the service can start its automatic retries afresh.
 */
internal class SessionPlayer(
    private val context: Context,
    player: Player,
    private val onControllerPrepare: () -> Unit,
) : ForwardingPlayer(player) {

    private var original: PlaybackException? = null
    private var localized: PlaybackException? = null

    override fun getPlayerError(): PlaybackException? = localize(super.getPlayerError())

    override fun isCurrentMediaItemLive(): Boolean {
        val item = currentMediaItem
        if (MediaItemFactory.isRadio(item)) return true
        return super.isCurrentMediaItemLive() && (item?.mediaMetadata?.durationMs ?: 0L) <= 0L
    }

    override fun prepare() {
        onControllerPrepare()
        super.prepare()
    }

    private fun localize(error: PlaybackException?): PlaybackException? {
        if (error == null) return null
        if (error !== original) {
            original = error
            localized = PlaybackException(
                context.getString(playbackErrorMessageRes(error.errorCode)),
                error.cause,
                error.errorCode,
                error.extras,
            )
        }
        return localized
    }
}
