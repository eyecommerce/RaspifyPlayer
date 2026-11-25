package com.raspify.player.data.prefs

import android.content.Context
import android.util.Log
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.core.model.RadioStation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID

data class ServerConfig(
    val id: String,
    val name: String,
    /** Base URL, e.g. "http://192.168.1.10:4533". No trailing slash, no "/rest". */
    val url: String,
    val username: String,
    val password: String,
    /** Send the password as `p=enc:<hex>` instead of token auth (very old servers / LDAP backends). */
    val legacyAuth: Boolean = false,
    /** Stable per-server salt so stream/cover URLs are stable (cacheable). */
    val salt: String,
)

enum class ThemeMode { SYSTEM, DARK, LIGHT }

/** [maxBitRateKbps] 0 = original quality. [format] null = no transcoding requested (raw). */
data class StreamQuality(val maxBitRateKbps: Int = 0, val format: String? = null)

/**
 * Everything the user configured. Every field has a safe default, used before anything is saved and whenever the
 * saved value is missing or unreadable. Read it through [SettingsRepository.flow]; change it only through the
 * repository's setters.
 */
data class AppSettings(
    val servers: List<ServerConfig> = emptyList(),
    val activeSourceId: String = LOCAL_SOURCE_ID,
    val themeMode: ThemeMode = ThemeMode.DARK,
    /** Material You wallpaper colors (Android 12+) instead of the Raspify brand palette. */
    val dynamicColor: Boolean = false,
    /** Tint now playing / detail screens with colors extracted from the artwork. */
    val artworkTheming: Boolean = true,
    val wifiQuality: StreamQuality = StreamQuality(),
    val mobileQuality: StreamQuality = StreamQuality(),
    val scrobbling: Boolean = true,

    // ---- Downloads and offline ----

    /** Download only on unmetered networks ("Scarica solo con Wi-Fi"). */
    val downloadWifiOnly: Boolean = true,
    /** Quality of downloaded songs; default the original file. */
    val downloadQuality: StreamQuality = StreamQuality(),
    /** Size of the stream cache (recently played songs) in MB, one of [STREAM_CACHE_SIZES_MB]. */
    val streamCacheMb: Int = DEFAULT_STREAM_CACHE_MB,

    // ---- Audio ----

    val eqEnabled: Boolean = false,
    /** A system preset index, or [EQ_PRESET_CUSTOM] to use [eqBandLevels]. */
    val eqPreset: Int = EQ_PRESET_CUSTOM,
    /** Custom level of each band in millibels; empty = all flat. Its size may differ from the device's band count. */
    val eqBandLevels: List<Int> = emptyList(),
    /** Bass boost strength, 0..[BASS_BOOST_MAX] (0 = off). */
    val bassBoost: Int = 0,
    val replayGainMode: ReplayGainMode = ReplayGainMode.OFF,
    /** ReplayGain preamp in dB, [REPLAY_GAIN_PREAMP_MIN_DB]..[REPLAY_GAIN_PREAMP_MAX_DB]. */
    val replayGainPreampDb: Float = 0f,
    /** Fade-out/fade-in length between songs in ms, 0 (off) .. [FADE_DURATION_MAX_MS]. */
    val fadeDurationMs: Int = 0,
    /** "Non sfumare tra brani dello stesso album": keeps gapless albums intact. */
    val fadeSkipSameAlbum: Boolean = true,

    // ---- UI customization ----

    /** Home sections in display order, each enabled or not; always lists every [HomeSectionKind] once. */
    val homeSections: List<HomeSectionSetting> = HomeSectionSetting.DEFAULTS,
    val accentColor: AccentColor = AccentColor.RASPBERRY,
    val albumGridSize: AlbumGridSize = AlbumGridSize.MEDIUM,
    val albumViewMode: LibraryViewMode = LibraryViewMode.GRID,
    val playlistViewMode: LibraryViewMode = LibraryViewMode.LIST,
    val nowPlayingStyle: NowPlayingStyle = NowPlayingStyle.BLURRED,
    val startTab: StartTab = StartTab.HOME,
    /** How albums look in Android Auto: cover grid (default) or list rows. Independent of the phone's toggle. */
    val autoAlbumViewMode: LibraryViewMode = LibraryViewMode.GRID,

    // ---- App lifecycle ----

    /** Stop playback and close the app when Android Auto disconnects. */
    val closeOnCarDisconnect: Boolean = true,
    /** Stop playback and close when the app is swiped away from Recents while no car is connected. */
    val closeOnTaskRemoved: Boolean = true,

    // ---- Radio ----

    /** "Le mie radio", in the user's order; every station has source id `CUSTOM_RADIO_SOURCE_ID`. */
    val customRadios: List<RadioStation> = emptyList(),
)

