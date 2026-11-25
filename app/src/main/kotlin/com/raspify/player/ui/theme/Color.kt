package com.raspify.player.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.raspify.player.data.prefs.AccentColor

/** The Raspify brand accent: raspberry red. */
val Raspberry = Color(0xFFE0245E)

/** Near-black app background of the dark theme. */
val NightBackground = Color(0xFF0D0E12)

/**
 * Brand dark scheme: near-black background, surfaces stepping up subtly (`#16181D`, `#1E2027`)
 * and a raspberry accent. This is the default look of the app.
 */
internal val RaspifyDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Raspberry,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF5E1030),
    onPrimaryContainer = Color(0xFFFFD9E2),
    inversePrimary = Color(0xFFB0124A),
    secondary = Color(0xFFE6BAC7),
    onSecondary = Color(0xFF3F1F2A),
    secondaryContainer = Color(0xFF3A1B27),
    onSecondaryContainer = Color(0xFFFFD9E2),
    tertiary = Color(0xFFF4B66C),
    onTertiary = Color(0xFF462A00),
    tertiaryContainer = Color(0xFF633F00),
    onTertiaryContainer = Color(0xFFFFDDB8),
    background = NightBackground,
    onBackground = Color(0xFFE7E8EE),
    surface = NightBackground,
    onSurface = Color(0xFFE7E8EE),
    surfaceVariant = Color(0xFF23262E),
    onSurfaceVariant = Color(0xFFA9ACB8),
    surfaceTint = Raspberry,
    inverseSurface = Color(0xFFE7E8EE),
    inverseOnSurface = Color(0xFF1E2027),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF5C606C),
    outlineVariant = Color(0xFF2F323B),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF2B2E37),
    surfaceContainer = Color(0xFF16181D),
    surfaceContainerHigh = Color(0xFF1E2027),
    surfaceContainerHighest = Color(0xFF272A32),
    surfaceContainerLow = Color(0xFF121418),
    surfaceContainerLowest = Color(0xFF08090C),
    surfaceDim = NightBackground,
)

/** Brand light scheme: clean near-white surfaces with a slightly deeper raspberry for contrast. */
internal val RaspifyLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFFC8205A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFD9E2),
    onPrimaryContainer = Color(0xFF3F0017),
    inversePrimary = Color(0xFFFFB1C5),
    secondary = Color(0xFF74565F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFBE3EA),
    onSecondaryContainer = Color(0xFF2B151C),
    tertiary = Color(0xFF855400),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDDB8),
    onTertiaryContainer = Color(0xFF2A1700),
    background = Color(0xFFFAFAFC),
    onBackground = Color(0xFF1A1B20),
    surface = Color(0xFFFAFAFC),
    onSurface = Color(0xFF1A1B20),
    surfaceVariant = Color(0xFFE4E5EC),
    onSurfaceVariant = Color(0xFF5B5E68),
    surfaceTint = Color(0xFFC8205A),
    inverseSurface = Color(0xFF2E3036),
    inverseOnSurface = Color(0xFFF1F1F4),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF8A8D98),
    outlineVariant = Color(0xFFCFD1D8),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFAFAFC),
    surfaceContainer = Color(0xFFEEEEF2),
    surfaceContainerHigh = Color(0xFFE8E8ED),
    surfaceContainerHighest = Color(0xFFE2E2E8),
    surfaceContainerLow = Color(0xFFF4F4F7),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFDADAE0),
)

/**
 * True when this scheme has a dark background. Works for the brand schemes, Material You dynamic
 * schemes and artwork-tinted schemes alike, so screens can branch on it without knowing the settings.
 */
val ColorScheme.isDark: Boolean
    get() = background.luminance() < 0.5f

/**
 * The brand scheme of the dark ([dark] true) or light theme with the [accent] preset applied: the accent-driven roles
 * (primary, secondary, tertiary and their containers, surface tint) come from [AccentPalette]; background and
 * surfaces stay the brand ones. RASPBERRY returns [RaspifyDarkColorScheme] / [RaspifyLightColorScheme] themselves.
 */
internal fun brandColorScheme(dark: Boolean, accent: AccentColor): ColorScheme {
    val base = if (dark) RaspifyDarkColorScheme else RaspifyLightColorScheme
    if (accent == AccentColor.RASPBERRY) return base
    val roles = AccentPalette.roles(accent, dark)
    return base.copy(
        primary = Color(roles.primary),
        onPrimary = Color(roles.onPrimary),
        primaryContainer = Color(roles.primaryContainer),
        onPrimaryContainer = Color(roles.onPrimaryContainer),
        inversePrimary = Color(roles.inversePrimary),
        secondary = Color(roles.secondary),
        onSecondary = Color(roles.onSecondary),
        secondaryContainer = Color(roles.secondaryContainer),
        onSecondaryContainer = Color(roles.onSecondaryContainer),
        tertiary = Color(roles.tertiary),
        onTertiary = Color(roles.onTertiary),
        surfaceTint = Color(roles.primary),
    )
}
