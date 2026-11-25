package com.raspify.player.playback.audio

import com.raspify.player.data.prefs.BASS_BOOST_MAX
import com.raspify.player.data.prefs.EQ_PRESET_CUSTOM

/**
 * The equalizer settings that matter to [AudioEffectsController], taken from `AppSettings`.
 *
 * @property enabled the master switch of the Equalizer screen (it covers bass boost too).
 * @property preset a system preset index, or [EQ_PRESET_CUSTOM].
 * @property bandLevelsMb the custom levels in millibels (any size; empty = flat).
 * @property bassBoost the bass boost strength, 0..[BASS_BOOST_MAX].
 */
internal data class EffectSettings(
    val enabled: Boolean,
    val preset: Int,
    val bandLevelsMb: List<Int>,
    val bassBoost: Int,
)

/** Pure equalizer arithmetic (no Android), shared by [AudioEffectsController] and [EqualizerInfo], unit-tested. */
internal object EqualizerBands {

    /**
     * The saved custom levels mapped onto a device with [bandCount] bands: one value per band, a missing value is 0
     * (flat), every value clamped to [range]. Extra saved values (a device with fewer bands) are ignored.
     */
    fun mapBandLevels(levels: List<Int>, bandCount: Int, range: IntRange): List<Int> {
        if (bandCount <= 0) return emptyList()
        return List(bandCount) { band -> clampLevel(levels.getOrNull(band) ?: 0, range) }
    }

    /** [level] within [range]; an empty range (a device reporting nonsense) leaves 0, flat. */
    fun clampLevel(level: Int, range: IntRange): Int =
        if (range.isEmpty()) 0 else level.coerceIn(range.first, range.last)

    /** Whether [preset] is a system preset the device has; anything else (custom, unknown index) uses custom bands. */
    fun usesSystemPreset(preset: Int, presetCount: Int): Boolean = preset != EQ_PRESET_CUSTOM && preset in 0 until presetCount

    /** Bass boost strength as the platform takes it (0..1000). */
    fun bassBoostStrength(strength: Int): Short = strength.coerceIn(0, BASS_BOOST_MAX).toShort()

    /** Whether the bass boost effect is wanted at all. */
    fun wantsBassBoost(settings: EffectSettings): Boolean = settings.enabled && settings.bassBoost > 0

    /** A platform centre frequency (milliHertz) in Hz, rounded. */
    fun milliHzToHz(milliHz: Int): Int = ((milliHz.toLong() + 500L) / 1000L).toInt()

    /** The level range from the platform's `[min, max]` pair, in order; null when it is not a pair. */
    fun levelRange(raw: ShortArray?): IntRange? {
        if (raw == null || raw.size < 2) return null
        val a = raw[0].toInt()
        val b = raw[1].toInt()
        return if (a <= b) a..b else b..a
    }
}