private const val TAG = "SettingsRepository"

private val Context.dataStore by preferencesDataStore(
    name = "settings",
    // A damaged file (storage errors) would fail every read, and the settings are read on every process start
    // (app, Android Auto, playback resumption): start over from the defaults instead of crashing forever.
    corruptionHandler = ReplaceFileCorruptionHandler { e ->
        Log.w(TAG, "Settings file unreadable, resetting to defaults", e)
        emptyPreferences()
    },
)

/**
 * The app settings, stored in DataStore. Every setter is main-safe (DataStore writes on its own IO thread) and
 * may throw [IOException] when the file cannot be written: callers on the UI report it instead of crashing.
 */
class SettingsRepository(context: Context) {
    private val store = context.applicationContext.dataStore

    /**
     * The saved settings, kept up to date. Never fails: this flow is collected app-wide from process start, where an
     * exception would crash the app. A damaged file is reset (see the corruption handler); any other read error is
     * retried briefly, then the defaults are emitted and the flow ends, so the app runs on defaults until restarted.
     */
    val flow: Flow<AppSettings> = store.data
        .retryWhen { cause, attempt ->
            val retry = cause is IOException && attempt < READ_RETRIES
            if (retry) delay(READ_RETRY_DELAY_MS)
            retry
        }
        .catch { e ->
            if (e !is IOException) throw e
            Log.w(TAG, "Unable to read settings, using defaults", e)
            emit(emptyPreferences())
        }
        .map { decodeSettings(it) }
        .distinctUntilChanged()

    suspend fun current(): AppSettings = flow.first()

    suspend fun upsertServer(config: ServerConfig) = store.edit { p ->
        val list = readServers(p).toMutableList()
        val i = list.indexOfFirst { it.id == config.id }
        if (i >= 0) list[i] = config else list += config
        p[KEY_SERVERS] = writeServers(list)
    }

    /** Removes a server; if it was active, falls back to the local source. */
    suspend fun removeServer(serverId: String) = store.edit { p ->
        p[KEY_SERVERS] = writeServers(readServers(p).filterNot { it.id == serverId })
        if (p[KEY_ACTIVE] == serverId) p[KEY_ACTIVE] = LOCAL_SOURCE_ID
    }

    suspend fun setActiveSource(sourceId: String) = store.edit { it[KEY_ACTIVE] = sourceId }

    suspend fun setThemeMode(mode: ThemeMode) = store.edit { it[KEY_THEME] = mode.name }

    suspend fun setDynamicColor(enabled: Boolean) = store.edit { it[KEY_DYNAMIC] = enabled }

    suspend fun setArtworkTheming(enabled: Boolean) = store.edit { it[KEY_ARTWORK_THEME] = enabled }

    suspend fun setWifiQuality(q: StreamQuality) = store.edit { writeQuality(it, KEY_WIFI_BITRATE, KEY_WIFI_FORMAT, q) }

    suspend fun setMobileQuality(q: StreamQuality) = store.edit { writeQuality(it, KEY_MOBILE_BITRATE, KEY_MOBILE_FORMAT, q) }

