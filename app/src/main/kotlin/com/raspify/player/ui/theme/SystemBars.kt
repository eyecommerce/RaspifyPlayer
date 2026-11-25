package com.raspify.player.ui.theme

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import android.graphics.Color as AndroidColor

/**
 * Temporarily styles the (edge-to-edge, transparent) system bars for a full-screen surface whose
 * background differs from the app theme, e.g. a dark blurred artwork backdrop shown while the app is in
 * the light theme: with [darkBackground] true the status/navigation bar icons turn light.
 *
 * The theme's own style is restored when this leaves the composition, so simply call it from the
 * composable that owns that surface (for example the Now Playing screen).
 */
@Composable
fun SystemBarsStyle(darkBackground: Boolean) {
    val themeIsDark = LocalDarkTheme.current
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(activity, darkBackground, themeIsDark) {
        activity?.applySystemBarsStyle(darkBackground)
        onDispose { activity?.applySystemBarsStyle(themeIsDark) }
    }
}

/** Matches the system bar icons to the resolved app theme; used by [RaspifyTheme]. */
@Composable
internal fun ThemeSystemBars(darkTheme: Boolean) {
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(activity, darkTheme) {
        activity?.applySystemBarsStyle(darkTheme)
        onDispose { }
    }
}

/** Scrims used behind 3-button navigation on API levels that do not enforce contrast themselves. */
private val LightNavigationScrim = AndroidColor.argb(0xE6, 0xFF, 0xFF, 0xFF)
private val DarkNavigationScrim = AndroidColor.argb(0x80, 0x1B, 0x1B, 0x1B)

/**
 * Re-applies edge-to-edge with icon colors chosen by [darkBackground] instead of the system night mode
 * (the app theme can differ from it). Safe to call repeatedly.
 */
private fun ComponentActivity.applySystemBarsStyle(darkBackground: Boolean) {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT) { darkBackground },
        navigationBarStyle = SystemBarStyle.auto(LightNavigationScrim, DarkNavigationScrim) { darkBackground },
    )
}
