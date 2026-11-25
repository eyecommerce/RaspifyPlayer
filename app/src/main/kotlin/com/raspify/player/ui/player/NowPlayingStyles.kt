package com.raspify.player.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.raspify.player.ui.theme.LocalArtworkColors

/** Cross-fade of the backdrop colors when the song changes. */
private const val NowPlayingStyleFadeMs = 600

/**
 * The "Sfumato" Now Playing backdrop (`NowPlayingStyle.GRADIENT`): no picture, a deep vertical gradient from a color
 * of the artwork at the top into the background at the bottom, with a soft accent glow behind the cover. It falls
 * back to the theme colors while the artwork colors are unknown (or artwork theming is off).
 *
 * @param modifier usually fills the screen.
 */
@Composable
internal fun NowPlayingGradientBackdrop(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val artworkColors = LocalArtworkColors.current
    val top by animateColorAsState(
        targetValue = artworkColors?.backdrop(darkTheme = true)?.let { lerp(it, Color.White, 0.06f) }
            ?: lerp(colors.background, colors.primary, 0.22f),
        animationSpec = tween(NowPlayingStyleFadeMs),
        label = "nowPlayingGradientTop",
    )
    val glow by animateColorAsState(
        targetValue = colors.primary.copy(alpha = 0.20f),
        animationSpec = tween(NowPlayingStyleFadeMs),
        label = "nowPlayingGradientGlow",
    )
    val bottom = colors.background
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val vertical = Brush.verticalGradient(
                    0f to top,
                    0.55f to lerp(top, bottom, 0.55f),
                    1f to bottom,
                )
                val radial = Brush.radialGradient(
                    colors = listOf(glow, Color.Transparent),
                    center = Offset(size.width / 2f, size.height * 0.32f),
                    radius = size.maxDimension * 0.55f,
                )
                onDrawBehind {
                    drawRect(vertical)
                    drawRect(radial)
                }
            },
    )
}

/**
 * The "Essenziale" Now Playing backdrop (`NowPlayingStyle.MINIMAL`): the plain dark background with the faintest
 * lift towards the top, so the cover and the controls stand alone.
 *
 * @param modifier usually fills the screen.
 */
@Composable
internal fun NowPlayingMinimalBackdrop(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val top = colors.surfaceContainerLow
    val bottom = colors.background
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind { drawRect(Brush.verticalGradient(listOf(top, bottom))) },
    )
}