    suspend fun setScrobbling(enabled: Boolean) = store.edit { it[KEY_SCROBBLE] = enabled }

    // ---- Downloads and offline ----

    suspend fun setDownloadWifiOnly(enabled: Boolean) {
        store.edit { it[KEY_DOWNLOAD_WIFI_ONLY] = enabled }
    }

    suspend fun setDownloadQuality(q: StreamQuality) {
        store.edit { writeQuality(it, KEY_DOWNLOAD_BITRATE, KEY_DOWNLOAD_FORMAT, q) }
    }

    /** Stores [mb] (clamped to the accepted range; one of [STREAM_CACHE_SIZES_MB] is expected). */
    suspend fun setStreamCacheMb(mb: Int) {
        store.edit { it[KEY_STREAM_CACHE_MB] = SettingsCodec.sanitizeStreamCacheMb(mb) }
    }

    // ---- Audio ----

    suspend fun setEqEnabled(enabled: Boolean) {
        store.edit { it[KEY_EQ_ENABLED] = enabled }
    }

    /** Selects a system preset by index, or [EQ_PRESET_CUSTOM] for the custom band levels. */
    suspend fun setEqPreset(preset: Int) {
        store.edit { it[KEY_EQ_PRESET] = SettingsCodec.sanitizeEqPreset(preset) }
    }

    /** Stores custom band levels (millibels, one per band) and switches the preset to [EQ_PRESET_CUSTOM]. */
    suspend fun setEqBandLevels(levels: List<Int>) {
        store.edit {
            it[KEY_EQ_BANDS] = SettingsCodec.encodeBandLevels(levels)
            it[KEY_EQ_PRESET] = EQ_PRESET_CUSTOM
        }
    }

    suspend fun setBassBoost(strength: Int) {
        store.edit { it[KEY_BASS_BOOST] = SettingsCodec.sanitizeBassBoost(strength) }
    }

    /** "Ripristina": flat custom bands and no bass boost; the on/off switch is left as it is. */
    suspend fun resetEqualizer() {
        store.edit {
            it[KEY_EQ_PRESET] = EQ_PRESET_CUSTOM
            it.remove(KEY_EQ_BANDS)
            it[KEY_BASS_BOOST] = 0
        }
    }

    suspend fun setReplayGainMode(mode: ReplayGainMode) {
        store.edit { it[KEY_RG_MODE] = mode.name }
    }

    suspend fun setReplayGainPreampDb(db: Float) {
        store.edit { it[KEY_RG_PREAMP] = SettingsCodec.sanitizePreampDb(db) }
    }

    suspend fun setFadeDurationMs(ms: Int) {
        store.edit { it[KEY_FADE_MS] = SettingsCodec.sanitizeFadeDurationMs(ms) }
    }

    suspend fun setFadeSkipSameAlbum(enabled: Boolean) {
        store.edit { it[KEY_FADE_SKIP_SAME_ALBUM] = enabled }
    }

    // ---- UI customization ----

    /** Stores the Home order; duplicates are dropped and missing sections appended (see [AppSettings.homeSections]). */
    suspend fun setHomeSections(sections: List<HomeSectionSetting>) {
        store.edit { it[KEY_HOME_SECTIONS] = SettingsCodec.encodeHomeSections(sections) }
    }

    suspend fun setAccentColor(color: AccentColor) {
        store.edit { it[KEY_ACCENT] = color.name }
    }

    suspend fun setAlbumGridSize(size: AlbumGridSize) {
        store.edit { it[KEY_GRID_SIZE] = size.name }
    }

    suspend fun setAlbumViewMode(mode: LibraryViewMode) {
        store.edit { it[KEY_ALBUM_VIEW] = mode.name }
    }

    suspend fun setPlaylistViewMode(mode: LibraryViewMode) {
        store.edit { it[KEY_PLAYLIST_VIEW] = mode.name }
    }

    suspend fun setNowPlayingStyle(style: NowPlayingStyle) {
        store.edit { it[KEY_NOW_PLAYING_STYLE] = style.name }
    }

