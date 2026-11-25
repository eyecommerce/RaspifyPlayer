package com.raspify.player.playback.audio

import com.raspify.player.data.prefs.EQ_PRESET_CUSTOM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEngineEqualizerTest {

    private val range = -1500..1500

    @Test
    fun bandsAreMappedPaddedAndClamped() {
        assertEquals(listOf(100, -1500, 1500, 0, 0), EqualizerBands.mapBandLevels(listOf(100, -3000, 3000), 5, range))
        assertEquals(listOf(1, 2), EqualizerBands.mapBandLevels(listOf(1, 2, 3, 4), 2, range))
        assertEquals(listOf(0, 0, 0), EqualizerBands.mapBandLevels(emptyList(), 3, range))
        assertEquals(emptyList<Int>(), EqualizerBands.mapBandLevels(listOf(1), 0, range))
        // A device whose range excludes 0 still gets in-range values for missing bands.
        assertEquals(listOf(200, 100), EqualizerBands.mapBandLevels(listOf(200), 2, 100..900))
    }

    @Test
    fun emptyRangeIsFlat() {
        assertEquals(0, EqualizerBands.clampLevel(700, IntRange.EMPTY))
    }

    @Test
    fun presetIndexValidity() {
        assertTrue(EqualizerBands.usesSystemPreset(0, 10))
        assertTrue(EqualizerBands.usesSystemPreset(9, 10))
        assertFalse(EqualizerBands.usesSystemPreset(10, 10)) // an unknown index behaves like "Personalizzato"
        assertFalse(EqualizerBands.usesSystemPreset(EQ_PRESET_CUSTOM, 10))
        assertFalse(EqualizerBands.usesSystemPreset(0, 0))
    }

    @Test
    fun bassBoostStrengthAndWish() {
        assertEquals(1000.toShort(), EqualizerBands.bassBoostStrength(5000))
        assertEquals(0.toShort(), EqualizerBands.bassBoostStrength(-3))
        assertTrue(EqualizerBands.wantsBassBoost(EffectSettings(true, EQ_PRESET_CUSTOM, emptyList(), 300)))
        assertFalse(EqualizerBands.wantsBassBoost(EffectSettings(false, EQ_PRESET_CUSTOM, emptyList(), 300)))
        assertFalse(EqualizerBands.wantsBassBoost(EffectSettings(true, EQ_PRESET_CUSTOM, emptyList(), 0)))
    }

    @Test
    fun platformValuesAreConverted() {
        assertEquals(60, EqualizerBands.milliHzToHz(60_000))
        assertEquals(14_000, EqualizerBands.milliHzToHz(14_000_000))
        assertEquals(231, EqualizerBands.milliHzToHz(230_500))
        assertEquals(-1500..1500, EqualizerBands.levelRange(shortArrayOf(-1500, 1500)))
        assertEquals(-1500..1500, EqualizerBands.levelRange(shortArrayOf(1500, -1500)))
        assertNull(EqualizerBands.levelRange(shortArrayOf(1)))
        assertNull(EqualizerBands.levelRange(null))
    }

    @Test
    fun presetLevelsArePaddedToTheBands() {
        val info = EqualizerInfo(
            bandCount = 3,
            centerFrequenciesHz = listOf(60, 1000, 14000),
            bandLevelRangeMb = range,
            presetNames = listOf("Normal", "Rock"),
            bassBoostSupported = true,
            presetBandLevelsMb = listOf(listOf(300, 0, 300)),
        )
        assertEquals(listOf(300, 0, 300), info.presetLevels(0))
        assertEquals(listOf(0, 0, 0), info.presetLevels(1))
        assertNull(info.presetLevels(2))
        assertNull(info.presetLevels(EQ_PRESET_CUSTOM))
        assertTrue(info.isAvailable)
        assertFalse(EqualizerInfo.UNAVAILABLE.isAvailable)
    }
}
