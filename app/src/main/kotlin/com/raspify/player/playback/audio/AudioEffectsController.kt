package com.raspify.player.playback.audio

import android.content.Context
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.util.Log
import com.raspify.player.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The equalizer and bass boost (`android.media.audiofx.Equalizer` + `BassBoost`) on the player's audio session
 * (the effects of the Equalizer screen). It observes the settings (`eqEnabled`, `eqPreset`, `eqBandLevels`, `bassBoost`) and applies
 * them live; the effects act on the app's session, so they also apply in Android Auto.
 *
 * - Off (`eqEnabled` false): no effect objects exist at all (nothing is left attached to the session).
 * - A valid system preset index uses that preset; "Personalizzato" or an index the device lacks uses the custom
 *   levels, mapped onto the device's bands (missing = flat, clamped to the device range).
 * - Bass boost exists only while the equalizer is on and the strength is above 0, and only where it is supported.
 *
 * How the service drives it (main thread): [attach] once in `onCreate` with `player.audioSessionId`, which is still 0
 * (`C.AUDIO_SESSION_ID_UNSET`: ExoPlayer generates the real id in the background), and again from
 * `onAudioSessionIdChanged` with the real id; the effects are (re)created on every new session, never on session 0
 * (the deprecated global output mix). [release] in `onDestroy`.
 *
 * Creating or configuring an effect can fail on some devices (`RuntimeException`, `UnsupportedOperationException`,
 * `IllegalStateException`, `IllegalArgumentException`): the failure is logged and playback goes on without that
 * effect. A configuration failure of a live effect (e.g. its handle died with an audioserver restart) recreates the
 * effect once at once; only when that fails too is the effect given up, and then only until the user changes an
 * equalizer setting (any change, the on/off switch and "Ripristina" included, retries once) or a new session arrives.
 * OEM effects (e.g. MiSound) may take control of the session ([AudioEffect.hasControl] false): that is logged and not
 * fought. The effect is kept without being written to, and the settings are applied again when control comes back
 * (`setControlStatusListener`).
 *
 * @param context any context.
 * @param settings the equalizer settings.
 * @param scope the service scope (main thread), for observing the settings.
 */
