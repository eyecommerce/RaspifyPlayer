package com.raspify.player.ui.settings

import com.raspify.player.data.prefs.FADE_DURATION_MAX_MS
import com.raspify.player.data.prefs.REPLAY_GAIN_PREAMP_MAX_DB
import com.raspify.player.data.prefs.REPLAY_GAIN_PREAMP_MIN_DB
import kotlin.math.roundToInt

/*
 * Pure conversions of the Settings → "Audio" sliders (unit tested on the JVM).
 */

/** The preamp slider moves in steps of this many dB. */
internal const val AUDIO_PREAMP_STEP_DB = 0.5f

/** The fade slider moves in whole seconds. */
internal const val AUDIO_FADE_STEP_MS = 1000

/** Longest fade in whole seconds (the slider's end). */
internal const val AUDIO_FADE_MAX_SECONDS = FADE_DURATION_MAX_MS / AUDIO_FADE_STEP_MS

/** Number of intermediate stops of the preamp slider (−6..+6 dB in 0.5 dB steps: 25 stops, 23 between the ends). */
internal val AUDIO_PREAMP_SLIDER_STEPS: Int =
    ((REPLAY_GAIN_PREAMP_MAX_DB - REPLAY_GAIN_PREAMP_MIN_DB) / AUDIO_PREAMP_STEP_DB).roundToInt() - 1

/** Number of intermediate stops of the fade slider (0..12 s: 13 stops, 11 between the ends). */
internal const val AUDIO_FADE_SLIDER_STEPS: Int = AUDIO_FADE_MAX_SECONDS - 1

/** A preamp slider position to the value to save: snapped to 0.5 dB, within −6..+6 dB; NaN reads as 0. */
internal fun audioPreampFromSlider(value: Float): Float {
    if (value.isNaN()) return 0f
    val snapped = (value / AUDIO_PREAMP_STEP_DB).roundToInt() * AUDIO_PREAMP_STEP_DB
    // Avoid "-0.0" so the label and the stored value read as plain 0.
    return snapped.coerceIn(REPLAY_GAIN_PREAMP_MIN_DB, REPLAY_GAIN_PREAMP_MAX_DB) + 0f
}

/** The saved preamp as a slider position (garbage clamped into the range). */
internal fun audioPreampToSlider(db: Float): Float =
    if (db.isNaN()) 0f else db.coerceIn(REPLAY_GAIN_PREAMP_MIN_DB, REPLAY_GAIN_PREAMP_MAX_DB)

/** The preamp label: `+1,5 dB`, `−3 dB`, `0 dB`. */
internal fun audioPreampLabel(db: Float): String = equalizerSignedDb(audioPreampFromSlider(db).toDouble())

/** A fade slider position (seconds as a float) to the duration to save in ms, whole seconds within 0..12 s. */
internal fun audioFadeFromSlider(seconds: Float): Int {
    if (seconds.isNaN()) return 0
    return seconds.roundToInt().coerceIn(0, AUDIO_FADE_MAX_SECONDS) * AUDIO_FADE_STEP_MS
}

/** The saved fade duration as whole seconds (the slider position and the label); 0 means off. */
internal fun audioFadeSeconds(durationMs: Int): Int =
    (durationMs.coerceIn(0, FADE_DURATION_MAX_MS) / AUDIO_FADE_STEP_MS.toFloat()).roundToInt()
