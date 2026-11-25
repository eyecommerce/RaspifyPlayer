package com.raspify.player.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.playback.NowPlaying
import com.raspify.player.ui.components.CoverArt
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.radio.LiveBadge
import com.raspify.player.ui.theme.ArtworkTheme
import com.raspify.player.ui.theme.LocalArtworkColors
import com.raspify.player.ui.theme.LocalDarkTheme
import kotlinx.coroutines.launch

/**
 * The floating mini player shown above the bottom navigation while a song is loaded in the player.
 *
 * A rounded, elevated card with the cover, title and artist, a play/pause button (with a buffering ring),
 * a "next" button and a thin progress line along its bottom edge. Tapping the card, or swiping it up,
 * calls [onExpand] to open Now Playing. When artwork theming is enabled in the settings, the card and its
 * accents are subtly tinted with the colors of the cover.
 *
 * The card owns its margins and look: callers just give it the width (`Modifier.fillMaxWidth()`). It reads
 * the player from `LocalAppContainer` and draws nothing until a song has been loaded once.
 *
 * A live item (internet radio, `PlaybackUiState.isLive`) shows its live title over the "IN DIRETTA" badge
 * ([LiveBadge]) and the station name, and no progress line.
 *
 * @param onExpand opens the full-screen Now Playing.
 * @param modifier extra modifiers, usually `Modifier.fillMaxWidth()`.
 */
@Composable
fun MiniPlayer(onExpand: () -> Unit, modifier: Modifier = Modifier) {
    val player = LocalAppContainer.current.player
    val state by player.state.collectAsStateWithLifecycle()
    // Keep showing the last song while the card animates away after the queue was cleared.
    val nowPlaying = rememberLastNonNull(state.nowPlaying) ?: return
    // Kept as a State: the progress line reads it while drawing, so position ticks only redraw that line.
    val position = player.position.collectAsStateWithLifecycle()

    ArtworkTheme(artworkUri = nowPlaying.artworkUri) {
        MiniPlayerCard(
            nowPlaying = nowPlaying,
            isPlaying = state.isPlaying,
            isBuffering = state.isBuffering,
            position = position,
            durationMs = state.durationMs,
            isLive = state.isLive,
            liveTitle = state.liveTitle,
            onExpand = onExpand,
            onPlayPause = player::togglePlayPause,
            onNext = player::next,
            modifier = modifier,
        )
    }
}

@Composable
private fun MiniPlayerCard(
    nowPlaying: NowPlaying,
    isPlaying: Boolean,
    isBuffering: Boolean,
    position: State<Long>,
    durationMs: Long,
    isLive: Boolean,
    liveTitle: String?,
    onExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val artworkColors = LocalArtworkColors.current
    val darkTheme = LocalDarkTheme.current
    val containerColor by animateColorAsState(
        targetValue = artworkColors
            ?.let { lerp(colors.surfaceContainerHigh, it.backdrop(darkTheme), ArtworkTintFraction) }
            ?: colors.surfaceContainerHigh,
        animationSpec = tween(TintAnimationMs),
        label = "miniPlayerContainer",
    )

    // Swipe up to expand: the card follows the finger a little, then springs back.
    val density = LocalDensity.current
    val expandDistancePx = with(density) { ExpandDragDistance.toPx() }
    val expandVelocityPx = with(density) { ExpandFlingVelocity.toPx() }
    val maxLiftPx = with(density) { MaxLift.toPx() }
    val scope = rememberCoroutineScope()
    val dragOffset = remember { Animatable(0f) }
    val dragState = rememberDraggableState { delta ->
        scope.launch { dragOffset.snapTo(dragOffset.value + delta) }
    }

    val title = when {
        isLive -> liveTitle ?: nowPlaying.title
        else -> nowPlaying.title.ifBlank { stringResource(R.string.player_unknown_title) }
    }
    val artist = when {
        isLive -> nowPlaying.stationName?.takeIf { liveTitle != null }.orEmpty()
        else -> nowPlaying.artist?.takeIf { it.isNotBlank() } ?: stringResource(R.string.ui_unknown_artist)
    }

    Surface(
        modifier = modifier
            // Edge-to-edge: in landscape the system navigation bar (or a cutout) may sit on one side, over the
            // "next" button. The bottom navigation below applies the same side insets, so both line up.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 8.dp)
            .padding(bottom = 8.dp)
            .draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                onDragStarted = { dragOffset.stop() },
                onDragStopped = { velocity ->
                    if (dragOffset.value < -expandDistancePx || velocity < -expandVelocityPx) onExpand()
                    dragOffset.animateTo(0f)
                },
            )
            .graphicsLayer {
                translationY = (dragOffset.value * DragResistance).coerceIn(-maxLiftPx, 0f)
            },
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = colors.onSurface,
        shadowElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.clickable(
                onClickLabel = stringResource(R.string.player_open_now_playing),
                onClick = onExpand,
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(62.dp)
                    .padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(
                    uri = nowPlaying.artworkUri,
                    modifier = Modifier.size(46.dp),
                    shape = MaterialTheme.shapes.extraSmall,
                    placeholderIcon = Icons.Rounded.MusicNote,
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isLive) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LiveBadge()
                            if (artist.isNotEmpty()) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    } else {
                        Text(
                            text = artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                PlayPauseButton(
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    onClick = onPlayPause,
                    iconSize = 30.dp,
                )
                IconButton(onClick = onNext) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = stringResource(R.string.player_next),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            ProgressLine(
                position = position,
                // A live stream has no progress: an empty line keeps the card's height.
                durationMs = if (isLive) 0L else durationMs,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
                    .height(2.dp),
            )
        }
    }
}

/**
 * Thin playback progress line. [position] is read only while drawing, so the 4 Hz position updates redraw
 * this line without recomposing the card.
 */
@Composable
private fun ProgressLine(position: State<Long>, durationMs: Long, modifier: Modifier = Modifier) {
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val progressColor = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier) {
        val fraction = if (durationMs > 0L) (position.value.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val y = size.height / 2f
        val rtl = layoutDirection == LayoutDirection.Rtl
        val start = if (rtl) size.width else 0f
        val end = if (rtl) 0f else size.width
        drawLine(trackColor, Offset(start, y), Offset(end, y), strokeWidth = size.height, cap = StrokeCap.Round)
        if (fraction > 0f) {
            val progressEnd = start + (end - start) * fraction
            drawLine(progressColor, Offset(start, y), Offset(progressEnd, y), strokeWidth = size.height, cap = StrokeCap.Round)
        }
    }
}

/** How much of the artwork backdrop color is mixed into the card color: a hint, not a full tint. */
private const val ArtworkTintFraction = 0.5f

private const val TintAnimationMs = 450

/** Upward drag distance or fling speed (per second) that opens Now Playing. */
private val ExpandDragDistance = 48.dp
private val ExpandFlingVelocity = 600.dp

/** The card moves with the finger at this fraction of the drag, up to [MaxLift]. */
private const val DragResistance = 0.35f
private val MaxLift = 24.dp
