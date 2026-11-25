package com.raspify.player.data.source

import android.content.Context
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.data.downloads.DownloadsRepository
import com.raspify.player.data.downloads.OfflineAwareSource
import com.raspify.player.data.net.NetworkMonitor
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.ServerConfig
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.source.local.LocalSource
import com.raspify.player.data.source.subsonic.SubsonicSource
import com.raspify.player.data.source.subsonic.withStreamQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns every configured [MusicSource]: the built-in [LocalSource] plus one [SubsonicSource] per server.
 * The player and Android Auto resolve songs by source id through [get]/[require], so a queue keeps working
 * after the user switches the active source in the UI.
 *
 * Every server source is handed out wrapped in an [OfflineAwareSource], which serves browsing from the completed
 * downloads while the server cannot be reached. The on-device library is never wrapped.
 *
 * @param downloads the app's downloads, read lazily by the offline wrappers (never while this class is built).
 */
class SourceManager(
    context: Context,
    settings: SettingsRepository,
    private val http: OkHttpClient,
    private val network: NetworkMonitor,
    scope: CoroutineScope,
    private val downloads: () -> DownloadsRepository,
) {
    val local: LocalSource = LocalSource(context.applicationContext)

    private val serverCache = ConcurrentHashMap<String, Pair<ServerConfig, MusicSource>>()

    /**
     * The saved settings as a hot, app-lived state: null until DataStore delivered its first value, then always the
     * latest. Started with the process, so the UI can read the current settings synchronously (the theme and the
     * library layouts compose with the real values on the first frame after an activity recreation).
     */
    val settingsState: StateFlow<AppSettings?> =
        settings.flow.stateIn(scope, SharingStarted.Eagerly, null)

    /** Local source first, then servers in the order they were added. */
    val sources: StateFlow<List<MusicSource>> = settingsState
        .map { s -> listOf<MusicSource>(local) + s?.servers.orEmpty().map(::serverSource) }
        .stateIn(scope, SharingStarted.Eagerly, listOf(local))

    /** The source the phone UI browses. Falls back to [local] if the active server was removed. */
    val active: StateFlow<MusicSource> = settingsState
        .map { s -> s?.let { get(it.activeSourceId) } ?: local }
        .stateIn(scope, SharingStarted.Eagerly, local)

    /** Suspends until settings are loaded; call before [get] from cold paths (service start, Android Auto). */
    suspend fun awaitReady(): AppSettings = settingsState.filterNotNull().first()

    suspend fun activeSource(): MusicSource = get(awaitReady().activeSourceId) ?: local

    /** Resolves a source by id. Returns null for unknown ids or before settings loaded (see [awaitReady]). */
    fun get(sourceId: String): MusicSource? {
        if (sourceId == LOCAL_SOURCE_ID) return local
        val cfg = settingsState.value?.servers?.firstOrNull { it.id == sourceId } ?: return null
        return serverSource(cfg)
    }

    suspend fun require(sourceId: String): MusicSource {
        awaitReady()
        return get(sourceId) ?: throw SourceException("Sorgente non disponibile", SourceException.Reason.NOT_FOUND)
    }

    /**
     * [url], a server stream URL built earlier (e.g. when the queue was created, possibly on another network),
     * moved to the stream quality in force right now: Wi-Fi or mobile data, with the current settings. Any other
     * URI comes back unchanged. No I/O, safe on any thread (the player calls it when a song starts loading).
     */
    fun withCurrentQuality(url: String): String = withStreamQuality(url, currentQuality())

    /**
     * The one source for [cfg] (a [SubsonicSource] inside its [OfflineAwareSource]); a new one only when the
     * configuration changed. Every caller (phone UI, player, Android Auto) must get the same instance, because its
     * browse cache is cleared by starring, scrobbling and refreshes. So the check-and-create is atomic: [sources],
     * [active] and binder threads may all ask for the same server at the same moment on a cold start.
     */
    private fun serverSource(cfg: ServerConfig): MusicSource {
        serverCache[cfg.id]?.let { (old, src) -> if (old == cfg) return src }
        val entry = serverCache.compute(cfg.id) { _, current ->
            // The constructors do no I/O and never touch serverCache, so building them under the map's lock is fine.
            if (current != null && current.first == cfg) {
                current
            } else {
                cfg to OfflineAwareSource(SubsonicSource(cfg, http) { currentQuality() }, downloads, network)
            }
        }
        return checkNotNull(entry).second
    }

    private fun currentQuality(): StreamQuality {
        val s = settingsState.value ?: return StreamQuality()
        return if (network.isMeteredNow()) s.mobileQuality else s.wifiQuality
    }
}
