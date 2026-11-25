package com.raspify.player.ui.radio

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raspify.player.R

/**
 * The "IN DIRETTA" badge of live items: a small pill in the accent color with a softly pulsing dot.
 * Now Playing shows it in place of the seek bar and the mini player next to the station name, whenever
 * `PlaybackUiState.isLive`; the Radio screens show it on the station that is playing.
 *
 * @param modifier extra modifiers.
 * @param pulsing animate the dot (true while the stream actually plays).
 */
@Composable
fun LiveBadge(modifier: Modifier = Modifier, pulsing: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .background(colors.primary, CircleShape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val dotAlpha = if (pulsing) {
            val transition = rememberInfiniteTransition(label = "liveBadge")
            val alpha by transition.animateFloat(
                initialValue = 1f,
                targetValue = 0.35f,
                animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Reverse),
                label = "liveDot",
            )
            alpha
        } else {
            1f
        }
        Spacer(
            Modifier
                .size(6.dp)
                .alpha(dotAlpha)
                .background(colors.onPrimary, CircleShape),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = stringResource(R.string.radio_live),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp,
            ),
            color = colors.onPrimary,
            maxLines = 1,
        )
    }
}
