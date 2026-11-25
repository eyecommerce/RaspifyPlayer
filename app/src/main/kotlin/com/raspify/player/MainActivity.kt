package com.raspify.player

import android.Manifest
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.raspify.player.ui.AppRoot
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.theme.RaspifyTheme
import kotlinx.coroutines.launch

/**
 * The single activity of the phone UI. It hosts [AppRoot] inside [RaspifyTheme] (driven by the user
 * settings), provides the [AppContainer] to the composition, connects the player controller while visible,
 * asks for the notification permission once on Android 13+ and forwards voice "play X" requests
 * (`MEDIA_PLAY_FROM_SEARCH`) to the player.
 *
 * It also closes itself on [AppEvent.FinishUi] (the app is exiting), for as long as it exists, even while stopped
 * in the background.
 */
class MainActivity : ComponentActivity() {

    private val container: AppContainer
        get() = (application as RaspifyApp).container

    /** The playback notification still works without it (media sessions are exempt); nothing to do on denial. */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val appContainer = container
        setContent {
            // The app-lived settings state: after the first read of the process it already holds the saved theme, so
            // a recreation (rotation) composes the right theme and accent on its first frame. Only on a cold start,
            // until the settings file is read, is nothing composed: the dark window background shows meanwhile,
            // instead of a frame of the default theme.
            val saved by appContainer.settingsState.collectAsStateWithLifecycle()
            val settings = saved
            if (settings != null) {
                CompositionLocalProvider(LocalAppContainer provides appContainer) {
                    RaspifyTheme(
                        themeMode = settings.themeMode,
                        dynamicColor = settings.dynamicColor,
                        artworkTheming = settings.artworkTheming,
                        accentColor = settings.accentColor,
                    ) {
                        AppRoot()
                    }
                }
            }
        }
        observeAppEvents()

        if (savedInstanceState == null) {
            requestNotificationPermissionOnce()
            handlePlayFromSearch(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePlayFromSearch(intent)
    }

    override fun onStart() {
        super.onStart()
        container.player.connect()
    }

    /**
     * When the activity really goes away (back out, swipe-away, `finish()`; not a rotation), release the app's own
     * controller: a bound service is not destroyed by `stopSelf()`, so after "close when done" stopped it, this
     * connection would otherwise keep it alive and its `onDestroy` (queue saved, player released) would never run.
     * Playback in the started foreground service is unaffected, and [onStart] reconnects next time.
     */
    override fun onDestroy() {
        if (isFinishing) container.player.disconnect()
        super.onDestroy()
    }

    /**
     * [AppEvent.FinishUi]: the app is closing. Drop the player connection (it would keep the stopped service bound)
     * and finish. Collected while the activity exists (not only while started): the event may come while the
     * activity is in the background, e.g. when Android Auto disconnects.
     */
    private fun observeAppEvents() {
        lifecycleScope.launch {
            container.appEvents.collect { event ->
                when (event) {
                    AppEvent.FinishUi -> {
                        container.player.disconnect()
                        finish()
                    }
                }
            }
        }
    }

    /**
     * "Ok Google, play X on Raspify" (`MEDIA_PLAY_FROM_SEARCH`, also how Android Auto learns that the app
     * supports voice search): the playback service searches the active source and plays the best match.
     * Only the known string hints are forwarded, so nothing foreign is parceled into the session.
     *
     * A task reopened from Recents (or restarted after a reboot, an update or a force stop) is relaunched with its
     * original intent: when that was a voice request, it is an old one, and replaying it would replace whatever is
     * playing now. The system marks such relaunches with [Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY].
     */
    private fun handlePlayFromSearch(intent: Intent?) {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        val query = intent.getStringExtra(SearchManager.QUERY).orEmpty()
        val hints = Bundle()
        VOICE_HINT_KEYS.forEach { key -> intent.getStringExtra(key)?.let { hints.putString(key, it) } }
        container.player.playFromSearch(query, hints)
    }

    /**
     * Asks for POST_NOTIFICATIONS on Android 13+ only while the system would still show the dialog for the
     * first time: once the user answered (rationale state), it is never asked again from here.
     */
    private fun requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val granted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        if (!granted && !shouldShowRequestPermissionRationale(permission)) {
            notificationPermissionLauncher.launch(permission)
        }
    }

    private companion object {
        /** Structured voice-search extras; the playback service's resolver reads focus, album and artist. */
        val VOICE_HINT_KEYS = listOf(
            MediaStore.EXTRA_MEDIA_FOCUS,
            MediaStore.EXTRA_MEDIA_ALBUM,
            MediaStore.EXTRA_MEDIA_ARTIST,
            MediaStore.EXTRA_MEDIA_TITLE,
            MediaStore.EXTRA_MEDIA_GENRE,
        )
    }
}
