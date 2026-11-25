package com.raspify.player.ui.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioEditValidationTest {

    @Test
    fun validStationHasNoErrors() {
        val errors = RadioEditValidation.validate("  Radio Uno ", " https://radio.example/live.pls ")
        assertTrue(errors.isValid)
        assertNull(errors.name)
        assertNull(errors.url)
    }

    @Test
    fun nameErrors() {
        assertEquals(RadioNameError.MISSING, RadioEditValidation.nameError(""))
        assertEquals(RadioNameError.MISSING, RadioEditValidation.nameError("   "))
        assertEquals(RadioNameError.TOO_LONG, RadioEditValidation.nameError("x".repeat(RadioEditValidation.MAX_NAME_LENGTH + 1)))
        assertNull(RadioEditValidation.nameError("x".repeat(RadioEditValidation.MAX_NAME_LENGTH)))
    }

    @Test
    fun urlErrors() {
        assertEquals(RadioUrlError.MISSING, RadioEditValidation.urlError(" "))
        assertEquals(RadioUrlError.NOT_HTTP, RadioEditValidation.urlError("radio.example/stream"))
        assertEquals(RadioUrlError.NOT_HTTP, RadioEditValidation.urlError("rtsp://radio.example/stream"))
        assertEquals(RadioUrlError.INVALID, RadioEditValidation.urlError("http://"))
        assertEquals(RadioUrlError.INVALID, RadioEditValidation.urlError("http://radio example/stream"))
        assertNull(RadioEditValidation.urlError("HTTP://Radio.Example:8000/stream"))
        assertNull(RadioEditValidation.urlError("http://192.168.1.10:8000/;"))
    }

    @Test
    fun bothErrorsAtOnce() {
        val errors = RadioEditValidation.validate("", "ftp://x")
        assertFalse(errors.isValid)
        assertEquals(RadioNameError.MISSING, errors.name)
        assertEquals(RadioUrlError.NOT_HTTP, errors.url)
    }

    @Test
    fun hostLabel() {
        assertEquals("radio.example", radioHostLabel("https://www.radio.example:8443/live?x=1"))
        assertEquals("192.168.1.10", radioHostLabel("http://192.168.1.10:8000/stream"))
        assertEquals("not a url", radioHostLabel(" not a url "))
    }

    @Test
    fun tileHueIsStableAndInRange() {
        val hue = radioTileHue("Radio Uno")
        assertEquals(hue, radioTileHue("  radio uno "), 0f)
        for (name in listOf("", "a", "Radio Deejay", "ÀÈÌ", "x".repeat(500))) {
            val h = radioTileHue(name)
            assertTrue(h >= 0f && h < 360f)
        }
    }
}
