package com.raspify.player.playback.audio

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.util.Log
import com.raspify.player.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the device's equalizer offers, for the Equalizer screen.
 *
 * @property bandCount number of bands; 0 when the device has no usable equalizer.
 * @property centerFrequenciesHz the center frequency of each band, in Hz (the platform reports milliHertz).
 * @property bandLevelRangeMb the level range of every band, in millibels (typically -1500..1500).
 * @property presetNames the system presets, by index (the index stored in `AppSettings.eqPreset`).
 * @property bassBoostSupported whether bass boost strength can be set.
 * @property presetBandLevelsMb the band levels of each system preset, in millibels: one list per index of
 *   [presetNames], one value per band. The Equalizer screen shows the selected preset's curve and seeds the custom
 *   levels from it on the first drag. Empty (or a shorter list) when unknown: show the preset as flat.
 */
data class EqualizerInfo(
    val bandCount: Int,
    val centerFrequenciesHz: List<Int>,
    val bandLevelRangeMb: IntRange,
    val presetNames: List<String>,
    val bassBoostSupported: Boolean,
    val presetBandLevelsMb: List<List<Int>> = emptyList(),
) {
    /** The band levels of system preset [index] (one per band, 0 where unknown), or null for an index the device lacks. */
    fun presetLevels(index: Int): List<Int>? {
        if (index !in presetNames.indices) return null
        val known = presetBandLevelsMb.getOrNull(index).orEmpty()
        return List(bandCount) { band -> known.getOrNull(band) ?: 0 }
    }

    /** True when there is an equalizer to show. */
    val isAvailable: Boolean get() = bandCount > 0

    companion object {
        private const val TAG = "EqualizerInfo"

        /** No equalizer: the device refused one, or it reported nothing usable. */
        val UNAVAILABLE = EqualizerInfo(
            bandCount = 0,
            centerFrequenciesHz = emptyList(),
            bandLevelRangeMb = 0..0,
            presetNames = emptyList(),
            bassBoostSupported = false,
        )

        /**
         * Reads the layout with a temporary `Equalizer` (and `BassBoost`) on a fresh audio session
         * (`AudioManager.generateAudioSessionId()`), released at once. The preset curves are read by applying each
         * preset to the temporary instance only, so the player's own equalizer is never touched.
         *
         * Main-safe (it runs on the IO dispatcher) and never throws: [UNAVAILABLE] when the device refuses.
         */
        suspend fun query(context: Context): EqualizerInfo {
            val appContext = context.applicationContext ?: context
            return withContext(Dispatchers.IO) {
                try {
                    readInfo(appContext)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Equalizer not available", e)
                    UNAVAILABLE
                }
            }
        }

        private fun readInfo(context: Context): EqualizerInfo {
            val audioManager = context.getSystemService(AudioManager::class.java) ?: return UNAVAILABLE
            val sessionId = audioManager.generateAudioSessionId()
            if (sessionId <= 0) return UNAVAILABLE // AudioManager.ERROR
            var equalizer: Equalizer? = null
            try {
                val eq = Equalizer(0, sessionId).also { equalizer = it }
                val bands = eq.numberOfBands.toInt()
                val range = EqualizerBands.levelRange(eq.bandLevelRange) ?: return UNAVAILABLE
                if (bands <= 0) return UNAVAILABLE
                val frequencies = List(bands) { band -> EqualizerBands.milliHzToHz(eq.getCenterFreq(band.toShort())) }
                val presetCount = eq.numberOfPresets.toInt().coerceAtLeast(0)
                val names = List(presetCount) { index ->
                    eq.getPresetName(index.toShort())?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.audioengine_preset_fallback, index + 1)
                }
                val curves = readPresetCurves(eq, presetCount, bands, range)
                return EqualizerInfo(
                    bandCount = bands,
                    centerFrequenciesHz = frequencies,
                    bandLevelRangeMb = range,
                    presetNames = names,
                    bassBoostSupported = bassBoostSupported(sessionId),
                    presetBandLevelsMb = curves,
                )
            } finally {
                equalizer?.let { runCatching { it.release() } }
            }
        }

        /** Each preset's band levels, read from the temporary instance; empty when the device refuses (shown flat). */
        private fun readPresetCurves(eq: Equalizer, presetCount: Int, bands: Int, range: IntRange): List<List<Int>> =
            try {
                List(presetCount) { index ->
                    eq.usePreset(index.toShort())
                    List(bands) { band -> EqualizerBands.clampLevel(eq.getBandLevel(band.toShort()).toInt(), range) }
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to read the preset curves", e)
                emptyList()
            }

        private fun bassBoostSupported(sessionId: Int): Boolean {
            var bassBoost: BassBoost? = null
            return try {
                val effect = BassBoost(0, sessionId).also { bassBoost = it }
                effect.strengthSupported
            } catch (e: RuntimeException) {
                false
            } finally {
                bassBoost?.let { runCatching { it.release() } }
            }
        }
    }
}
