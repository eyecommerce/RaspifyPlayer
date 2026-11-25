package com.raspify.player.ui.theme

import com.raspify.player.data.prefs.AccentColor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The accent-driven roles of a brand color scheme, as ARGB ints (pure values: [AccentPalette] is testable on the
 * JVM without Compose or Android).
 *
 * Background and surfaces are not accent-driven: they stay the brand's near-black (dark) or near-white (light).
 */
internal data class AccentRoles(
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val inversePrimary: Int,
    val secondary: Int,
    val onSecondary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiary: Int,
    val onTertiary: Int,
)

/**
 * The seven accent presets of Settings → "Aspetto" (`AppSettings.accentColor`) and the roles derived from them.
 *
 * RASPBERRY is the brand look and returns exactly the base brand roles. Every other preset has a hand-picked seed per
 * theme (readable on the brand background, at least 3:1), from which the containers and the secondary roles are
 * derived in HSL, the same way artwork tinting derives them, and `on` colors are picked for contrast.
 */
internal object AccentPalette {

    /** Brand dark background (`NightBackground`). */
    const val DARK_BACKGROUND: Int = 0xFF0D0E12.toInt()

    /** Brand light background. */
    const val LIGHT_BACKGROUND: Int = 0xFFFAFAFC.toInt()

    private const val WHITE: Int = 0xFFFFFFFF.toInt()

    /** Near-black text for light accents (a little lifted from pure black). */
    private const val INK: Int = 0xFF101114.toInt()

    /** White text is preferred on an accent as long as it reaches this contrast. */
    private const val PREFERRED_WHITE_CONTRAST = 4.5

    /** The base brand roles of the dark scheme (raspberry). */
    private val RaspberryDark = AccentRoles(
        primary = 0xFFE0245E.toInt(),
        onPrimary = WHITE,
        primaryContainer = 0xFF5E1030.toInt(),
        onPrimaryContainer = 0xFFFFD9E2.toInt(),
        inversePrimary = 0xFFB0124A.toInt(),
        secondary = 0xFFE6BAC7.toInt(),
        onSecondary = 0xFF3F1F2A.toInt(),
        secondaryContainer = 0xFF3A1B27.toInt(),
        onSecondaryContainer = 0xFFFFD9E2.toInt(),
        tertiary = 0xFFF4B66C.toInt(),
        onTertiary = 0xFF462A00.toInt(),
    )

    /** The base brand roles of the light scheme (raspberry). */
    private val RaspberryLight = AccentRoles(
        primary = 0xFFC8205A.toInt(),
        onPrimary = WHITE,
        primaryContainer = 0xFFFFD9E2.toInt(),
        onPrimaryContainer = 0xFF3F0017.toInt(),
        inversePrimary = 0xFFFFB1C5.toInt(),
        secondary = 0xFF74565F.toInt(),
        onSecondary = WHITE,
        secondaryContainer = 0xFFFBE3EA.toInt(),
        onSecondaryContainer = 0xFF2B151C.toInt(),
        tertiary = 0xFF855400.toInt(),
        onTertiary = WHITE,
    )

    /** The main accent color of [accent] in the dark ([dark] true) or light theme. */
    fun seed(accent: AccentColor, dark: Boolean): Int = when (accent) {
        AccentColor.RASPBERRY -> if (dark) RaspberryDark.primary else RaspberryLight.primary
        AccentColor.OCEAN -> if (dark) 0xFF3B8EEA.toInt() else 0xFF1F6FC5.toInt()
        AccentColor.EMERALD -> if (dark) 0xFF1DB77A.toInt() else 0xFF0E8A5A.toInt()
        AccentColor.SUNSET -> if (dark) 0xFFFF6B3D.toInt() else 0xFFD2491C.toInt()
        AccentColor.VIOLET -> if (dark) 0xFF9B6BFF.toInt() else 0xFF6D3FD6.toInt()
        AccentColor.AMBER -> if (dark) 0xFFF5B42A.toInt() else 0xFFA86A00.toInt()
        AccentColor.MONO -> if (dark) 0xFFE7E8EE.toInt() else 0xFF2A2C33.toInt()
    }

