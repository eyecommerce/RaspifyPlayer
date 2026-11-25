package com.raspify.player.ui.settings

import com.raspify.player.data.prefs.BASS_BOOST_MAX
import com.raspify.player.data.prefs.EQ_BAND_LEVEL_LIMIT_MB
import com.raspify.player.data.prefs.EQ_PRESET_CUSTOM
import com.raspify.player.playback.audio.EqualizerInfo
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * Pure logic of the Equalizer screen and of the Audio settings section: labels, slider ⇄ setting conversions and
 * which band curve is shown or written. No Android types, so it is unit tested on the JVM.
 */

/** Level range used when the device reports a range that cannot be drawn (empty or inverted), in millibels. */
internal const val EQUALIZER_FALLBACK_RANGE_MB = 1500

/** Band levels picked with a finger snap to this many millibels (0.5 dB). */
internal const val EQUALIZER_SLIDER_STEP_MB = 50

/** At most this many bands are shown (the settings keep at most 32 levels). */
internal const val EQUALIZER_MAX_BANDS = 32

/** Bass boost picked with a finger snaps to this many per mille (1 %). */
internal const val EQUALIZER_BASS_STEP = 10

/** The typographic minus sign used in the dB labels. */
private const val MINUS = "−"

/**
 * A number with at most one decimal, Italian style: `3`, `1,5`, `-0,3` (an ASCII hyphen for negative values; a value
 * that rounds to zero has no sign). Rounds half away from zero on the tenth.
 */
internal fun equalizerDecimal(value: Double): String {
    if (value.isNaN() || value.isInfinite()) return "0"
    val tenths = (abs(value) * 10.0).roundToLong()
    val whole = tenths / 10
    val fraction = tenths % 10
    val sign = if (value < 0 && tenths != 0L) "-" else ""
    return if (fraction == 0L) "$sign$whole" else "$sign$whole,$fraction"
}

/** A gain in dB with an explicit sign: `+3 dB`, `−1,5 dB`, `0 dB`. */
internal fun equalizerSignedDb(db: Double): String {
    val magnitude = equalizerDecimal(abs(db))
    return when {
        magnitude == "0" -> "0 dB"
        db > 0 -> "+$magnitude dB"
        else -> "$MINUS$magnitude dB"
    }
}

/** A band level in millibels as a signed dB label (`150` → `+1,5 dB`). */
internal fun equalizerLevelLabel(levelMb: Int): String = equalizerSignedDb(levelMb / 100.0)

/**
 * The label under a band slider: `60 Hz`, `910 Hz`, `3,6 kHz`, `14 kHz`. A frequency the device did not report
 * (zero or negative) reads as a dash.
 */
internal fun equalizerFrequencyLabel(hz: Int): String = when {
    hz <= 0 -> "–"
    hz < 1000 -> "$hz Hz"
    else -> "${equalizerDecimal(hz / 1000.0)} kHz"
}

/**
 * The range of the band sliders in millibels: the device's range, kept within ±[EQ_BAND_LEVEL_LIMIT_MB] and around 0;
 * ±[EQUALIZER_FALLBACK_RANGE_MB] when the device reports nothing usable.
 */
internal fun equalizerSliderRange(info: EqualizerInfo): IntRange {
    val low = info.bandLevelRangeMb.first.coerceIn(-EQ_BAND_LEVEL_LIMIT_MB, 0)
    val high = info.bandLevelRangeMb.last.coerceIn(0, EQ_BAND_LEVEL_LIMIT_MB)
    return if (low < high) low..high else -EQUALIZER_FALLBACK_RANGE_MB..EQUALIZER_FALLBACK_RANGE_MB
}

/** Number of band sliders to draw for [info] (0 when the device has no equalizer). */
internal fun equalizerBandCount(info: EqualizerInfo): Int = info.bandCount.coerceIn(0, EQUALIZER_MAX_BANDS)

/**
 * The selected preset chip: [eqPreset] when it is one of the device's presets, otherwise [EQ_PRESET_CUSTOM]
 * ("Personalizzato"), also for an index saved on another device.
 */
internal fun equalizerSelectedPreset(eqPreset: Int, info: EqualizerInfo): Int =
    if (eqPreset in info.presetNames.indices) eqPreset else EQ_PRESET_CUSTOM

/**
 * The levels the band sliders show, one per device band, within [equalizerSliderRange]:
 * - a valid system preset shows that preset's curve ([EqualizerInfo.presetLevels], flat where unknown);
 * - "Personalizzato" (or a preset index the device lacks) shows [customLevels] mapped onto the bands, 0 where missing.
 */
internal fun equalizerShownLevels(eqPreset: Int, customLevels: List<Int>, info: EqualizerInfo): List<Int> {
    val range = equalizerSliderRange(info)
    val selected = equalizerSelectedPreset(eqPreset, info)
    val curve = if (selected == EQ_PRESET_CUSTOM) customLevels else info.presetLevels(selected).orEmpty()
    return List(equalizerBandCount(info)) { band -> (curve.getOrNull(band) ?: 0).coerceIn(range) }
}

/**
 * What to save when [band] is moved to [levelMb]: the curve on screen ([shown]) with that band changed, so the other
 * bands do not jump when a preset turns into "Personalizzato". An out-of-range [band] leaves the curve unchanged.
 */
internal fun equalizerLevelsAfterMove(shown: List<Int>, band: Int, levelMb: Int, range: IntRange): List<Int> =
    shown.mapIndexed { index, level -> (if (index == band) levelMb else level).coerceIn(range) }

/** A band slider position (millibels as a float) to the level to save: snapped to 0.5 dB, within [range]. */
internal fun equalizerSliderToMillibels(value: Float, range: IntRange): Int {
    if (value.isNaN()) return 0.coerceIn(range)
    val snapped = (value / EQUALIZER_SLIDER_STEP_MB).roundToInt() * EQUALIZER_SLIDER_STEP_MB
    return snapped.coerceIn(range)
}

/** A bass boost slider position (0..1000 as a float) to the strength to save, snapped to 1 %. */
internal fun equalizerSliderToBassBoost(value: Float): Int {
    if (value.isNaN()) return 0
    val snapped = (value / EQUALIZER_BASS_STEP).roundToInt() * EQUALIZER_BASS_STEP
    return snapped.coerceIn(0, BASS_BOOST_MAX)
}

/** Bass boost strength (0..1000) as a whole percentage. */
internal fun equalizerBassBoostPercent(strength: Int): Int =
    (strength.coerceIn(0, BASS_BOOST_MAX) * 100f / BASS_BOOST_MAX).roundToInt()
