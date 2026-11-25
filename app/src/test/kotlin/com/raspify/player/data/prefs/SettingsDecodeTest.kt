package com.raspify.player.data.prefs

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import com.raspify.player.core.model.RadioStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDecodeTest {

    @Test
    fun `nothing saved decodes to the documented defaults`() {
        val settings = SettingsRepository.decodeSettings(emptyPreferences())
        assertEquals(AppSettings(), settings)

        // The defaults spelled out one by one.
        assertEquals(true, settings.downloadWifiOnly)
        assertEquals(StreamQuality(), settings.downloadQuality)
        assertEquals(1024, settings.streamCacheMb)
        assertEquals(false, settings.eqEnabled)
        assertEquals(EQ_PRESET_CUSTOM, settings.eqPreset)
        assertTrue(settings.eqBandLevels.isEmpty())
        assertEquals(0, settings.bassBoost)
        assertEquals(ReplayGainMode.OFF, settings.replayGainMode)
        assertEquals(0f, settings.replayGainPreampDb)
        assertEquals(0, settings.fadeDurationMs)
        assertEquals(true, settings.fadeSkipSameAlbum)
        assertEquals(HomeSectionKind.entries.toList(), settings.homeSections.map { it.section })
        assertTrue(settings.homeSections.all { it.enabled })
        assertEquals(AccentColor.RASPBERRY, settings.accentColor)
        assertEquals(AlbumGridSize.MEDIUM, settings.albumGridSize)
        assertEquals(LibraryViewMode.GRID, settings.albumViewMode)
        assertEquals(LibraryViewMode.LIST, settings.playlistViewMode)
        assertEquals(NowPlayingStyle.BLURRED, settings.nowPlayingStyle)
        assertEquals(StartTab.HOME, settings.startTab)
        assertEquals(LibraryViewMode.GRID, settings.autoAlbumViewMode)
        assertEquals(true, settings.closeOnCarDisconnect)
        assertEquals(true, settings.closeOnTaskRemoved)
        assertTrue(settings.customRadios.isEmpty())
    }

    @Test
    fun `saved values are read back`() {
        val prefs = mutablePreferencesOf(
            SettingsRepository.KEY_DOWNLOAD_WIFI_ONLY to false,
            SettingsRepository.KEY_DOWNLOAD_BITRATE to 320,
            SettingsRepository.KEY_DOWNLOAD_FORMAT to "mp3",
            SettingsRepository.KEY_STREAM_CACHE_MB to 2048,
            SettingsRepository.KEY_EQ_ENABLED to true,
            SettingsRepository.KEY_EQ_PRESET to 3,
            SettingsRepository.KEY_EQ_BANDS to "[300,-150,0,200,450]",
            SettingsRepository.KEY_BASS_BOOST to 500,
            SettingsRepository.KEY_RG_MODE to "AUTO",
            SettingsRepository.KEY_RG_PREAMP to -2.5f,
            SettingsRepository.KEY_FADE_MS to 4000,
            SettingsRepository.KEY_FADE_SKIP_SAME_ALBUM to false,
            SettingsRepository.KEY_ACCENT to "OCEAN",
            SettingsRepository.KEY_GRID_SIZE to "LARGE",
            SettingsRepository.KEY_ALBUM_VIEW to "LIST",
            SettingsRepository.KEY_PLAYLIST_VIEW to "GRID",
            SettingsRepository.KEY_NOW_PLAYING_STYLE to "MINIMAL",
            SettingsRepository.KEY_START_TAB to "ALBUMS",
            SettingsRepository.KEY_CLOSE_ON_CAR_DISCONNECT to false,
            SettingsRepository.KEY_CLOSE_ON_TASK_REMOVED to false,
        )
        val settings = SettingsRepository.decodeSettings(prefs)
        assertEquals(false, settings.downloadWifiOnly)
        assertEquals(StreamQuality(320, "mp3"), settings.downloadQuality)
        assertEquals(2048, settings.streamCacheMb)
        assertEquals(true, settings.eqEnabled)
        assertEquals(3, settings.eqPreset)
        assertEquals(listOf(300, -150, 0, 200, 450), settings.eqBandLevels)
        assertEquals(500, settings.bassBoost)
        assertEquals(ReplayGainMode.AUTO, settings.replayGainMode)
        assertEquals(-2.5f, settings.replayGainPreampDb)
        assertEquals(4000, settings.fadeDurationMs)
        assertEquals(false, settings.fadeSkipSameAlbum)
        assertEquals(AccentColor.OCEAN, settings.accentColor)
        assertEquals(AlbumGridSize.LARGE, settings.albumGridSize)
        assertEquals(LibraryViewMode.LIST, settings.albumViewMode)
        assertEquals(LibraryViewMode.GRID, settings.playlistViewMode)
        assertEquals(NowPlayingStyle.MINIMAL, settings.nowPlayingStyle)
        assertEquals(StartTab.ALBUMS, settings.startTab)
        assertEquals(false, settings.closeOnCarDisconnect)
        assertEquals(false, settings.closeOnTaskRemoved)
    }

    @Test
    fun `garbage falls back to the defaults`() {
        val prefs = mutablePreferencesOf(
            SettingsRepository.KEY_ACCENT to "PURPLE",
            SettingsRepository.KEY_RG_MODE to "",
            SettingsRepository.KEY_START_TAB to "home", // names are case-sensitive
            SettingsRepository.KEY_STREAM_CACHE_MB to -5,
            SettingsRepository.KEY_BASS_BOOST to 99_999,
            SettingsRepository.KEY_RG_PREAMP to Float.NaN,
            SettingsRepository.KEY_FADE_MS to 60_000,
            SettingsRepository.KEY_EQ_PRESET to -7,
            SettingsRepository.KEY_EQ_BANDS to "[1, \"x\", 3]",
            SettingsRepository.KEY_HOME_SECTIONS to "{not json",
            SettingsRepository.KEY_CUSTOM_RADIOS to "42",
            // Stored with another type than the one the key is read with (a damaged or foreign file).
            stringPreferencesKey("eq_enabled") to "yes",
            intPreferencesKey("theme_mode") to 3,
            booleanPreferencesKey("album_grid_size") to true,
            floatPreferencesKey("download_wifi_only") to 1f,
        )
        val settings = SettingsRepository.decodeSettings(prefs)
        val defaults = AppSettings()
        assertEquals(defaults.accentColor, settings.accentColor)
        assertEquals(defaults.replayGainMode, settings.replayGainMode)
        assertEquals(defaults.startTab, settings.startTab)
        assertEquals(DEFAULT_STREAM_CACHE_MB, settings.streamCacheMb)
        assertEquals(BASS_BOOST_MAX, settings.bassBoost)
        assertEquals(0f, settings.replayGainPreampDb)
        assertEquals(FADE_DURATION_MAX_MS, settings.fadeDurationMs)
        assertEquals(EQ_PRESET_CUSTOM, settings.eqPreset)
        assertTrue(settings.eqBandLevels.isEmpty())
        assertEquals(HomeSectionSetting.DEFAULTS, settings.homeSections)
        assertTrue(settings.customRadios.isEmpty())
        assertEquals(defaults.eqEnabled, settings.eqEnabled)
        assertEquals(defaults.themeMode, settings.themeMode)
        assertEquals(defaults.albumGridSize, settings.albumGridSize)
        assertEquals(defaults.downloadWifiOnly, settings.downloadWifiOnly)
    }

    @Test
    fun `out of range numbers are clamped`() {
        assertEquals(REPLAY_GAIN_PREAMP_MAX_DB, SettingsCodec.sanitizePreampDb(40f))
        assertEquals(REPLAY_GAIN_PREAMP_MIN_DB, SettingsCodec.sanitizePreampDb(-40f))
        assertEquals(0, SettingsCodec.sanitizeFadeDurationMs(-1))
        assertEquals(0, SettingsCodec.sanitizeBassBoost(-10))
        assertEquals(listOf(EQ_BAND_LEVEL_LIMIT_MB, -EQ_BAND_LEVEL_LIMIT_MB), SettingsCodec.decodeBandLevels("[9000,-9000]"))
        STREAM_CACHE_SIZES_MB.forEach { assertEquals(it, SettingsCodec.sanitizeStreamCacheMb(it)) }
    }

    // --- Home sections --------------------------------------------------------------------------------------

    @Test
    fun `home sections keep the saved order and append missing ones`() {
        val raw = """[{"s":"RADIO","on":false},{"s":"QUICK_ACTIONS"},{"s":"GONE_IN_V3"},{"s":"RADIO","on":true},{"x":1},"junk"]"""
        val sections = SettingsCodec.decodeHomeSections(raw)
        assertEquals(HomeSectionKind.entries.size, sections.size)
        assertEquals(HomeSectionSetting(HomeSectionKind.RADIO, false), sections[0])
        assertEquals(HomeSectionSetting(HomeSectionKind.QUICK_ACTIONS, true), sections[1])
        // Everything else follows, enabled, in the default order.
        val rest = HomeSectionKind.entries.filter { it != HomeSectionKind.RADIO && it != HomeSectionKind.QUICK_ACTIONS }
        assertEquals(rest.map { HomeSectionSetting(it, true) }, sections.drop(2))
    }

    @Test
    fun `home sections round-trip`() {
        val custom = HomeSectionKind.entries.reversed().mapIndexed { i, kind -> HomeSectionSetting(kind, i % 2 == 0) }
        assertEquals(custom, SettingsCodec.decodeHomeSections(SettingsCodec.encodeHomeSections(custom)))
        assertEquals(HomeSectionSetting.DEFAULTS, SettingsCodec.decodeHomeSections(null))
        assertEquals(HomeSectionSetting.DEFAULTS, SettingsCodec.decodeHomeSections("[]"))
    }

    // --- Custom radios ----------------------------------------------------------------------------------------

    @Test
    fun `custom radios round-trip with the custom source id`() {
        val stations = listOf(
            RadioStation("radio-1", "whatever", "Radio Deejay", "https://example.com/deejay.m3u8", "https://deejay.it"),
            RadioStation("radio-2", CUSTOM_RADIO_SOURCE_ID, "Virgin", "http://example.com/virgin.pls"),
        )
        val decoded = SettingsCodec.decodeCustomRadios(SettingsCodec.encodeCustomRadios(stations))
        assertEquals(stations.map { it.copy(sourceId = CUSTOM_RADIO_SOURCE_ID) }, decoded)
    }

    @Test
    fun `invalid custom radios are dropped`() {
        val raw = """[
            {"id":"a","name":" Radio A ","streamUrl":" http://a.example/s "},
            {"id":"b","name":"","streamUrl":"http://b.example/s"},
            {"id":"c","name":"C","streamUrl":"ftp://c.example/s"},
            {"id":"","name":"D","streamUrl":"http://d.example/s"},
            {"id":"a","name":"Dup","streamUrl":"http://e.example/s"},
            {"id":"f","name":"F","streamUrl":"https://"},
            7
        ]"""
        val decoded = SettingsCodec.decodeCustomRadios(raw)
        assertEquals(listOf(RadioStation("a", CUSTOM_RADIO_SOURCE_ID, "Radio A", "http://a.example/s")), decoded)
        assertNull(SettingsCodec.sanitizeCustomRadio(RadioStation("x", "custom", "X", "not a url")))
        assertTrue(SettingsCodec.decodeCustomRadios("{}").isEmpty())
    }

    @Test
    fun `android auto album view decodes list, and garbage falls back to grid`() {
        val key = stringPreferencesKey("auto_album_view_mode")
        assertEquals(
            LibraryViewMode.LIST,
            SettingsRepository.decodeSettings(mutablePreferencesOf(key to "LIST")).autoAlbumViewMode,
        )
        assertEquals(
            LibraryViewMode.GRID,
            SettingsRepository.decodeSettings(mutablePreferencesOf(key to "banana")).autoAlbumViewMode,
        )
    }
}
