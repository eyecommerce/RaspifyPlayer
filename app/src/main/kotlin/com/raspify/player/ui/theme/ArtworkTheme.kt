package com.raspify.player.ui.theme

import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color

/**
 * The colors of the artwork of the closest enclosing [ArtworkTheme]; null when there is no artwork,
 * tinting is disabled, or the colors are not known yet. Handy for custom gradients, e.g.
 * `LocalArtworkColors.current?.backdrop(LocalDarkTheme.current)`.
 */
val LocalArtworkColors = compositionLocalOf<ArtworkColors?> { null }

/**
 * Tints [content] with colors taken from the artwork at [artworkUri] (detail screens, Now Playing).
 *
 * Overrides `primary`, `onPrimary`, `primaryContainer`, `onPrimaryContainer`, `inversePrimary`,
 * `secondary`, `onSecondary`, `secondaryContainer`, `onSecondaryContainer` and `surfaceTint` with
 * artwork-derived colors whose contrast against the current background is checked (accent >= 4.5:1).
 * Background and surfaces are left untouched so the screen keeps blending with the rest of the app.
 * Falls back to the brand theme while there is no artwork or the palette is still loading.
 *
 * @param artworkUri the cover to sample, usually an `ArtworkUris.cover(...)` content uri.
 * @param enabled set false to keep the brand colors; defaults to the user setting ([LocalArtworkThemingEnabled]).
 * @param animateChanges animate the color change (e.g. on track change). Set false for screens with
 *   large lists if the short re-tint animation causes jank.
 * @param content the tinted content; it can read the raw colors through [LocalArtworkColors].
 */
@Composable
fun ArtworkTheme(
    artworkUri: Uri?,
    enabled: Boolean = LocalArtworkThemingEnabled.current,
    animateChanges: Boolean = true,
    content: @Composable () -> Unit,
) {
    val artworkColors = rememberArtworkColors(if (enabled) artworkUri else null)
    val base = LocalBaseColorScheme.current
    val target = remember(base, artworkColors) { artworkColors?.let { base.tintedWith(it) } ?: base }
    val colorScheme = if (animateChanges) animateColorScheme(target) else target

    CompositionLocalProvider(LocalArtworkColors provides artworkColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MaterialTheme.typography,
            shapes = MaterialTheme.shapes,
            content = content,
        )
    }
}

/** Derives the accent roles of this scheme from [colors], keeping contrast against [ColorScheme.background]. */
internal fun ColorScheme.tintedWith(colors: ArtworkColors): ColorScheme {
    val dark = isDark
    val primary = colors.accentOn(background)
    val hsl = primary.toHsl()
    val hue = hsl[0]
    val saturation = hsl[1]
    val secondary = hslColor(hue, saturation * 0.45f, if (dark) 0.78f else 0.36f).withMinContrast(background, 4.5)
    return copy(
        primary = primary,
        onPrimary = primary.bestContentColor(),
        primaryContainer = hslColor(hue, saturation.coerceAtMost(0.6f), if (dark) 0.26f else 0.88f),
        onPrimaryContainer = hslColor(hue, saturation.coerceAtMost(0.7f), if (dark) 0.90f else 0.16f),
        inversePrimary = hslColor(hue, saturation, if (dark) 0.40f else 0.80f),
        secondary = secondary,
        onSecondary = secondary.bestContentColor(),
        secondaryContainer = hslColor(hue, (saturation * 0.5f).coerceAtMost(0.4f), if (dark) 0.21f else 0.90f),
        onSecondaryContainer = hslColor(hue, (saturation * 0.5f).coerceAtMost(0.5f), if (dark) 0.90f else 0.14f),
        surfaceTint = primary,
    )
}

/** Smoothly animates the artwork-driven roles of [target]; the other roles are taken as they are. */
@Composable
private fun animateColorScheme(target: ColorScheme): ColorScheme {
    val spec = remember { tween<Color>(durationMillis = 450) }
    val primary by animateColorAsState(target.primary, spec, label = "primary")
    val onPrimary by animateColorAsState(target.onPrimary, spec, label = "onPrimary")
    val primaryContainer by animateColorAsState(target.primaryContainer, spec, label = "primaryContainer")
    val onPrimaryContainer by animateColorAsState(target.onPrimaryContainer, spec, label = "onPrimaryContainer")
    val inversePrimary by animateColorAsState(target.inversePrimary, spec, label = "inversePrimary")
    val secondary by animateColorAsState(target.secondary, spec, label = "secondary")
    val onSecondary by animateColorAsState(target.onSecondary, spec, label = "onSecondary")
    val secondaryContainer by animateColorAsState(target.secondaryContainer, spec, label = "secondaryContainer")
    val onSecondaryContainer by animateColorAsState(target.onSecondaryContainer, spec, label = "onSecondaryContainer")
    val surfaceTint by animateColorAsState(target.surfaceTint, spec, label = "surfaceTint")
    return remember(
        target, primary, onPrimary, primaryContainer, onPrimaryContainer, inversePrimary,
        secondary, onSecondary, secondaryContainer, onSecondaryContainer, surfaceTint,
    ) {
        target.copy(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            inversePrimary = inversePrimary,
            secondary = secondary,
            onSecondary = onSecondary,
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = onSecondaryContainer,
            surfaceTint = surfaceTint,
        )
    }
}
