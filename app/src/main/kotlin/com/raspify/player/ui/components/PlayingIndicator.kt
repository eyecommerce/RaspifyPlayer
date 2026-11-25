package com.raspify.player.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.raspify.player.R

/** Animation period of each bar, slightly different so the bars never move in sync. */
private val BarDurationsMs = listOf(520, 680, 440)

/** A constant [State], used for the bars when playback is paused. */
private class FixedFraction(override val value: Float) : State<Float>

/** Bar heights shown while paused. */
private val PausedBars: List<State<Float>> = listOf(FixedFraction(0.35f), FixedFraction(0.65f), FixedFraction(0.45f))

/**
 * Small "equalizer" of three bars marking the song that is currently loaded in the player.
 * The bars bounce while [isPlaying] and rest at fixed heights while paused.
 *
 * @param isPlaying animate the bars (playback running) or keep them still (paused).
 * @param modifier defaults to a 16dp square; pass a size to change it.
 * @param color bar color; defaults to the (possibly artwork-tinted) primary color.
 */
@Composable
fun PlayingIndicator(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val description = stringResource(if (isPlaying) R.string.ui_now_playing_indicator else R.string.ui_paused_indicator)
    val bars: List<State<Float>> = if (isPlaying) {
        val transition = rememberInfiniteTransition(label = "playingIndicator")
        BarDurationsMs.mapIndexed { index, durationMs ->
            transition.animateFloat(
                initialValue = 0.2f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(index * 140),
                ),
                label = "bar$index",
            )
        }
    } else {
        PausedBars
    }

    // Bar heights are read in the draw phase only: the animation redraws without recomposing.
    Canvas(
        modifier = modifier
            .size(16.dp)
            .semantics { contentDescription = description },
    ) {
        val count = bars.size
        val gap = size.width * 0.16f
        val barWidth = (size.width - gap * (count - 1)) / count
        bars.forEachIndexed { index, fraction ->
            val barHeight = size.height * fraction.value.coerceIn(0.12f, 1f)
            drawRoundRect(
                color = color,
                topLeft = Offset(x = index * (barWidth + gap), y = size.height - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}
