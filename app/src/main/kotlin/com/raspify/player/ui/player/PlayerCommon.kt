package com.raspify.player.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raspify.player.R

/**
 * Returns [value], or the last non-null value it had while it is null.
 *
 * The player surfaces use it so they keep drawing the last song while they animate away after the queue
 * was cleared (the mini player shrinking, Now Playing sliding down), instead of flashing empty.
 */
@Composable
internal fun <T : Any> rememberLastNonNull(value: T?): T? {
    val holder = remember { LastValueHolder<T>() }
    if (value != null) holder.value = value
    return holder.value
}

/** Plain (non-snapshot) holder: remembering the last value must not trigger recompositions by itself. */
private class LastValueHolder<T : Any> {
    var value: T? = null
}

/**
 * The play/pause button shared by the mini player and Now Playing.
 *
 * It shows "pause" while playback is requested ([isPlaying], which stays true while a stream buffers, so the
 * glyph does not flicker) and draws a spinning ring around itself while [isBuffering]: the button stays
 * usable, so a slow stream can still be paused.
 *
 * @param isPlaying playback is requested (`PlaybackUiState.isPlaying`).
 * @param isBuffering the player is buffering (`PlaybackUiState.isBuffering`).
 * @param onClick toggles playback (`PlayerConnection.togglePlayPause`).
 * @param modifier extra modifiers.
 * @param filled draw a filled circle in the (artwork-tinted) primary color: the big Now Playing button.
 *   Otherwise the glyph is drawn in the current content color on a transparent background.
 * @param size outer size of the button, buffering ring included.
 * @param iconSize size of the play/pause glyph.
 */
@Composable
internal fun PlayPauseButton(
    isPlaying: Boolean,
    isBuffering: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    size: Dp = 48.dp,
    iconSize: Dp = 28.dp,
) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(if (isPlaying) R.string.player_pause else R.string.player_play)
    val buttonModifier = Modifier
        .size(if (filled) size - FilledRingGap * 2 else size)
        .semantics { contentDescription = description }

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        if (isBuffering) {
            CircularProgressIndicator(
                modifier = Modifier
                    .matchParentSize()
                    .padding(if (filled) 0.dp else PlainRingInset),
                color = colors.primary,
                strokeWidth = if (filled) 3.dp else 2.dp,
                trackColor = Color.Transparent,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
            )
        }
        if (filled) {
            FilledIconButton(
                onClick = onClick,
                modifier = buttonModifier,
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                ),
            ) {
                PlayPauseGlyph(isPlaying = isPlaying, iconSize = iconSize)
            }
        } else {
            IconButton(onClick = onClick, modifier = buttonModifier) {
                PlayPauseGlyph(isPlaying = isPlaying, iconSize = iconSize)
            }
        }
    }
}

/** The play or pause icon, swapped with a quick fade and scale. Described by the enclosing button. */
@Composable
private fun PlayPauseGlyph(isPlaying: Boolean, iconSize: Dp) {
    AnimatedContent(
        targetState = isPlaying,
        transitionSpec = {
            (fadeIn(tween(GlyphSwapMs)) + scaleIn(tween(GlyphSwapMs), initialScale = 0.7f))
                .togetherWith(fadeOut(tween(GlyphSwapMs)) + scaleOut(tween(GlyphSwapMs), targetScale = 0.7f))
        },
        contentAlignment = Alignment.Center,
        label = "playPauseGlyph",
    ) { playing ->
        Icon(
            imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(iconSize),
        )
    }
}

/** Space between the big filled button and its buffering ring. */
private val FilledRingGap = 6.dp

/** Inset of the buffering ring inside a plain (transparent) button's touch target. */
private val PlainRingInset = 6.dp

/** Duration of the play/pause glyph swap. */
private const val GlyphSwapMs = 150