class AudioEffectsController(
    context: Context,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    @Suppress("unused") // Kept for future effects needing a context; the constructor is fixed by PlaybackService.
    private val appContext: Context = context.applicationContext ?: context

    private var sessionId = NO_SESSION
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var latest: EffectSettings? = null
    private var settingsJob: Job? = null
    private var released = false

    /** Session ids on which an effect failed, so a broken device is not retried on every settings change. */
    private var equalizerFailedSession = NO_SESSION
    private var bassBoostFailedSession = NO_SESSION

    /**
     * (Re)attaches the effects to [audioSessionId]. The same id again is a no-op; 0 (unset) or a negative id drops
     * the effects until a real id arrives.
     */
    fun attach(audioSessionId: Int) {
        if (released) return
        startObserving()
        if (audioSessionId == sessionId) return
        releaseEffects()
        sessionId = if (audioSessionId > 0) audioSessionId else NO_SESSION
        latest?.let(::apply)
    }

    /** Releases the effects and stops observing the settings (service destroyed). */
    fun release() {
        released = true
        settingsJob?.cancel()
        settingsJob = null
        releaseEffects()
        sessionId = NO_SESSION
    }

    private fun startObserving() {
        if (settingsJob != null) return
        settingsJob = scope.launch {
            settings.flow
                .map { EffectSettings(it.eqEnabled, it.eqPreset, it.eqBandLevels, it.bassBoost) }
                .distinctUntilChanged()
                .collect { value ->
                    val previous = latest
                    latest = value
                    // A deliberate change (the values are distinct): an effect given up earlier is tried once more.
                    if (previous != null) clearFailures()
                    if (!released) apply(value)
                }
        }
    }

    private fun apply(value: EffectSettings) {
        if (sessionId == NO_SESSION) return
        applyEqualizer(value)
        applyBassBoost(value)
    }

    private fun clearFailures() {
        equalizerFailedSession = NO_SESSION
        bassBoostFailedSession = NO_SESSION
    }

    private fun applyEqualizer(value: EffectSettings) {
        if (!value.enabled) {
            releaseEqualizer()
            return
        }
        if (equalizerFailedSession == sessionId) return
        // Two tries: a dead effect (configuration throws while we have control) is recreated once at once.
        for (attempt in 0 until CONFIGURE_ATTEMPTS) {
            val eq = equalizer ?: try {
                Equalizer(EFFECT_PRIORITY, sessionId).also {
                    equalizer = it
                    logControl("Equalizer", it)
                    listenForControl(it)
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Equalizer unavailable on session $sessionId", e)
                equalizerFailedSession = sessionId
                return
            }
            try {
                configureEqualizer(eq, value)
                return
            } catch (e: RuntimeException) {
                if (!hasControl(eq)) {
                    // Another engine owns the session: keep the effect, apply again when control comes back.
                    Log.i(TAG, "Equalizer settings not applied: no control of session $sessionId", e)
                    return
                }
                Log.w(TAG, "Equalizer failed on session $sessionId (try ${attempt + 1})", e)
                releaseEqualizer()
            }
        }
        equalizerFailedSession = sessionId
    }

    private fun configureEqualizer(eq: Equalizer, value: EffectSettings) {
        val bands = eq.numberOfBands.toInt()
        val presets = eq.numberOfPresets.toInt()
        if (EqualizerBands.usesSystemPreset(value.preset, presets)) {
            eq.usePreset(value.preset.toShort())
        } else {
            val range = EqualizerBands.levelRange(eq.bandLevelRange) ?: 0..0
            EqualizerBands.mapBandLevels(value.bandLevelsMb, bands, range).forEachIndexed { band, level ->
                eq.setBandLevel(band.toShort(), level.toShort())
            }
        }
        if (!eq.enabled) {
            val status = eq.setEnabled(true)
            if (status != AudioEffect.SUCCESS) Log.w(TAG, "Equalizer not enabled (status $status)")
        }
    }

    private fun applyBassBoost(value: EffectSettings) {
        if (!EqualizerBands.wantsBassBoost(value)) {
            releaseBassBoost()
            return
        }
        if (bassBoostFailedSession == sessionId) return
        for (attempt in 0 until CONFIGURE_ATTEMPTS) {
            val boost = bassBoost ?: try {
                BassBoost(EFFECT_PRIORITY, sessionId).also {
                    bassBoost = it
                    logControl("BassBoost", it)
                    listenForControl(it)
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Bass boost unavailable on session $sessionId", e)
                bassBoostFailedSession = sessionId
                return
            }
            try {
                if (!boost.strengthSupported) {
                    Log.i(TAG, "Bass boost strength not supported on this device")
                    bassBoostFailedSession = sessionId
                    releaseBassBoost()
                    return
                }
                boost.setStrength(EqualizerBands.bassBoostStrength(value.bassBoost))
                if (!boost.enabled) {
                    val status = boost.setEnabled(true)
                    if (status != AudioEffect.SUCCESS) Log.w(TAG, "Bass boost not enabled (status $status)")
                }
                return
            } catch (e: RuntimeException) {
                if (!hasControl(boost)) {
                    Log.i(TAG, "Bass boost not applied: no control of session $sessionId", e)
                    return
                }
                Log.w(TAG, "Bass boost failed on session $sessionId (try ${attempt + 1})", e)
                releaseBassBoost()
            }
        }
        bassBoostFailedSession = sessionId
    }

    /**
     * When [effect] gets control of the session back (another engine let go), the latest settings are applied again.
     * The platform calls the listener on its own event thread: hop to the main scope, and act only while [effect] is
     * still ours.
     */
    private fun listenForControl(effect: AudioEffect) {
        try {
            effect.setControlStatusListener { _, controlGranted ->
                if (!controlGranted) return@setControlStatusListener
                scope.launch {
                    if (released || (effect !== equalizer && effect !== bassBoost)) return@launch
                    Log.i(TAG, "Control of session $sessionId regained: applying the effects again")
                    try {
                        latest?.let(::apply)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Effects not applied after regaining control", e)
                    }
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "No control listener on session $sessionId", e)
        }
    }

    /** Whether [effect] controls the session; a dead effect (the call throws) counts as in control, i.e. broken. */
    private fun hasControl(effect: AudioEffect): Boolean = try {
        effect.hasControl()
    } catch (e: RuntimeException) {
        true
    }

    private fun logControl(name: String, effect: AudioEffect) {
        val control = try {
            effect.hasControl()
        } catch (e: RuntimeException) {
            true
        }
        // Another effect engine (an OEM sound app) owns the session: our settings may not be heard. Do not fight it.
        if (!control) Log.i(TAG, "$name created without control of session $sessionId (another app controls it)")
    }

    private fun releaseEffects() {
        releaseEqualizer()
        releaseBassBoost()
    }

    private fun releaseEqualizer() {
        equalizer?.let { effect -> runCatching { effect.release() } }
        equalizer = null
    }

    private fun releaseBassBoost() {
        bassBoost?.let { effect -> runCatching { effect.release() } }
        bassBoost = null
    }

    private companion object {
        const val TAG = "AudioEffects"

        /** `C.AUDIO_SESSION_ID_UNSET`: no session yet. */
        const val NO_SESSION = 0

        /** Normal priority, as a music player's own effects. */
        const val EFFECT_PRIORITY = 0

        /** Configuring a live effect is tried this many times, recreating it in between, before it is given up. */
        const val CONFIGURE_ATTEMPTS = 2
    }
}
