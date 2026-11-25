package com.raspify.player.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.raspify.player.data.prefs.AccentColor
import com.raspify.player.data.prefs.ThemeMode

/** True when [RaspifyTheme] resolved to a dark theme (brand, dynamic or not). */
val LocalDarkTheme = staticCompositionLocalOf { true }

/**
 * Whether the user enabled artwork tinting (`AppSettings.artworkTheming`). It is the default of
 * [ArtworkTheme]'s `enabled` parameter, so screens normally do not need to read the settings themselves.
 */
val LocalArtworkThemingEnabled = staticCompositionLocalOf { true }

/** The scheme picked by [RaspifyTheme] before any artwork tinting: the base every [ArtworkTheme] derives from. */
internal val LocalBaseColorScheme = staticCompositionLocalOf<ColorScheme> { RaspifyDarkColorScheme }

/**
 * The dark counterpart of the scheme picked by [RaspifyTheme]: the same choice (brand with its accent, or Material
 * You) in its dark variant. Screens that are always dark (Now Playing) start from it.
 */
internal val LocalDarkBaseColorScheme = staticCompositionLocalOf<ColorScheme> { RaspifyDarkColorScheme }

/**
 * Root theme of the app.
 *
 * @param themeMode dark (default, the brand look), light, or follow the system.
 * @param dynamicColor use Material You wallpaper colors on Android 12+ instead of the brand palette
 *   (and its accent). Ignored on older versions.
 * @param artworkTheming whether [ArtworkTheme] tints screens with artwork colors (user setting); exposed
 *   to descendants through [LocalArtworkThemingEnabled].
 * @param accentColor the accent preset (`AppSettings.accentColor`) applied to the brand dark and light schemes
 *   (see [brandColorScheme]). Material You, when on and available, wins over it; artwork tinting ([ArtworkTheme])
 *   still derives from whichever scheme is picked.
 * @param content the app content.
 *
 * Also keeps the transparent, edge-to-edge system bars' icon colors in sync with the resolved theme.
 */
@Composable
fun RaspifyTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    dynamicColor: Boolean = false,
    artworkTheming: Boolean = true,
    accentColor: AccentColor = AccentColor.RASPBERRY,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val context = LocalContext.current
    val colorScheme = remember(darkTheme, dynamicColor, accentColor, context) {
        when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            else -> brandColorScheme(dark = darkTheme, accent = accentColor)
        }
    }
    val darkColorScheme = remember(colorScheme, darkTheme, dynamicColor, accentColor, context) {
        when {
            darkTheme -> colorScheme
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicDarkColorScheme(context)
            else -> brandColorScheme(dark = true, accent = accentColor)
        }
    }

    ThemeSystemBars(darkTheme = darkTheme)

    CompositionLocalProvider(
        LocalDarkTheme provides darkTheme,
        LocalArtworkThemingEnabled provides artworkTheming,
        LocalBaseColorScheme provides colorScheme,
        LocalDarkBaseColorScheme provides darkColorScheme,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = RaspifyTypography,
            shapes = RaspifyShapes,
            content = content,
        )
    }
}
