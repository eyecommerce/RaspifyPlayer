package com.raspify.player.ui.settings

import com.raspify.player.data.prefs.EQ_PRESET_CUSTOM
import com.raspify.player.playback.audio.EqualizerInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class EqualizerLevelsTest {

    private val fiveBands = EqualizerInfo(
        bandCount = 5,
        centerFrequenciesHz = listOf(60, 230, 910, 3600, 14000),
        bandLevelRangeMb = -1500..1500,
        presetNames = listOf("Normal", "Classical", "Rock"),
        bassBoostSupported = true,
        presetBandLevelsMb = listOf(
            listOf(300, 0, 0, 0, 300),
            listOf(500, 300, -200, 400, 400),
            // "Rock" reported only partly: the missing bands read as flat.
            listOf(500, 300),
        ),
    )

    @Test
    fun `frequency labels use Hz below 1 kHz and an Italian decimal above`() {
        assertEquals("60 Hz", equalizerFrequencyLabel(60))
        assertEquals("910 Hz", equalizerFrequencyLabel(910))
        assertEquals("1 kHz", equalizerFrequencyLabel(1000))
        assertEquals("3,6 kHz", equalizerFrequencyLabel(3600))
        assertEquals("12,5 kHz", equalizerFrequencyLabel(12500))
        assertEquals("14 kHz", equalizerFrequencyLabel(14000))
        assertEquals("1 kHz", equalizerFrequencyLabel(1020))
        assertEquals("–", equalizerFrequencyLabel(0))
        assertEquals("–", equalizerFrequencyLabel(-5))
    }

    @Test
    fun `level labels are signed dB`() {
        assertEquals("+3 dB", equalizerLevelLabel(300))
        assertEquals("−1,5 dB", equalizerLevelLabel(-150))
        assertEquals("0 dB", equalizerLevelLabel(0))
        assertEquals("0 dB", equalizerLevelLabel(4))
        assertEquals("+0,5 dB", equalizerLevelLabel(50))
        assertEquals("+15 dB", equalizerLevelLabel(1500))
    }

    @Test
    fun `decimal formatting`() {
        assertEquals("0", equalizerDecimal(-0.01))
        assertEquals("-0,3", equalizerDecimal(-0.3))
        assertEquals("2,5", equalizerDecimal(2.45))
        assertEquals("0", equalizerDecimal(Double.NaN))
    }

    @Test
    fun `slider range follows the device and falls back when unusable`() {
        assertEquals(-1500..1500, equalizerSliderRange(fiveBands))
        assertEquals(-1500..1500, equalizerSliderRange(fiveBands.copy(bandLevelRangeMb = 0..0)))
        assertEquals(-1500..1500, equalizerSliderRange(fiveBands.copy(bandLevelRangeMb = 1200..-1200)))
        assertEquals(-3000..3000, equalizerSliderRange(fiveBands.copy(bandLevelRangeMb = -9000..9000)))
        assertEquals(-1200..1000, equalizerSliderRange(fiveBands.copy(bandLevelRangeMb = -1200..1000)))
    }

    @Test
    fun `slider value to millibels snaps to half a dB within the range`() {
        val range = -1500..1500
        assertEquals(0, equalizerSliderToMillibels(12f, range))
        assertEquals(50, equalizerSliderToMillibels(26f, range))
        assertEquals(-350, equalizerSliderToMillibels(-340f, range))
        assertEquals(1500, equalizerSliderToMillibels(1800f, range))
        assertEquals(-1500, equalizerSliderToMillibels(-99999f, range))
        assertEquals(0, equalizerSliderToMillibels(Float.NaN, range))
        assertEquals(200, equalizerSliderToMillibels(Float.NaN, 200..900))
    }

    @Test
    fun `preset chip selection`() {
        assertEquals(EQ_PRESET_CUSTOM, equalizerSelectedPreset(EQ_PRESET_CUSTOM, fiveBands))
        assertEquals(0, equalizerSelectedPreset(0, fiveBands))
        assertEquals(2, equalizerSelectedPreset(2, fiveBands))
        // An index this device lacks (saved elsewhere) behaves like "Personalizzato".
        assertEquals(EQ_PRESET_CUSTOM, equalizerSelectedPreset(7, fiveBands))
        assertEquals(EQ_PRESET_CUSTOM, equalizerSelectedPreset(-5, fiveBands))
        assertEquals(EQ_PRESET_CUSTOM, equalizerSelectedPreset(0, EqualizerInfo.UNAVAILABLE))
    }

    @Test
    fun `a valid preset shows its curve, flat where unknown`() {
        assertEquals(listOf(500, 300, -200, 400, 400), equalizerShownLevels(1, listOf(9, 9, 9, 9, 9), fiveBands))
        assertEquals(listOf(500, 300, 0, 0, 0), equalizerShownLevels(2, emptyList(), fiveBands))
        val noCurves = fiveBands.copy(presetBandLevelsMb = emptyList())
        assertEquals(listOf(0, 0, 0, 0, 0), equalizerShownLevels(0, listOf(100, 100, 100, 100, 100), noCurves))
    }

    @Test
    fun `custom shows the saved levels mapped onto the device bands`() {
        assertEquals(listOf(0, 0, 0, 0, 0), equalizerShownLevels(EQ_PRESET_CUSTOM, emptyList(), fiveBands))
        assertEquals(listOf(100, -200, 0, 0, 0), equalizerShownLevels(EQ_PRESET_CUSTOM, listOf(100, -200), fiveBands))
        // Longer lists (saved with another device) are cut, levels beyond the device range are clamped.
        assertEquals(
            listOf(1500, -1500, 0, 50, 60),
            equalizerShownLevels(EQ_PRESET_CUSTOM, listOf(2500, -3000, 0, 50, 60, 70, 80), fiveBands),
        )
        // An unknown preset index shows the custom levels too.
        assertEquals(listOf(100, 0, 0, 0, 0), equalizerShownLevels(9, listOf(100), fiveBands))
        assertEquals(emptyList<Int>(), equalizerShownLevels(EQ_PRESET_CUSTOM, listOf(100), EqualizerInfo.UNAVAILABLE))
    }

    @Test
    fun `moving a band writes the curve on screen with that band changed`() {
        val range = equalizerSliderRange(fiveBands)
        val presetCurve = equalizerShownLevels(1, emptyList(), fiveBands)
        assertEquals(listOf(500, 300, 700, 400, 400), equalizerLevelsAfterMove(presetCurve, 2, 700, range))
        assertEquals(listOf(500, 300, -1500, 400, 400), equalizerLevelsAfterMove(presetCurve, 2, -4000, range))
        assertEquals(presetCurve, equalizerLevelsAfterMove(presetCurve, 9, 700, range))
    }

    @Test
    fun `band count is capped`() {
        assertEquals(0, equalizerBandCount(EqualizerInfo.UNAVAILABLE))
        assertEquals(5, equalizerBandCount(fiveBands))
        assertEquals(EQUALIZER_MAX_BANDS, equalizerBandCount(fiveBands.copy(bandCount = 500)))
        assertEquals(0, equalizerBandCount(fiveBands.copy(bandCount = -3)))
    }

    @Test
    fun `bass boost slider and percentage`() {
        assertEquals(0, equalizerSliderToBassBoost(3f))
        assertEquals(450, equalizerSliderToBassBoost(447f))
        assertEquals(1000, equalizerSliderToBassBoost(1200f))
        assertEquals(0, equalizerSliderToBassBoost(-10f))
        assertEquals(0, equalizerSliderToBassBoost(Float.NaN))
        assertEquals(45, equalizerBassBoostPercent(450))
        assertEquals(100, equalizerBassBoostPercent(1000))
        assertEquals(100, equalizerBassBoostPercent(5000))
        assertEquals(0, equalizerBassBoostPercent(-1))
    }
}
