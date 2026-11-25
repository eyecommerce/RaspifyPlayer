package com.raspify.player.ui.radio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raspify.player.core.MediaIds
import com.raspify.player.core.model.RadioStation
import com.raspify.player.ui.components.PlayingIndicator

/*
 * Building blocks of the radio screens: a generated station tile (stations have no artwork), the Home card and the
 * list row.
 */

/**
 * A station's "artwork": a rounded tile with a gradient whose hue comes from the station name (stable, so a station
 * always looks the same), the radio icon and, when [playing] is not null, the playing indicator.
 *
 * @param name the station name (decides the colors).
 * @param modifier size and placement.
 * @param shape tile shape.
 * @param iconSize size of the radio icon.
 * @param playing null when the station is not the current item; otherwise whether it is playing right now.
 */
@Composable
internal fun RadioArtwork(
    name: String,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
    iconSize: Dp = 40.dp,
    playing: Boolean? = null,
) {
    val (top, bottom) = remember(name) { radioTileColors(name) }
    Box(
        modifier = modifier
            .clip(shape)
            .background(Brush.linearGradient(listOf(top, bottom))),
        contentAlignment = Alignment.Center,
    ) {
        if (playing != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                PlayingIndicator(isPlaying = playing, color = Color.White, modifier = Modifier.size(iconSize * 0.6f))
            }
        } else {
            Icon(
                imageVector = Icons.Rounded.Radio,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/**
 * Station tile for the Home carousel: square gradient tile, then the name and the live badge when it plays.
 *
 * @param station the station.
 * @param onClick plays it.
 * @param modifier extra modifiers.
 * @param size card width.
 * @param playing null when not the current item, else whether it plays.
 */
@Composable
internal fun RadioStationCard(
    station: RadioStation,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 132.dp,
    playing: Boolean? = null,
) {
    Column(
        modifier = modifier
            .width(size)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(bottom = 6.dp),
    ) {
        RadioArtwork(
            name = station.name,
            playing = playing,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .shadow(6.dp, MaterialTheme.shapes.medium),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = station.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Row(
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (playing != null) {
                LiveBadge(pulsing = playing)
            } else {
                Text(
                    text = radioHostLabel(station.streamUrl),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Full-width list row of a station: gradient tile, name, host (or the live badge when it plays) and optional
 * [trailing] controls.
 *
 * @param station the station.
 * @param onClick plays it.
 * @param modifier extra modifiers.
 * @param playing null when not the current item, else whether it plays.
 * @param trailing controls at the end (e.g. "Modifica" for the user's own stations).
 */
@Composable
internal fun RadioStationRow(
    station: RadioStation,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    playing: Boolean? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(start = 16.dp, end = if (trailing != null) 4.dp else 16.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioArtwork(
            name = station.name,
            playing = playing,
            shape = MaterialTheme.shapes.small,
            iconSize = 26.dp,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = station.name,
                style = MaterialTheme.typography.titleMedium,
                color = if (playing != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                if (playing != null) {
                    LiveBadge(pulsing = playing)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = radioHostLabel(station.streamUrl),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) trailing()
    }
}

/**
 * Whether [station] is the player's current item: null when it is not, otherwise [isPlaying]. [currentMediaId] is
 * `NowPlaying.mediaId`.
 */
internal fun radioPlayingState(station: RadioStation, currentMediaId: String?, isPlaying: Boolean): Boolean? =
    if (currentMediaId != null && currentMediaId == MediaIds.radio(station.sourceId, station.id)) isPlaying else null

/** Two colors for a station tile, derived from [name]: same name, same colors. */
private fun radioTileColors(name: String): Pair<Color, Color> {
    val hue = radioTileHue(name)
    return Color.hsl(hue, 0.55f, 0.46f) to Color.hsl((hue + 38f) % 360f, 0.60f, 0.28f)
}
