package com.raspify.player.playback.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEngineFadeTest {

    private val eps = 1e-4f
    private val albumA1 = FadeItem(isRadio = false, album = AlbumKey("s", "A"))
    private val albumA2 = FadeItem(isRadio = false, album = AlbumKey("s", "A"))
    private val albumB = FadeItem(isRadio = false, album = AlbumKey("s", "B"))
    private val otherSourceA = FadeItem(isRadio = false, album = AlbumKey("t", "A"))
    private val noAlbum = FadeItem(isRadio = false, album = null)
    private val radio = FadeItem(isRadio = true, album = null)

    @Test
    fun sameAlbumRule() {
        assertFalse(FadePolicy.transitionFades(albumA1, albumA2, skipSameAlbum = true))
        assertTrue(FadePolicy.transitionFades(albumA1, albumA2, skipSameAlbum = false))
        assertTrue(FadePolicy.transitionFades(albumA1, albumB, skipSameAlbum = true))
        assertTrue(FadePolicy.transitionFades(albumA1, otherSourceA, skipSameAlbum = true))
        // Unknown albums never count as the same album.
        assertTrue(FadePolicy.transitionFades(noAlbum, noAlbum, skipSameAlbum = true))
    }

    @Test
    fun radioIsNeverFaded() {
        assertFalse(FadePolicy.transitionFades(radio, albumA1, skipSameAlbum = false))
        assertFalse(FadePolicy.transitionFades(albumA1, radio, skipSameAlbum = false))
        assertEquals(0L, FadePolicy.fadeInMs(FadeTransition.MANUAL, 5000, false, null, radio))
        assertEquals(0L, FadePolicy.fadeInMs(FadeTransition.NATURAL, 5000, false, albumA1, radio))
        assertEquals(0L, FadePolicy.fadeOutMs(5000, false, radio, radio, 200_000L))
        assertEquals(0L, FadePolicy.fadeOutMs(5000, false, albumA1, radio, 200_000L))
    }

    @Test
    fun naturalTransitionFadesInOverN() {
        assertEquals(5000L, FadePolicy.fadeInMs(FadeTransition.NATURAL, 5000, true, albumA1, albumB))
        assertEquals(0L, FadePolicy.fadeInMs(FadeTransition.NATURAL, 5000, true, albumA1, albumA2))
        assertEquals(5000L, FadePolicy.fadeInMs(FadeTransition.NATURAL, 5000, false, albumA1, albumA2))
        assertEquals(0L, FadePolicy.fadeInMs(FadeTransition.NATURAL, 5000, true, null, albumA2))
    }

    @Test
    fun manualSkipFadesInShortly() {
        assertEquals(1000L, FadePolicy.fadeInMs(FadeTransition.MANUAL, 8000, true, albumA1, albumA2))
        assertEquals(400L, FadePolicy.fadeInMs(FadeTransition.MANUAL, 400, true, null, albumB))
        assertEquals(0L, FadePolicy.fadeInMs(FadeTransition.MANUAL, 8000, true, albumA1, null))
    }

    @Test
    fun offMeansNoFade() {
        assertEquals(0L, FadePolicy.fadeInMs(FadeTransition.MANUAL, 0, true, albumA1, albumB))
        assertEquals(0L, FadePolicy.fadeInMs(FadeTransition.NATURAL, 0, true, albumA1, albumB))
        assertEquals(0L, FadePolicy.fadeOutMs(0, true, albumA1, albumB, 200_000L))
    }

    @Test
    fun fadeOutNeedsANextItemAndADuration() {
        assertEquals(6000L, FadePolicy.fadeOutMs(6000, true, albumA1, albumB, 200_000L))
        assertEquals(0L, FadePolicy.fadeOutMs(6000, true, albumA1, null, 200_000L))
        assertEquals(0L, FadePolicy.fadeOutMs(6000, true, albumA1, albumB, 0L))
        assertEquals(0L, FadePolicy.fadeOutMs(6000, true, albumA1, albumA2, 200_000L))
        assertEquals(6000L, FadePolicy.fadeOutMs(6000, false, albumA1, albumA2, 200_000L))
        // A short song fades over at most a third of itself.
        assertEquals(3000L, FadePolicy.fadeOutMs(12000, true, albumA1, albumB, 9000L))
    }

    @Test
    fun envelopes() {
        assertEquals(0f, FadePolicy.fadeInGain(0L, 4000L), eps)
        assertEquals(0.25f, FadePolicy.fadeInGain(2000L, 4000L), eps)
        assertEquals(1f, FadePolicy.fadeInGain(4000L, 4000L), eps)
        assertEquals(1f, FadePolicy.fadeInGain(9000L, 4000L), eps)
        assertEquals(0f, FadePolicy.fadeInGain(-50L, 4000L), eps)
        assertEquals(1f, FadePolicy.fadeInGain(0L, 0L), eps)

        assertEquals(1f, FadePolicy.fadeOutGain(100_000L, 200_000L, 4000L), eps)
        assertEquals(1f, FadePolicy.fadeOutGain(196_000L, 200_000L, 4000L), eps)
        assertEquals(0.25f, FadePolicy.fadeOutGain(198_000L, 200_000L, 4000L), eps)
        assertEquals(0f, FadePolicy.fadeOutGain(200_000L, 200_000L, 4000L), eps)
        assertEquals(0f, FadePolicy.fadeOutGain(201_000L, 200_000L, 4000L), eps)
        assertEquals(1f, FadePolicy.fadeOutGain(199_000L, 200_000L, 0L), eps)
        assertEquals(1f, FadePolicy.fadeOutGain(199_000L, 0L, 4000L), eps)
    }

    @Test
    fun curveIsClampedAndMonotonic() {
        assertEquals(0f, FadePolicy.curve(-1f), eps)
        assertEquals(1f, FadePolicy.curve(2f), eps)
        assertEquals(1f, FadePolicy.curve(Float.NaN), eps)
        var last = -1f
        for (i in 0..100) {
            val v = FadePolicy.curve(i / 100f)
            assertTrue(v >= last)
            last = v
        }
    }

    @Test
    fun tickPacing() {
        // Running fade-in: fast.
        assertEquals(FadePolicy.TICK_FADING_MS, FadePolicy.nextTickDelayMs(1000L, 200_000L, 5000L, 2000L, 1f))
        // No fade-out planned: idle.
        assertEquals(FadePolicy.TICK_IDLE_MS, FadePolicy.nextTickDelayMs(1000L, 200_000L, 0L, 0L, 1f))
        // Far from the fade-out: idle at most.
        assertEquals(FadePolicy.TICK_IDLE_MS, FadePolicy.nextTickDelayMs(1000L, 200_000L, 5000L, 0L, 1f))
        // Just before it: wait exactly until it starts.
        assertEquals(400L, FadePolicy.nextTickDelayMs(194_600L, 200_000L, 5000L, 0L, 1f))
        // At double speed media time runs twice as fast.
        assertEquals(200L, FadePolicy.nextTickDelayMs(194_600L, 200_000L, 5000L, 0L, 2f))
        // Inside the fade-out: fast.
        assertEquals(FadePolicy.TICK_FADING_MS, FadePolicy.nextTickDelayMs(197_000L, 200_000L, 5000L, 0L, 1f))
    }

    @Test
    fun capToDuration() {
        assertEquals(5000L, FadePolicy.capToDuration(5000L, 0L))
        assertEquals(2000L, FadePolicy.capToDuration(5000L, 6000L))
        assertEquals(5000L, FadePolicy.capToDuration(5000L, 600_000L))
    }
}
