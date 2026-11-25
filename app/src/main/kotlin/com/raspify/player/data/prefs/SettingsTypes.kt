package com.raspify.player.data.prefs

/*
 * Value types of the settings (see AppSettings). Every enum is stored by name: renaming a constant loses the saved
 * choice (it falls back to the default), so add new constants instead of renaming. SettingsRepository decodes garbage
 * and unknown names to the defaults documented here.
 */

/** "Personalizzato": the equalizer uses [AppSettings.eqBandLevels] instead of a system preset. */
const val EQ_PRESET_CUSTOM = -1

/** Bass boost strength range ([android.media.audiofx.BassBoost] uses 0..1000 per mille). */
const val BASS_BOOST_MAX = 1000

/** Equalizer band levels are kept within ±this many millibels (devices offer about ±1500 mB). */
const val EQ_BAND_LEVEL_LIMIT_MB = 3000

/** ReplayGain preamp range in dB. */
const val REPLAY_GAIN_PREAMP_MIN_DB = -6f
const val REPLAY_GAIN_PREAMP_MAX_DB = 6f

/** Fade transition length range in ms (0 = off). */
const val FADE_DURATION_MAX_MS = 12_000

/** The stream cache sizes offered in Settings, in MB (500 MB / 1 GB / 2 GB / 5 GB). Default 1 GB. */
val STREAM_CACHE_SIZES_MB: List<Int> = listOf(500, 1024, 2048, 5120)

/** Default stream cache size in MB. */
const val DEFAULT_STREAM_CACHE_MB = 1024

/** Accepted stream cache sizes in MB when reading the settings (anything else falls back to the default). */
val STREAM_CACHE_MB_RANGE: IntRange = 100..20_480

/** How ReplayGain is applied (see `playback/audio/ReplayGainProcessor`). */
enum class ReplayGainMode {
    /** No loudness correction (default). */
    OFF,

    /** "Traccia": every song at the same loudness. */
    TRACK,

    /** "Album": the album's loudness, keeping the differences between its songs. */
    ALBUM,

    /** Album gain while playing an album, track gain otherwise. */
    AUTO,
}

/** The sections Home can show, in their default order (see [HomeSectionSetting]). */
enum class HomeSectionKind {
    /** "Mix casuale" / "Preferiti" tiles. */
    QUICK_ACTIONS,

    /** "Scaricati": albums of the downloaded songs. */
    DOWNLOADED,

    /** "Radio": station cards (`ui/radio/RadioHomeSection`). */
    RADIO,

    /** "Aggiunti di recente". */
    NEWEST,

    /** "Ascoltati di recente". */
    RECENT,

    /** "Più ascoltati". */
    FREQUENT,

    /** "Da scoprire". */
    RANDOM,

    /** "Album preferiti". */
    STARRED,

    /** The source's playlists. */
    PLAYLISTS,
}

/**
 * One entry of the ordered Home section list ([AppSettings.homeSections]).
 *
 * @property section which section.
 * @property enabled shown on Home; a disabled section keeps its place in the order.
 */
data class HomeSectionSetting(val section: HomeSectionKind, val enabled: Boolean = true) {
    companion object {
        /** Every section, enabled, in the default order (also what is shown before anything is saved). */
        val DEFAULTS: List<HomeSectionSetting> = HomeSectionKind.entries.map { HomeSectionSetting(it, true) }
    }
}

/** Accent color presets (`ui/theme`). RASPBERRY is the brand color. */
enum class AccentColor { RASPBERRY, OCEAN, EMERALD, SUNSET, VIOLET, AMBER, MONO }

/** Size of the album cover grids. */
enum class AlbumGridSize { SMALL, MEDIUM, LARGE }

/** How a library list is shown: cover grid or compact rows. */
enum class LibraryViewMode { GRID, LIST }

/** Look of the Now Playing screen. */
enum class NowPlayingStyle { BLURRED, GRADIENT, MINIMAL }

/** The bottom-navigation tab the app opens on. */
enum class StartTab { HOME, ALBUMS, ARTISTS, PLAYLISTS }
