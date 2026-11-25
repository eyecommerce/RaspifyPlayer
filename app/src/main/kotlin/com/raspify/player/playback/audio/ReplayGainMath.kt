package com.raspify.player.playback.audio

import com.raspify.player.core.model.ReplayGain
import com.raspify.player.data.prefs.ReplayGainMode
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The pure arithmetic of ReplayGain (no Android, no Media3), used by [ReplayGainProcessor] and unit-tested.
 *
 * Gains are in dB, peaks are linear sample peaks (1.0 = full scale), as `Song.replayGain` carries them.
 */
internal object ReplayGainMath {

    /** The loudest correction applied, gain plus preamp, in dB (beyond this a bad tag would only distort). */
    const val MAX_GAIN_DB = 15f

    /** The strongest attenuation applied, gain plus preamp, in dB. */
    const val MIN_GAIN_DB = -40f

    /** dB to a linear amplitude factor (0 dB = 1). */
    fun dbToLinear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()

    /** A linear amplitude factor to dB; non-positive factors map to [Float.NEGATIVE_INFINITY]. */
    fun linearToDb(linear: Float): Float = if (linear <= 0f) Float.NEGATIVE_INFINITY else (20.0 * log10(linear)).toFloat()

    /**
     * Whether the album gain is wanted (before falling back to the other one when it is missing).
     *
     * @param albumContext for [ReplayGainMode.AUTO]: the song plays among songs of its own album.
     */
    fun prefersAlbum(mode: ReplayGainMode, albumContext: Boolean): Boolean = when (mode) {
        ReplayGainMode.ALBUM -> true
        ReplayGainMode.AUTO -> albumContext
        ReplayGainMode.TRACK, ReplayGainMode.OFF -> false
    }

    /**
     * The linear gain for a song: the chosen ReplayGain value plus [preampDb], clamped to [MIN_GAIN_DB]..[MAX_GAIN_DB],
     * then limited by the matching peak so that the loudest sample stays at or below full scale (`gain <= 1 / peak`).
     *
     * Exactly 1 (unity, the audio is copied untouched) when [mode] is OFF, the song has no data ([gain] null, local
     * files, radio) or the data is unusable (not finite).
     *
     * Album gain uses the album peak, or the track peak when the album one is missing (a lower bound: the hard limiter
     * of the processor catches the rest). Track gain uses the track peak, or the album peak (an upper bound, safe).
     */
    fun linearGain(mode: ReplayGainMode, preampDb: Float, gain: ReplayGain?, albumContext: Boolean): Float {
        if (mode == ReplayGainMode.OFF || gain == null) return 1f
        val album = prefersAlbum(mode, albumContext)
        val (gainDb, peak) = when {
            album && gain.albumGainDb != null -> gain.albumGainDb to (gain.albumPeak ?: gain.trackPeak)
            !album && gain.trackGainDb != null -> gain.trackGainDb to (gain.trackPeak ?: gain.albumPeak)
            gain.albumGainDb != null -> gain.albumGainDb to (gain.albumPeak ?: gain.trackPeak)
            gain.trackGainDb != null -> gain.trackGainDb to (gain.trackPeak ?: gain.albumPeak)
            else -> return 1f
        }
        if (!gainDb.isFinite()) return 1f
        val preamp = if (preampDb.isFinite()) preampDb else 0f
        val totalDb = (gainDb + preamp).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        var linear = dbToLinear(totalDb)
        if (peak != null && peak.isFinite() && peak > 0f) linear = min(linear, 1f / peak)
        return if (linear.isFinite() && linear > 0f) linear else 1f
    }

    /** One 16-bit sample scaled by [gain], hard-limited to the 16-bit range (no wrap-around on overshoot). */
    fun scale16(sample: Short, gain: Float): Short {
        val scaled = (sample * gain).roundToInt()
        return scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    /** One float sample scaled by [gain], hard-limited to -1..1 (non-finite input becomes silence). */
    fun scaleFloat(sample: Float, gain: Float): Float {
        val scaled = sample * gain
        return if (scaled.isFinite()) scaled.coerceIn(-1f, 1f) else 0f
    }

    /**
     * Album gain context for AUTO: true when either neighbour ([previous] or [next], in queue order) is a song of the
     * same album on the same source as [current]. The queue holds no play context, so this is how "playing an album"
     * is recognized.
     */
    fun isAlbumContext(current: AlbumKey?, previous: AlbumKey?, next: AlbumKey?): Boolean =
        current != null && (current == previous || current == next)
}

/** A song's album identity (source + album id), used to recognize songs of the same album. */
internal data class AlbumKey(val sourceId: String, val albumId: String) {
    companion object {
        /** The key, or null when either part is missing or blank (an unknown album never matches another). */
        fun of(sourceId: String?, albumId: String?): AlbumKey? =
            if (sourceId.isNullOrBlank() || albumId.isNullOrBlank()) null else AlbumKey(sourceId, albumId)
    }
}
