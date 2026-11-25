@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSessionService
import com.raspify.player.AppEvent
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * "Close when done": the app must not linger in the background once the user is done.
 *  - Android Auto disconnect (`closeOnCarDisconnect`): on a PROJECTION -> NOT_CONNECTED transition of
 *    `androidx.car.app.connection.CarConnection(context).type` (a LiveData, observed forever on the main thread
 *    from [attach]): pause, `queueStore.saveNow()`, `service.pauseAllPlayersAndStopSelf()` (service stopped,
 *    notification removed) and `emitAppEvent(AppEvent.FinishUi)`. The next connection resumes through playback
 *    resumption;
 *  - swipe-away in phone-only use (`closeOnTaskRemoved`): see [onTaskRemoved];
 *  - "Esci" ([onExitRequested], the `PlaybackCommands.EXIT` command): pause, save, stop, finish the UI.
 *
 * How the service drives it (main thread): [attach] at the end of `onCreate`, [onTaskRemoved] first thing in
 * `onTaskRemoved`, [onExitRequested] for `PlaybackCommands.EXIT` (sent only by the app itself), [release] in
 * `onDestroy`. The settings are kept from a collector in [scope], so [onTaskRemoved] answers synchronously.
 *
 * @param service the playback service (`pauseAllPlayersAndStopSelf`).
 * @param player the ExoPlayer.
 * @param queueStore saves the queue before stopping.
 * @param settings `closeOnCarDisconnect`, `closeOnTaskRemoved`.
 * @param emitAppEvent sends app events (`AppContainer.emitAppEvent`).
 * @param scope the service's main-thread scope.
 */
class AppLifecyclePolicy(
    private val service: MediaSessionService,
    private val player: Player,
    private val queueStore: QueueStore,
    private val settings: SettingsRepository,
    private val emitAppEvent: (AppEvent) -> Unit,
    private val scope: CoroutineScope,
) {
    /** The latest settings, or null until the first value was read. Main thread only. */
    private var latestSettings: AppSettings? = null

    private var settingsJob: Job? = null

    /** A car-disconnect close waiting for the settings to be read (only before the first settings value). */
    private var pendingCarClose: Job? = null

    private val carTracker = AppLifecycleCarTracker()

    private var carType: LiveData<Int>? = null

    private val carObserver = Observer<Int?> { type -> onCarConnectionType(type) }

    private var attached = false

    /** Starts observing the car connection and the settings. Main thread; a second call does nothing. */
    fun attach() {
        if (attached) return
        attached = true
        settingsJob = scope.launch {
            try {
                settings.flow.collect { latestSettings = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The repository falls back to defaults by itself; this is only a last resort.
                Log.w(TAG, "Settings unavailable for the lifecycle policy", e)
            }
        }
        try {
            val live = CarConnection(service.applicationContext).type
            live.observeForever(carObserver)
            carType = live
        } catch (e: Exception) {
            // No car library support on this device: the car state stays unknown (the default swipe-away behaviour).
            Log.w(TAG, "Car connection unavailable", e)
        }
    }

    /**
     * The app was swiped away from Recents. Returns true when the policy handled it: with `closeOnTaskRemoved` on
     * and no car connected it pauses, saves and stops the service even while playing; with a car connected it
     * changes nothing (the music in the car never stops). Returns false (the service applies its default rule: keep
     * playing if playing, otherwise stop) when the setting is off, or the car state or the settings are not known
     * yet.
     */
    fun onTaskRemoved(): Boolean {
        val action = AppLifecycleRules.onTaskRemoved(latestSettings?.closeOnTaskRemoved, carTracker.carState)
        return when (action) {
            AppLifecycleTaskRemovedAction.CLOSE -> {
                close(reason = "task removed")
                true
            }
            AppLifecycleTaskRemovedAction.KEEP_PLAYING -> true
            AppLifecycleTaskRemovedAction.DEFAULT -> false
        }
    }

    /** "Esci" from the phone UI: pause, save, stop the service and ask the UI to finish. */
    fun onExitRequested() {
        close(reason = "exit")
    }

    /** Stops observing (service destroyed). Main thread; safe to call more than once or without [attach]. */
    fun release() {
        try {
            carType?.removeObserver(carObserver)
        } catch (e: Exception) {
            Log.w(TAG, "Could not stop observing the car connection", e)
        }
        carType = null
        carTracker.reset()
        settingsJob?.cancel()
        settingsJob = null
        pendingCarClose?.cancel()
        pendingCarClose = null
        attached = false
    }

    /** A value of `CarConnection.type` (main thread). */
    private fun onCarConnectionType(type: Int?) {
        if (!carTracker.onType(type)) return
        // Android Auto just disconnected.
        val known = latestSettings
        if (known != null) {
            if (known.closeOnCarDisconnect) close(reason = "car disconnected")
            return
        }
        // Settings not read yet (the service was created a moment ago): read them once, then decide.
        if (pendingCarClose?.isActive == true) return
        pendingCarClose = scope.launch {
            val current = try {
                settings.current()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Settings unavailable, using the defaults", e)
                AppSettings()
            }
            pendingCarClose = null
            // A newer car connection may have arrived meanwhile: only close if the car is still gone.
            if (current.closeOnCarDisconnect && carTracker.carState == AppLifecycleCarState.NOT_CONNECTED) {
                close(reason = "car disconnected")
            }
        }
    }

    /**
     * Pauses, saves the queue, stops the service (removing the notification) and asks the UI to finish. Each step
     * runs even when an earlier one failed. Main thread.
     */
    private fun close(reason: String) {
        Log.i(TAG, "Closing the app: $reason")
        pendingCarClose?.cancel()
        pendingCarClose = null
        runStep("pause") { player.pause() }
        runStep("save queue") { queueStore.saveNow() }
        runStep("stop service") { service.pauseAllPlayersAndStopSelf() }
        runStep("finish UI") { emitAppEvent(AppEvent.FinishUi) }
    }

    private inline fun runStep(name: String, step: () -> Unit) {
        try {
            step()
        } catch (e: Exception) {
            Log.w(TAG, "Closing step failed: $name", e)
        }
    }

    private companion object {
        const val TAG = "AppLifecyclePolicy"
    }
}
