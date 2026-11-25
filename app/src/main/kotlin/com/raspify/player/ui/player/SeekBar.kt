@file:OptIn(ExperimentalMaterial3Api::class)

package com.raspify.player.ui.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.playback.PlayerConnection
import com.raspify.player.ui.util.formatTrackTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * The seek bar of Now Playing, bound to [player]. It collects [PlayerConnection.position] itself, so only
 * this small composable recomposes on every position tick, and seeks when the user releases the thumb.
 *
 * @param player the app player.
 * @param durationMs duration of the current song (`PlaybackUiState.durationMs`); 0 when unknown.
 * @param trackKey identity of the current song (its media id): a drag or a pending seek is dropped when the
 *   song changes.
 * @param modifier extra modifiers.
 */
@Composable
internal fun PlayerSeekBar(
    player: PlayerConnection,
    durationMs: Long,
    trackKey: Any?,
    modifier: Modifier = Modifier,
) {
    val positionMs by player.position.collectAsStateWithLifecycle()
    SeekBar(
        positionMs = positionMs,
        durationMs = durationMs,
        onSeek = player::seekTo,
        modifier = modifier,
        resetKey = trackKey,
    )
}

/**
 * A slim seek slider with the elapsed time on the left and the remaining time on the right.
 *
 * The thumb follows [positionMs] but never fights the user: while dragging it shows the finger position
 * (the times follow it too) and nothing is sent to the player; on release [onSeek] is called once, and the
 * requested position stays on screen until the player reports it (or a short timeout passes), so the thumb
 * does not jump back for a moment. The slider is disabled while the duration is unknown.
 *
 * The track (and the thumb center) runs 10dp inside each edge, like the time labels: give the seek bar
 * about 10dp less horizontal padding than the text it should line up with.
 *
 * @param positionMs current playback position.
 * @param durationMs duration of the song; 0 or less when unknown.
 * @param onSeek called with the position chosen by the user, on release.
 * @param modifier extra modifiers.
 * @param resetKey a change (e.g. the song's media id) drops any drag or pending seek in progress.
 */
@Composable
fun SeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (positionMs: Long) -> Unit,
    modifier: Modifier = Modifier,
    resetKey: Any? = null,
) {
    val seekable = durationMs > 0L
    // Finger position (0..1) while the user drags; null otherwise.
    var dragFraction by remember(resetKey) { mutableStateOf<Float?>(null) }
    // Position requested on release, shown until the player reports it.
    var pendingSeekMs by remember(resetKey) { mutableStateOf<Long?>(null) }
    val latestPositionMs by rememberUpdatedState(positionMs)

    val pending = pendingSeekMs
    LaunchedEffect(pending) {
        if (pending == null) return@LaunchedEffect
        withTimeoutOrNull(SeekSettleTimeoutMs) {
            snapshotFlow { latestPositionMs }.first { abs(it - pending) <= SeekToleranceMs }
        }
        pendingSeekMs = null
    }

    val fraction = when {
        !seekable -> 0f
        else -> dragFraction ?: ((pending ?: positionMs).toFloat() / durationMs).coerceIn(0f, 1f)
    }
    val shownPositionMs = if (seekable) (fraction * durationMs).toLong() else positionMs.coerceAtLeast(0L)
    val elapsedText = formatTrackTime(shownPositionMs)
    val remainingText = if (seekable) {
        stringResource(R.string.player_time_remaining, formatTrackTime(durationMs - shownPositionMs))
    } else {
        stringResource(R.string.player_time_unknown)
    }
    val sliderDescription = stringResource(R.string.player_seek)
    val positionStateText = stringResource(R.string.player_seek_state, elapsedText, formatTrackTime(durationMs))
    val interactionSource = remember { MutableInteractionSource() }

    Column(modifier = modifier.fillMaxWidth()) {
        Slider(
            value = fraction,
            onValueChange = { dragFraction = it },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = sliderDescription
                    stateDescription = positionStateText
                },
            enabled = seekable,
            onValueChangeFinished = {
                val target = dragFraction
                dragFraction = null
                if (target != null && durationMs > 0L) {
                    val targetMs = (target * durationMs).toLong()
                    pendingSeekMs = targetMs
                    onSeek(targetMs)
                }
            },
            interactionSource = interactionSource,
            thumb = { SeekThumb(interactionSource = interactionSource, visible = seekable) },
            track = { state -> SeekTrack(fraction = state.coercedValueAsFraction, enabled = seekable) },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ThumbSlot / 2),
        ) {
            val timeStyle = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            Text(text = elapsedText, style = timeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(text = remainingText, style = timeStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A round thumb that grows while it is pressed or dragged. Hidden while seeking is not possible. */
@Composable
private fun SeekThumb(interactionSource: MutableInteractionSource, visible: Boolean) {
    val pressed by interactionSource.collectIsPressedAsState()
    val dragged by interactionSource.collectIsDraggedAsState()
    val radius by animateDpAsState(
        targetValue = if (pressed || dragged) ThumbActiveRadius else ThumbRadius,
        label = "seekThumbRadius",
    )
    val color = if (visible) MaterialTheme.colorScheme.primary else Color.Transparent
    Spacer(
        modifier = Modifier
            .size(ThumbSlot)
            .drawBehind { drawCircle(color = color, radius = radius.toPx()) },
    )
}

/** A thin rounded track: the played part in the accent color, the rest as a faint line. */
@Composable
private fun SeekTrack(fraction: Float, enabled: Boolean) {
    val activeColor = MaterialTheme.colorScheme.primary
    val inactiveColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.22f else 0.12f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(TrackHeight),
    ) {
        val y = size.height / 2f
        val rtl = layoutDirection == LayoutDirection.Rtl
        val start = if (rtl) size.width else 0f
        val end = if (rtl) 0f else size.width
        drawLine(inactiveColor, Offset(start, y), Offset(end, y), strokeWidth = size.height, cap = StrokeCap.Round)
        if (enabled && fraction > 0f) {
            val activeEnd = start + (end - start) * fraction
            drawLine(activeColor, Offset(start, y), Offset(activeEnd, y), strokeWidth = size.height, cap = StrokeCap.Round)
        }
    }
}

/** Square reserved for the thumb; the track runs between the thumb centers. */
private val ThumbSlot = 20.dp
private val ThumbRadius = 6.dp
private val ThumbActiveRadius = 9.dp
private val TrackHeight = 4.dp

/** A pending seek is considered reached when the player reports a position this close to it. */
private const val SeekToleranceMs = 1_500L

/** Give up waiting for the player to report a requested position after this long. */
private const val SeekSettleTimeoutMs = 2_500L
