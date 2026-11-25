package com.raspify.player

import android.app.Application
import com.raspify.player.data.downloads.DownloadsRepository
import com.raspify.player.data.downloads.MediaCache
import com.raspify.player.data.net.NetworkMonitor
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.data.radio.RadioRepository
import com.raspify.player.data.source.SourceManager
import com.raspify.player.playback.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Manual dependency container (no DI framework). One instance per process, owned by [RaspifyApp].
 * UI code reaches it through `LocalAppContainer`; the service through `(application as RaspifyApp).container`.
 *
 * The [mediaCache], [downloads] and [radio] repositories are created lazily, on first use, so the UI, the playback
 * service and the artwork provider share one instance each, and a process started only for the artwork provider
 * or a broadcast does not build them. Their constructors must stay free of disk and network I/O: the first access
 * may come from the main thread (the service's `onCreate`, a composable).
 */
class AppContainer(val app: Application) {
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val settings = SettingsRepository(app)

    val network = NetworkMonitor(app)

    /** The stream cache and the download cache, and the player's data sources built on them. */
    val mediaCache: MediaCache by lazy { MediaCache(app, settings, okHttp) }

    /** Downloaded songs (the offline library) and the download actions. */
    val downloads: DownloadsRepository by lazy {
        DownloadsRepository(app, mediaCache, settings, network, sourcesProvider = { sources }, scope = appScope)
    }

    /** Server sources are wrapped in an offline-aware source that reads [downloads] lazily (never at construction). */
    val sources = SourceManager(app, settings, okHttp, network, appScope, downloads = { downloads })

    /**
     * The saved settings, hot and app-lived ([SourceManager.settingsState]): null only until the settings file was
     * first read after the process started. Prefer it to `settings.flow` in composables, so a recreation composes the
     * real values at once instead of defaults.
     */
    val settingsState: StateFlow<AppSettings?> get() = sources.settingsState

    /** Internet radio stations: the active server's plus the user's own ("Le mie radio"). */
    val radio: RadioRepository by lazy { RadioRepository(app, sources, settings, appScope) }

    val player = PlayerConnection(app, appScope)

    private val events = MutableSharedFlow<AppEvent>(
        extraBufferCapacity = EVENT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** App-wide one-shot events (see [AppEvent]); not replayed to late collectors. */
    val appEvents: SharedFlow<AppEvent> = events.asSharedFlow()

    /** Sends [event] to the current collectors of [appEvents]. Never suspends or blocks; safe from any thread. */
    fun emitAppEvent(event: AppEvent) {
        events.tryEmit(event)
    }

    private companion object {
        const val EVENT_BUFFER = 8
    }
}