    suspend fun setStartTab(tab: StartTab) {
        store.edit { it[KEY_START_TAB] = tab.name }
    }

    suspend fun setAutoAlbumViewMode(mode: LibraryViewMode) {
        store.edit { it[KEY_AUTO_ALBUM_VIEW] = mode.name }
    }

    // ---- App lifecycle ----

    suspend fun setCloseOnCarDisconnect(enabled: Boolean) {
        store.edit { it[KEY_CLOSE_ON_CAR_DISCONNECT] = enabled }
    }

    suspend fun setCloseOnTaskRemoved(enabled: Boolean) {
        store.edit { it[KEY_CLOSE_ON_TASK_REMOVED] = enabled }
    }

    // ---- Radio ----

    /**
     * Adds [station] to "Le mie radio", or replaces the one with the same id (keeping its place). The station is
     * stored trimmed, with `CUSTOM_RADIO_SOURCE_ID` as source; give a new one an id from [newCustomRadioId].
     *
     * @throws IllegalArgumentException when the station has no id or name, or its stream URL is not http(s): the
     *   editor validates before saving.
     */
    suspend fun upsertCustomRadio(station: RadioStation) {
        val clean = requireNotNull(SettingsCodec.sanitizeCustomRadio(station)) { "Invalid radio station" }
        store.edit { p ->
            val list = SettingsCodec.decodeCustomRadios(p.safe(KEY_CUSTOM_RADIOS)).toMutableList()
            val i = list.indexOfFirst { it.id == clean.id }
            if (i >= 0) list[i] = clean else list += clean
            p[KEY_CUSTOM_RADIOS] = SettingsCodec.encodeCustomRadios(list)
        }
    }

    /** Removes the custom station [stationId]; nothing happens when there is none. */
    suspend fun removeCustomRadio(stationId: String) {
        store.edit { p ->
            val list = SettingsCodec.decodeCustomRadios(p.safe(KEY_CUSTOM_RADIOS)).filterNot { it.id == stationId }
            p[KEY_CUSTOM_RADIOS] = SettingsCodec.encodeCustomRadios(list)
        }
    }

    /** A fresh id for a new custom station. */
    fun newCustomRadioId(): String = "radio-" + UUID.randomUUID().toString().take(8)

    fun newServerId(): String = "srv-" + UUID.randomUUID().toString().take(8)

    fun newSalt(): String = randomSalt()

    private fun writeQuality(
        p: MutablePreferences,
        bitrateKey: Preferences.Key<Int>,
        formatKey: Preferences.Key<String>,
        q: StreamQuality,
    ) {
        p[bitrateKey] = q.maxBitRateKbps
        if (q.format == null) p.remove(formatKey) else p[formatKey] = q.format
    }

