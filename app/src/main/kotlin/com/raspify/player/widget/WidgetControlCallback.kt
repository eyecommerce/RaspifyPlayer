package com.raspify.player.widget

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.raspify.player.playback.PlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The widget's previous/next buttons (and play/pause while the service runs without a saved queue), run by Glance
 * from its action broadcast receiver. Media3's media button receiver drops every key but "play" on API 26+,
 * so these connect a [MediaController] to [PlaybackService], send the command on the main thread
 * and release the controller.
 *
 * Glance creates this class by reflection from its name: it must stay a public top-level class with a public no-arg
 * constructor. The command travels in the action parameters ([COMMAND], a [WidgetCommand] name).
 *
 * When the session has nothing to play (the service was gone and binding created an empty one) the widget is set
 * back to its stopped look, which offers only play (resumption through the media button receiver).
 */
class WidgetControlCallback : ActionCallback {

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val command = WidgetCommand.parse(parameters.get(COMMAND)) ?: return
        val app = context.applicationContext
        val sent = try {
            withContext(Dispatchers.Main) { send(app, command) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Widget command $command failed", e)
            false
        }
        if (!sent) WidgetStateStore.pushStopped(app)
    }

    /** Connects, sends [command] and releases the controller; false when nothing could be done. Main thread. */
    private suspend fun send(context: Context, command: WidgetCommand): Boolean {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        try {
            val controller = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { future.await() } ?: return false
            if (controller.mediaItemCount == 0) return false
            when (command) {
                WidgetCommand.NEXT -> controller.seekToNext()
                WidgetCommand.PREVIOUS -> controller.seekToPrevious()
                WidgetCommand.PLAY_PAUSE -> togglePlayPause(controller)
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not reach the playback service", e)
            return false
        } finally {
            MediaController.releaseFuture(future)
        }
    }

    /** What the PLAY_PAUSE media key does: pause while playing, else (re)start playback. */
    private fun togglePlayPause(controller: MediaController) {
        val state = controller.playbackState
        if (showsPause(controller.playWhenReady, state, hasItems = true)) {
            controller.pause()
            return
        }
        if (state == Player.STATE_IDLE) controller.prepare()
        if (state == Player.STATE_ENDED) controller.seekToDefaultPosition()
        controller.play()
    }

    companion object {
        private const val TAG = "WidgetControl"
        private const val CONNECT_TIMEOUT_MS = 4_000L

        /** Action parameter: the [WidgetCommand] name to run. */
        val COMMAND = ActionParameters.Key<String>("raspify.widget.command")
    }
}
