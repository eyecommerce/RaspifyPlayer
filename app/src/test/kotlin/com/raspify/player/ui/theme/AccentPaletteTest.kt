package com.raspify.player.ui.theme

import com.raspify.player.data.prefs.AccentColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentPaletteTest {

    private fun hex(argb: Int) = "#%08X".format(argb)

    @Test
    fun raspberryKeepsTheV1BrandRoles() {
        val dark = AccentPalette.roles(AccentColor.RASPBERRY, dark = true)
        assertEquals(0xFFE0245E.toInt(), dark.primary)
        assertEquals(0xFFFFFFFF.toInt(), dark.onPrimary)
        assertEquals(0xFF5E1030.toInt(), dark.primaryContainer)
        assertEquals(0xFFF4B66C.toInt(), dark.tertiary)
        val light = AccentPalette.roles(AccentColor.RASPBERRY, dark = false)
        assertEquals(0xFFC8205A.toInt(), light.primary)
        assertEquals(0xFFFFD9E2.toInt(), light.primaryContainer)
        assertEquals(0xFF855400.toInt(), light.tertiary)
    }

    @Test
    fun everyAccentHasItsOwnSeedInBothThemes() {
        for (dark in listOf(true, false)) {
            val seeds = AccentColor.entries.map { AccentPalette.seed(it, dark) }
            assertEquals("dark=$dark", seeds.size, seeds.toSet().size)
        }
    }

    @Test
    fun primaryIsTheSeed() {
        for (accent in AccentColor.entries) {
            for (dark in listOf(true, false)) {
                assertEquals("$accent dark=$dark", AccentPalette.seed(accent, dark), AccentPalette.roles(accent, dark).primary)
            }
        }
    }

    @Test
    fun accentReadsOnTheBrandBackground() {
        for (accent in AccentColor.entries) {
            val dark = AccentPalette.contrastRatio(AccentPalette.seed(accent, true), AccentPalette.DARK_BACKGROUND)
            val light = AccentPalette.contrastRatio(AccentPalette.seed(accent, false), AccentPalette.LIGHT_BACKGROUND)
            assertTrue("$accent on dark: $dark", dark >= 4.0)
            assertTrue("$accent on light: $light", light >= 4.0)
        }
    }

    @Test
    fun contentOnTheAccentIsReadable() {
        for (accent in AccentColor.entries) {
            for (dark in listOf(true, false)) {
                val roles = AccentPalette.roles(accent, dark)
                val onPrimary = AccentPalette.contrastRatio(roles.onPrimary, roles.primary)
                val onContainer = AccentPalette.contrastRatio(roles.onPrimaryContainer, roles.primaryContainer)
                val onSecondaryContainer = AccentPalette.contrastRatio(roles.onSecondaryContainer, roles.secondaryContainer)
                assertTrue("$accent dark=$dark onPrimary $onPrimary", onPrimary >= 4.0)
                assertTrue("$accent dark=$dark onPrimaryContainer $onContainer", onContainer >= 4.5)
                assertTrue("$accent dark=$dark onSecondaryContainer $onSecondaryContainer", onSecondaryContainer >= 4.5)
            }
        }
    }

    @Test
    fun darkContainersAreDarkAndLightContainersLight() {
        for (accent in AccentColor.entries) {
            val dark = AccentPalette.roles(accent, dark = true)
            val light = AccentPalette.roles(accent, dark = false)
            assertTrue("$accent ${hex(dark.primaryContainer)}", AccentPalette.luminance(dark.primaryContainer) < 0.2)
            assertTrue("$accent ${hex(light.primaryContainer)}", AccentPalette.luminance(light.primaryContainer) > 0.6)
        }
    }

    @Test
    fun monoIsNeutral() {
        val roles = AccentPalette.roles(AccentColor.MONO, dark = true)
        for (color in listOf(roles.primaryContainer, roles.secondary, roles.secondaryContainer)) {
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            assertTrue("${hex(color)} is grey", maxOf(r, g, b) - minOf(r, g, b) <= 12)
        }
    }

    @Test
    fun bestContentColorPrefersWhiteWhenReadable() {
        assertEquals(0xFFFFFFFF.toInt(), AccentPalette.bestContentColor(0xFF1F6FC5.toInt()))
        assertEquals(0xFF101114.toInt(), AccentPalette.bestContentColor(0xFFF5B42A.toInt()))
        assertEquals(0xFF101114.toInt(), AccentPalette.bestContentColor(0xFFFFFFFF.toInt()))
    }

    @Test
    fun hslRoundTrip() {
        val samples = listOf(0xFFE0245E, 0xFF3B8EEA, 0xFF1DB77A, 0xFF808080, 0xFF000000, 0xFFFFFFFF, 0xFF9B6BFF)
            .map { it.toInt() }
        for (color in samples) {
            val hsl = AccentPalette.toHsl(color)
            val back = AccentPalette.fromHsl(hsl[0], hsl[1], hsl[2])
            for (shift in listOf(16, 8, 0)) {
                val expected = (color shr shift) and 0xFF
                val actual = (back shr shift) and 0xFF
                assertTrue("${hex(color)} -> ${hex(back)}", kotlin.math.abs(expected - actual) <= 1)
            }
        }
    }

    @Test
    fun fromHslClampsAndWrapsInput() {
        assertEquals(AccentPalette.fromHsl(10f, 0.5f, 0.5f), AccentPalette.fromHsl(370f, 0.5f, 0.5f))
        assertEquals(0xFFFFFFFF.toInt(), AccentPalette.fromHsl(0f, 2f, 1.5f))
        assertEquals(0xFF000000.toInt(), AccentPalette.fromHsl(-20f, -1f, -1f))
    }

    @Test
    fun contrastExtremes() {
        assertEquals(21.0, AccentPalette.contrastRatio(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01)
        assertEquals(1.0, AccentPalette.contrastRatio(0xFF777777.toInt(), 0xFF777777.toInt()), 0.0001)
    }
}
