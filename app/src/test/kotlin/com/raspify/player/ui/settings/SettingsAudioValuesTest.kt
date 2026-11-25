package com.raspify.player.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsAudioValuesTest {

    @Test
    fun `preamp snaps to half a dB within plus or minus 6`() {
        assertEquals(1.5f, audioPreampFromSlider(1.4f), 0f)
        assertEquals(-3f, audioPreampFromSlider(-3.1f), 0f)
        assertEquals(6f, audioPreampFromSlider(9f), 0f)
        assertEquals(-6f, audioPreampFromSlider(-20f), 0f)
        assertEquals(0f, audioPreampFromSlider(Float.NaN), 0f)
        // No negative zero (it would read "-0").
        assertEquals(0f.toBits(), audioPreampFromSlider(-0.1f).toBits())
    }

    @Test
    fun `preamp slider position and label`() {
        assertEquals(6f, audioPreampToSlider(40f), 0f)
        assertEquals(0f, audioPreampToSlider(Float.NaN), 0f)
        assertEquals("+1,5 dB", audioPreampLabel(1.5f))
        assertEquals("−6 dB", audioPreampLabel(-6f))
        assertEquals("0 dB", audioPreampLabel(0f))
        assertEquals("0 dB", audioPreampLabel(-0.1f))
    }

    @Test
    fun `preamp slider has a stop every half dB`() {
        // 25 positions from -6 to +6: the two ends plus 23 in between.
        assertEquals(23, AUDIO_PREAMP_SLIDER_STEPS)
    }

    @Test
    fun `fade slider works in whole seconds up to 12`() {
        assertEquals(12, AUDIO_FADE_MAX_SECONDS)
        assertEquals(11, AUDIO_FADE_SLIDER_STEPS)
        assertEquals(0, audioFadeFromSlider(0.3f))
        assertEquals(4000, audioFadeFromSlider(3.6f))
        assertEquals(12000, audioFadeFromSlider(30f))
        assertEquals(0, audioFadeFromSlider(-2f))
        assertEquals(0, audioFadeFromSlider(Float.NaN))
    }

    @Test
    fun `saved fade duration as seconds`() {
        assertEquals(0, audioFadeSeconds(0))
        assertEquals(0, audioFadeSeconds(-500))
        assertEquals(3, audioFadeSeconds(2600))
        assertEquals(12, audioFadeSeconds(60_000))
    }
}
