package com.raspify.player.data.prefs

import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import com.raspify.player.core.model.RadioStation
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure encoders/decoders for the settings that are stored as JSON or need sanitizing. Every decoder tolerates
 * garbage (a damaged or hand-edited file, a value written by a newer version) and falls back to the documented
 * default instead of throwing: the settings are read at every process start, including from Android Auto.
 *
 * Only APIs present in both Android's org.json and the reference library are used, so the unit tests run the same
 * code as the device.
 */
internal object SettingsCodec {

    /** Most equalizer bands kept (devices have 5 to 10). */
    private const val MAX_EQ_BANDS = 32

    private const val K_SECTION = "s"
    private const val K_ENABLED = "on"
    private const val K_ID = "id"
    private const val K_NAME = "name"
    private const val K_STREAM_URL = "streamUrl"
    private const val K_HOME_PAGE_URL = "homePageUrl"

    /** The enum constant named [name], or null for null, blank or unknown names. */
    inline fun <reified E : Enum<E>> enumOrNull(name: String?): E? {
        if (name.isNullOrBlank()) return null
        return enumValues<E>().firstOrNull { it.name == name }
    }

    // ---- Home sections ----------------------------------------------------------------------------------------

    /**
     * The saved section order. Unknown names and duplicates (the first one wins) are dropped, and every section the
     * saved list lacks (one added by a newer version, or a damaged entry) is appended at the end, enabled, so new
     * sections always appear. Null or unreadable input gives [HomeSectionSetting.DEFAULTS].
     */
    fun decodeHomeSections(raw: String?): List<HomeSectionSetting> {
        if (raw.isNullOrBlank()) return HomeSectionSetting.DEFAULTS
        val parsed = runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val section = enumOrNull<HomeSectionKind>(o.optString(K_SECTION)) ?: return@mapNotNull null
                HomeSectionSetting(section, o.optBoolean(K_ENABLED, true))
            }
        }.getOrNull() ?: return HomeSectionSetting.DEFAULTS
        return normalizeHomeSections(parsed)
    }

    fun encodeHomeSections(sections: List<HomeSectionSetting>): String = JSONArray().apply {
        normalizeHomeSections(sections).forEach { put(JSONObject().put(K_SECTION, it.section.name).put(K_ENABLED, it.enabled)) }
    }.toString()

    /** [sections] without duplicates (first wins), followed by every missing section, enabled, in default order. */
    fun normalizeHomeSections(sections: List<HomeSectionSetting>): List<HomeSectionSetting> {
        val seen = HashSet<HomeSectionKind>()
        val result = ArrayList<HomeSectionSetting>(HomeSectionKind.entries.size)
        sections.forEach { if (seen.add(it.section)) result += it }
        HomeSectionKind.entries.forEach { if (seen.add(it)) result += HomeSectionSetting(it, true) }
        return result
    }

    // ---- Custom radio stations --------------------------------------------------------------------------------

    /**
     * "Le mie radio" in their saved order. Entries without an id, a name or an http(s) stream URL are dropped, as are
     * repeated ids; the source id is always [CUSTOM_RADIO_SOURCE_ID]. Null or unreadable input gives an empty list.
     */
    fun decodeCustomRadios(raw: String?): List<RadioStation> {
        if (raw.isNullOrBlank()) return emptyList()
        val stations = runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(::stationOrNull) }
        }.getOrNull() ?: return emptyList()
        return stations.distinctBy { it.id }
    }

    fun encodeCustomRadios(stations: List<RadioStation>): String = JSONArray().apply {
        stations.forEach { station ->
            put(
                JSONObject()
                    .put(K_ID, station.id)
                    .put(K_NAME, station.name)
                    .put(K_STREAM_URL, station.streamUrl)
                    .putOpt(K_HOME_PAGE_URL, station.homePageUrl),
            )
        }
    }.toString()

    /**
     * [station] cleaned up for storage as one of the user's own: trimmed, with [CUSTOM_RADIO_SOURCE_ID] as source.
     * Null when it cannot be played (no id, no name, or a stream URL that is not http(s)).
     */
    fun sanitizeCustomRadio(station: RadioStation): RadioStation? {
        val id = station.id.trim().takeIf { it.isNotEmpty() } ?: return null
        val name = station.name.trim().takeIf { it.isNotEmpty() } ?: return null
        val url = station.streamUrl.trim().takeIf { it.isHttpUrl() } ?: return null
        val homePage = station.homePageUrl?.trim()?.takeIf { it.isHttpUrl() }
        return RadioStation(id = id, sourceId = CUSTOM_RADIO_SOURCE_ID, name = name, streamUrl = url, homePageUrl = homePage)
    }

    private fun stationOrNull(o: JSONObject): RadioStation? {
        val station = RadioStation(
            id = o.optString(K_ID),
            sourceId = CUSTOM_RADIO_SOURCE_ID,
            name = o.optString(K_NAME),
            streamUrl = o.optString(K_STREAM_URL),
            homePageUrl = if (o.isNull(K_HOME_PAGE_URL)) null else o.optString(K_HOME_PAGE_URL),
        )
        return sanitizeCustomRadio(station)
    }

    // ---- Equalizer ----------------------------------------------------------------------------------------------

    /**
     * Custom band levels in millibels, one per band, clamped to ±[EQ_BAND_LEVEL_LIMIT_MB]. Anything unreadable (not
     * an array, a value that is not a number, too many bands) gives an empty list: "no custom levels".
     */
    fun decodeBandLevels(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            if (array.length() > MAX_EQ_BANDS) return emptyList()
            (0 until array.length()).map { i ->
                val value = array.opt(i) as? Number ?: return emptyList()
                val level = value.toDouble()
                if (!level.isFinite()) return emptyList()
                level.toInt().coerceIn(-EQ_BAND_LEVEL_LIMIT_MB, EQ_BAND_LEVEL_LIMIT_MB)
            }
        }.getOrDefault(emptyList())
    }

    fun encodeBandLevels(levels: List<Int>): String = JSONArray().apply {
        levels.take(MAX_EQ_BANDS).forEach { put(it.coerceIn(-EQ_BAND_LEVEL_LIMIT_MB, EQ_BAND_LEVEL_LIMIT_MB)) }
    }.toString()

    /** A preset index (0..n, as the system equalizer numbers them) or [EQ_PRESET_CUSTOM]. */
    fun sanitizeEqPreset(value: Int?): Int = if (value == null || value < EQ_PRESET_CUSTOM) EQ_PRESET_CUSTOM else value

    fun sanitizeBassBoost(value: Int?): Int = (value ?: 0).coerceIn(0, BASS_BOOST_MAX)

    // ---- Audio and cache numbers -----------------------------------------------------------------------------

    fun sanitizePreampDb(value: Float?): Float {
        if (value == null || !value.isFinite()) return 0f
        return value.coerceIn(REPLAY_GAIN_PREAMP_MIN_DB, REPLAY_GAIN_PREAMP_MAX_DB)
    }

    fun sanitizeFadeDurationMs(value: Int?): Int = (value ?: 0).coerceIn(0, FADE_DURATION_MAX_MS)

    /** A stream cache size in MB within [STREAM_CACHE_MB_RANGE]; [DEFAULT_STREAM_CACHE_MB] otherwise. */
    fun sanitizeStreamCacheMb(value: Int?): Int =
        if (value != null && value in STREAM_CACHE_MB_RANGE) value else DEFAULT_STREAM_CACHE_MB

    /** An http(s) URL with something after the scheme. */
    private fun String.isHttpUrl(): Boolean {
        val rest = when {
            startsWith("http://", ignoreCase = true) -> substring("http://".length)
            startsWith("https://", ignoreCase = true) -> substring("https://".length)
            else -> return false
        }
        return rest.isNotBlank()
    }
}