    private fun writeServers(list: List<ServerConfig>): String = JSONArray().apply {
        list.forEach { s ->
            put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("url", s.url)
                    .put("username", s.username)
                    .put("password", s.password)
                    .put("legacyAuth", s.legacyAuth)
                    .put("salt", s.salt),
            )
        }
    }.toString()

    internal companion object {
        private const val READ_RETRIES = 2L
        private const val READ_RETRY_DELAY_MS = 300L
        private const val LEGACY_FORMAT_OPUS = "opus"
        private const val FORMAT_MP3 = "mp3"

        val KEY_SERVERS = stringPreferencesKey("servers")
        val KEY_ACTIVE = stringPreferencesKey("active_source")
        val KEY_THEME = stringPreferencesKey("theme_mode")
        val KEY_DYNAMIC = booleanPreferencesKey("dynamic_color")
        val KEY_ARTWORK_THEME = booleanPreferencesKey("artwork_theming")
        val KEY_WIFI_BITRATE = intPreferencesKey("wifi_bitrate")
        val KEY_WIFI_FORMAT = stringPreferencesKey("wifi_format")
        val KEY_MOBILE_BITRATE = intPreferencesKey("mobile_bitrate")
        val KEY_MOBILE_FORMAT = stringPreferencesKey("mobile_format")
        val KEY_SCROBBLE = booleanPreferencesKey("scrobbling")

        val KEY_DOWNLOAD_WIFI_ONLY = booleanPreferencesKey("download_wifi_only")
        val KEY_DOWNLOAD_BITRATE = intPreferencesKey("download_bitrate")
        val KEY_DOWNLOAD_FORMAT = stringPreferencesKey("download_format")
        val KEY_STREAM_CACHE_MB = intPreferencesKey("stream_cache_mb")

        val KEY_EQ_ENABLED = booleanPreferencesKey("eq_enabled")
        val KEY_EQ_PRESET = intPreferencesKey("eq_preset")
        val KEY_EQ_BANDS = stringPreferencesKey("eq_band_levels")
        val KEY_BASS_BOOST = intPreferencesKey("bass_boost")
        val KEY_RG_MODE = stringPreferencesKey("replay_gain_mode")
        val KEY_RG_PREAMP = floatPreferencesKey("replay_gain_preamp_db")
        val KEY_FADE_MS = intPreferencesKey("fade_duration_ms")
        val KEY_FADE_SKIP_SAME_ALBUM = booleanPreferencesKey("fade_skip_same_album")

        val KEY_HOME_SECTIONS = stringPreferencesKey("home_sections")
        val KEY_ACCENT = stringPreferencesKey("accent_color")
        val KEY_GRID_SIZE = stringPreferencesKey("album_grid_size")
        val KEY_ALBUM_VIEW = stringPreferencesKey("album_view_mode")
        val KEY_PLAYLIST_VIEW = stringPreferencesKey("playlist_view_mode")
        val KEY_NOW_PLAYING_STYLE = stringPreferencesKey("now_playing_style")
        val KEY_START_TAB = stringPreferencesKey("start_tab")
        val KEY_AUTO_ALBUM_VIEW = stringPreferencesKey("auto_album_view_mode")

        val KEY_CLOSE_ON_CAR_DISCONNECT = booleanPreferencesKey("close_on_car_disconnect")
        val KEY_CLOSE_ON_TASK_REMOVED = booleanPreferencesKey("close_on_task_removed")

        val KEY_CUSTOM_RADIOS = stringPreferencesKey("custom_radios")

        /**
         * The settings stored in [p]. Pure and total: a missing, mistyped or unreadable value yields its default, so
         * a damaged or foreign file never crashes the app (see the class docs of [AppSettings]).
         */
        fun decodeSettings(p: Preferences): AppSettings = AppSettings(
            servers = readServers(p),
            activeSourceId = p.safe(KEY_ACTIVE) ?: LOCAL_SOURCE_ID,
            themeMode = SettingsCodec.enumOrNull<ThemeMode>(p.safe(KEY_THEME)) ?: ThemeMode.DARK,
            dynamicColor = p.safe(KEY_DYNAMIC) ?: false,
            artworkTheming = p.safe(KEY_ARTWORK_THEME) ?: true,
            wifiQuality = readQuality(p.safe(KEY_WIFI_BITRATE), p.safe(KEY_WIFI_FORMAT)),
            mobileQuality = readQuality(p.safe(KEY_MOBILE_BITRATE), p.safe(KEY_MOBILE_FORMAT)),
            scrobbling = p.safe(KEY_SCROBBLE) ?: true,

            downloadWifiOnly = p.safe(KEY_DOWNLOAD_WIFI_ONLY) ?: true,
            downloadQuality = readQuality(p.safe(KEY_DOWNLOAD_BITRATE), p.safe(KEY_DOWNLOAD_FORMAT)),
            streamCacheMb = SettingsCodec.sanitizeStreamCacheMb(p.safe(KEY_STREAM_CACHE_MB)),

            eqEnabled = p.safe(KEY_EQ_ENABLED) ?: false,
            eqPreset = SettingsCodec.sanitizeEqPreset(p.safe(KEY_EQ_PRESET)),
            eqBandLevels = SettingsCodec.decodeBandLevels(p.safe(KEY_EQ_BANDS)),
            bassBoost = SettingsCodec.sanitizeBassBoost(p.safe(KEY_BASS_BOOST)),
            replayGainMode = SettingsCodec.enumOrNull<ReplayGainMode>(p.safe(KEY_RG_MODE)) ?: ReplayGainMode.OFF,
            replayGainPreampDb = SettingsCodec.sanitizePreampDb(p.safe(KEY_RG_PREAMP)),
            fadeDurationMs = SettingsCodec.sanitizeFadeDurationMs(p.safe(KEY_FADE_MS)),
            fadeSkipSameAlbum = p.safe(KEY_FADE_SKIP_SAME_ALBUM) ?: true,

            homeSections = SettingsCodec.decodeHomeSections(p.safe(KEY_HOME_SECTIONS)),
            accentColor = SettingsCodec.enumOrNull<AccentColor>(p.safe(KEY_ACCENT)) ?: AccentColor.RASPBERRY,
            albumGridSize = SettingsCodec.enumOrNull<AlbumGridSize>(p.safe(KEY_GRID_SIZE)) ?: AlbumGridSize.MEDIUM,
            albumViewMode = SettingsCodec.enumOrNull<LibraryViewMode>(p.safe(KEY_ALBUM_VIEW)) ?: LibraryViewMode.GRID,
            playlistViewMode = SettingsCodec.enumOrNull<LibraryViewMode>(p.safe(KEY_PLAYLIST_VIEW)) ?: LibraryViewMode.LIST,
            nowPlayingStyle = SettingsCodec.enumOrNull<NowPlayingStyle>(p.safe(KEY_NOW_PLAYING_STYLE)) ?: NowPlayingStyle.BLURRED,
            startTab = SettingsCodec.enumOrNull<StartTab>(p.safe(KEY_START_TAB)) ?: StartTab.HOME,
            autoAlbumViewMode = SettingsCodec.enumOrNull<LibraryViewMode>(p.safe(KEY_AUTO_ALBUM_VIEW)) ?: LibraryViewMode.GRID,

            closeOnCarDisconnect = p.safe(KEY_CLOSE_ON_CAR_DISCONNECT) ?: true,
            closeOnTaskRemoved = p.safe(KEY_CLOSE_ON_TASK_REMOVED) ?: true,

            customRadios = SettingsCodec.decodeCustomRadios(p.safe(KEY_CUSTOM_RADIOS)),
        )

        /**
         * Earlier versions offered Opus. Servers stream a transcode while encoding it, without a length, and Ogg Opus
         * cannot be seeked (or resumed at a position) without one, while MP3 can. A stored Opus choice is therefore
         * read as MP3 at the same bitrate, which keeps the data use the user picked.
         */
        private fun readQuality(bitrate: Int?, format: String?): StreamQuality {
            val playable = if (format?.trim().equals(LEGACY_FORMAT_OPUS, ignoreCase = true)) FORMAT_MP3 else format
            return StreamQuality((bitrate ?: 0).coerceAtLeast(0), playable)
        }

        private fun readServers(p: Preferences): List<ServerConfig> {
            val raw = p.safe(KEY_SERVERS) ?: return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    ServerConfig(
                        id = o.getString("id"),
                        name = o.optString("name"),
                        url = o.getString("url"),
                        username = o.optString("username"),
                        password = o.optString("password"),
                        legacyAuth = o.optBoolean("legacyAuth", false),
                        salt = o.optString("salt").ifEmpty { randomSalt() },
                    )
                }
            }.getOrDefault(emptyList())
        }

        /** The value of [key], or null when it is missing or stored with another type (a damaged file). */
        private inline fun <reified T> Preferences.safe(key: Preferences.Key<T>): T? = asMap()[key] as? T

        private fun randomSalt(): String {
            val bytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