    /** The second color used next to the accent (gradient badges, the Home glow). */
    private fun tertiarySeed(accent: AccentColor, dark: Boolean): Int = when (accent) {
        // Amber would blend into the brand's amber tertiary: pair it with a warm coral instead.
        AccentColor.AMBER -> if (dark) 0xFFFF8FA3.toInt() else 0xFFB3264F.toInt()
        AccentColor.MONO -> if (dark) 0xFFB9BCC6.toInt() else 0xFF5B5E68.toInt()
        else -> if (dark) RaspberryDark.tertiary else RaspberryLight.tertiary
    }

    /** Every accent-driven role of [accent] for the dark ([dark] true) or light brand scheme. */
    fun roles(accent: AccentColor, dark: Boolean): AccentRoles {
        if (accent == AccentColor.RASPBERRY) return if (dark) RaspberryDark else RaspberryLight
        val seed = seed(accent, dark)
        val hsl = toHsl(seed)
        val h = hsl[0]
        // MONO derives pure greys (its seeds carry a faint blue only to sit well on the brand surfaces).
        val s = if (accent == AccentColor.MONO) 0f else hsl[1]
        val tertiary = tertiarySeed(accent, dark)
        return if (dark) {
            AccentRoles(
                primary = seed,
                onPrimary = bestContentColor(seed),
                primaryContainer = fromHsl(h, min(s, 0.6f), 0.24f),
                onPrimaryContainer = fromHsl(h, min(s, 0.7f), 0.90f),
                inversePrimary = fromHsl(h, s, 0.40f),
                secondary = fromHsl(h, s * 0.45f, 0.78f),
                onSecondary = fromHsl(h, min(s * 0.5f, 0.4f), 0.16f),
                secondaryContainer = fromHsl(h, min(s * 0.5f, 0.4f), 0.20f),
                onSecondaryContainer = fromHsl(h, min(s * 0.5f, 0.5f), 0.90f),
                tertiary = tertiary,
                onTertiary = bestContentColor(tertiary),
            )
        } else {
            AccentRoles(
                primary = seed,
                onPrimary = bestContentColor(seed),
                primaryContainer = fromHsl(h, min(s, 0.7f), 0.90f),
                onPrimaryContainer = fromHsl(h, min(s, 0.7f), 0.14f),
                inversePrimary = fromHsl(h, s, 0.80f),
                secondary = fromHsl(h, s * 0.35f, 0.38f),
                onSecondary = WHITE,
                secondaryContainer = fromHsl(h, min(s * 0.5f, 0.5f), 0.92f),
                onSecondaryContainer = fromHsl(h, min(s * 0.5f, 0.5f), 0.14f),
                tertiary = tertiary,
                onTertiary = bestContentColor(tertiary),
            )
        }
    }

    /** White when it reads well enough on [background], otherwise whichever of white and near-black reads best. */
    fun bestContentColor(background: Int): Int {
        val white = contrastRatio(WHITE, background)
        if (white >= PREFERRED_WHITE_CONTRAST) return WHITE
        return if (contrastRatio(INK, background) > white) INK else WHITE
    }

    /** WCAG relative luminance of an opaque ARGB color, 0 (black) .. 1 (white). */
    fun luminance(argb: Int): Double {
        fun channel(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel((argb shr 16) and 0xFF) +
            0.7152 * channel((argb shr 8) and 0xFF) +
            0.0722 * channel(argb and 0xFF)
    }

    /** WCAG contrast ratio between two opaque colors, 1..21. */
    fun contrastRatio(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** Hue (0..360), saturation and lightness (0..1) of an ARGB color. */
    fun toHsl(argb: Int): FloatArray {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val l = (maxC + minC) / 2f
        if (maxC == minC) return floatArrayOf(0f, 0f, l)
        val d = maxC - minC
        val s = if (l > 0.5f) d / (2f - maxC - minC) else d / (maxC + minC)
        val h = when (maxC) {
            r -> (g - b) / d + (if (g < b) 6f else 0f)
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        } * 60f
        return floatArrayOf(h, s, l)
    }

    /** An opaque ARGB color from hue (any value, wrapped to 0..360), saturation and lightness (clamped to 0..1). */
    fun fromHsl(hue: Float, saturation: Float, lightness: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val l = lightness.coerceIn(0f, 1f)
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r, g, b) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun channel(v: Float): Int = ((v + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }
}
