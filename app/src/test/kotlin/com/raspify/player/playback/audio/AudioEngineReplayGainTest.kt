package com.raspify.player.playback.audio

import com.raspify.player.core.model.ReplayGain
import com.raspify.player.data.prefs.ReplayGainMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEngineReplayGainTest {

    private val eps = 1e-4f

    @Test
    fun dbAndLinearConvert() {
        assertEquals(1f, ReplayGainMath.dbToLinear(0f), eps)
        assertEquals(0.5012f, ReplayGainMath.dbToLinear(-6f), eps)
        assertEquals(1.9953f, ReplayGainMath.dbToLinear(6f), eps)
        assertEquals(0.1f, ReplayGainMath.dbToLinear(-20f), eps)
        assertEquals(-6f, ReplayGainMath.linearToDb(ReplayGainMath.dbToLinear(-6f)), eps)
        assertEquals(Float.NEGATIVE_INFINITY, ReplayGainMath.linearToDb(0f), 0f)
    }

    @Test
    fun offOrNoDataIsUnity() {
        val gain = ReplayGain(trackGainDb = -8f, albumGainDb = -6f)
        assertEquals(1f, ReplayGainMath.linearGain(ReplayGainMode.OFF, 3f, gain, albumContext = true), 0f)
        assertEquals(1f, ReplayGainMath.linearGain(ReplayGainMode.TRACK, 3f, null, albumContext = false), 0f)
        assertEquals(1f, ReplayGainMath.linearGain(ReplayGainMode.ALBUM, 0f, ReplayGain(trackPeak = 0.9f), false), 0f)
        assertEquals(1f, ReplayGainMath.linearGain(ReplayGainMode.TRACK, 0f, ReplayGain(trackGainDb = Float.NaN), false), 0f)
    }

    @Test
    fun modesPickTheirGain() {
        val gain = ReplayGain(trackGainDb = -8f, albumGainDb = -6f)
        assertEquals(ReplayGainMath.dbToLinear(-8f), ReplayGainMath.linearGain(ReplayGainMode.TRACK, 0f, gain, true), eps)
        assertEquals(ReplayGainMath.dbToLinear(-6f), ReplayGainMath.linearGain(ReplayGainMode.ALBUM, 0f, gain, false), eps)
        assertEquals(ReplayGainMath.dbToLinear(-6f), ReplayGainMath.linearGain(ReplayGainMode.AUTO, 0f, gain, true), eps)
        assertEquals(ReplayGainMath.dbToLinear(-8f), ReplayGainMath.linearGain(ReplayGainMode.AUTO, 0f, gain, false), eps)
    }

    @Test
    fun missingGainFallsBackToTheOther() {
        val trackOnly = ReplayGain(trackGainDb = -5f)
        val albumOnly = ReplayGain(albumGainDb = -7f)
        assertEquals(ReplayGainMath.dbToLinear(-5f), ReplayGainMath.linearGain(ReplayGainMode.ALBUM, 0f, trackOnly, false), eps)
        assertEquals(ReplayGainMath.dbToLinear(-7f), ReplayGainMath.linearGain(ReplayGainMode.TRACK, 0f, albumOnly, false), eps)
    }

    @Test
    fun preampAddsAndIsClamped() {
        val gain = ReplayGain(trackGainDb = -8f)
        assertEquals(ReplayGainMath.dbToLinear(-2f), ReplayGainMath.linearGain(ReplayGainMode.TRACK, 6f, gain, false), eps)
        val huge = ReplayGain(trackGainDb = 50f)
        assertEquals(
            ReplayGainMath.dbToLinear(ReplayGainMath.MAX_GAIN_DB),
            ReplayGainMath.linearGain(ReplayGainMode.TRACK, 6f, huge, false),
            eps,
        )
        val tiny = ReplayGain(trackGainDb = -60f)
        assertEquals(
            ReplayGainMath.dbToLinear(ReplayGainMath.MIN_GAIN_DB),
            ReplayGainMath.linearGain(ReplayGainMode.TRACK, -6f, tiny, false),
            eps,
        )
        // A non-finite preamp is ignored.
        assertEquals(ReplayGainMath.dbToLinear(-8f), ReplayGainMath.linearGain(ReplayGainMode.TRACK, Float.NaN, gain, false), eps)
    }

    @Test
    fun peakPreventsClipping() {
        // +6 dB would push a 0.8 peak to 1.6: limited to 1 / 0.8.
        val loud = ReplayGain(trackGainDb = 6f, trackPeak = 0.8f)
        assertEquals(1.25f, ReplayGainMath.linearGain(ReplayGainMode.TRACK, 0f, loud, false), eps)
        // Attenuation is untouched by a peak below full scale.
        val quiet = ReplayGain(trackGainDb = -6f, trackPeak = 0.9f)
        assertEquals(ReplayGainMath.dbToLinear(-6f), ReplayGainMath.linearGain(ReplayGainMode.TRACK, 0f, quiet, false), eps)
        // Album gain uses the album peak, falling back to the track peak.
        val album = ReplayGain(trackGainDb = 0f, albumGainDb = 6f, trackPeak = 0.5f, albumPeak = 0.9f)
        assertEquals(1f / 0.9f, ReplayGainMath.linearGain(ReplayGainMode.ALBUM, 0f, album, false), eps)
        val albumNoPeak = ReplayGain(albumGainDb = 6f, trackPeak = 0.6f)
        assertEquals(1f / 0.6f, ReplayGainMath.linearGain(ReplayGainMode.ALBUM, 0f, albumNoPeak, false), eps)
        // A nonsense peak is ignored.
        val badPeak = ReplayGain(trackGainDb = -3f, trackPeak = 0f)
        assertEquals(ReplayGainMath.dbToLinear(-3f), ReplayGainMath.linearGain(ReplayGainMode.TRACK, 0f, badPeak, false), eps)
    }

    @Test
    fun samplesAreHardLimited() {
        assertEquals(1000.toShort(), ReplayGainMath.scale16(2000.toShort(), 0.5f))
        assertEquals(Short.MAX_VALUE, ReplayGainMath.scale16(30000.toShort(), 2f))
        assertEquals(Short.MIN_VALUE, ReplayGainMath.scale16((-30000).toShort(), 2f))
        assertEquals(0.25f, ReplayGainMath.scaleFloat(0.5f, 0.5f), eps)
        assertEquals(1f, ReplayGainMath.scaleFloat(0.8f, 2f), eps)
        assertEquals(-1f, ReplayGainMath.scaleFloat(-0.8f, 2f), eps)
        assertEquals(0f, ReplayGainMath.scaleFloat(Float.NaN, 2f), eps)
    }

    @Test
    fun albumContextNeedsASameAlbumNeighbour() {
        val a = AlbumKey("s1", "A")
        assertTrue(ReplayGainMath.isAlbumContext(a, AlbumKey("s1", "A"), null))
        assertTrue(ReplayGainMath.isAlbumContext(a, null, AlbumKey("s1", "A")))
        assertFalse(ReplayGainMath.isAlbumContext(a, AlbumKey("s1", "B"), AlbumKey("s2", "A")))
        assertFalse(ReplayGainMath.isAlbumContext(null, null, null))
        assertFalse(ReplayGainMath.isAlbumContext(a, null, null))
    }

    @Test
    fun albumKeyNeedsBothParts() {
        assertEquals(AlbumKey("s", "a"), AlbumKey.of("s", "a"))
        assertNull(AlbumKey.of(null, "a"))
        assertNull(AlbumKey.of("s", " "))
    }
}
