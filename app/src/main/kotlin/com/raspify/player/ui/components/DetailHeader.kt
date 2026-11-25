package com.raspify.player.ui.components

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raspify.player.R

/**
 * The signature header of album, artist and playlist pages: a blurred, darkened artwork backdrop that
 * fades into the screen background, a large rounded cover with a soft shadow, title, subtitle and meta
 * lines, then the "Riproduci" (filled) and "Casuale" (tonal) buttons and an optional heart.
 *
 * Meant as the first item of the page's `LazyColumn`. It draws behind the status bar and leaves
 * [topBarHeight] free below it for a transparent top app bar (back button, actions) drawn over it.
 * Wrap the page in `ArtworkTheme(artworkUri)` to tint buttons and accents with the artwork colors.
 *
 * @param artworkUri cover uri (prefer `ArtworkUris.SIZE_LARGE`); null shows a placeholder and no backdrop.
 * @param title album / artist / playlist name.
 * @param subtitle line under the title in the accent color, typically the artist name.
 * @param meta secondary line, e.g. `joinMeta(year, songCountText(n), formatTotalDuration(ms))`.
 * @param onPlay "Riproduci" action; null hides the button (e.g. nothing to play yet).
 * @param onShuffle "Casuale" action; null hides the button.
 * @param starred heart state; null hides the heart (e.g. the source does not support starring).
 * @param onToggleStar called when the heart is tapped.
 * @param circularArtwork draw the cover as a circle (artists).
 * @param onSubtitleClick makes the subtitle tappable (e.g. go to the artist); null = plain text.
 * @param modifier extra modifiers.
 * @param placeholderIcon icon shown when there is no artwork; defaults to a person for circular artwork,
 *   an album otherwise.
 * @param topBarHeight free space reserved under the status bar for the overlaid top app bar.
 * @param extraActions more controls at the end of the action row, after the heart (e.g. the "Scarica" button of
 *   album and playlist pages); null for none.
 */
@Composable
fun DetailHeader(
    artworkUri: Uri?,
    title: String,
    subtitle: String? = null,
    meta: String? = null,
    onPlay: (() -> Unit)? = null,
    onShuffle: (() -> Unit)? = null,
    starred: Boolean? = null,
    onToggleStar: () -> Unit = {},
    circularArtwork: Boolean = false,
    onSubtitleClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    placeholderIcon: ImageVector = if (circularArtwork) Icons.Rounded.Person else Icons.Rounded.Album,
    topBarHeight: Dp = 64.dp,
    extraActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val background = colors.background
    Box(modifier = modifier.fillMaxWidth()) {
        ArtworkBackdrop(artworkUri = artworkUri, modifier = Modifier.matchParentSize())
        // Veil: dims (or, in the light theme, washes out) the backdrop, then dissolves it into the background.
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to background.copy(alpha = 0.45f),
                        0.5f to background.copy(alpha = 0.72f),
                        0.85f to background.copy(alpha = 0.95f),
                        1f to background,
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = topBarHeight, start = 24.dp, end = 24.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val coverShape = if (circularArtwork) CircleShape else MaterialTheme.shapes.large
            CoverArt(
                uri = artworkUri,
                modifier = Modifier
                    .size(if (circularArtwork) 200.dp else 232.dp)
                    .shadow(
                        elevation = 24.dp,
                        shape = coverShape,
                        clip = false,
                        ambientColor = Color.Black,
                        spotColor = Color.Black,
                    ),
                shape = coverShape,
                placeholderIcon = placeholderIcon,
            )

            Spacer(Modifier.height(24.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = colors.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )

            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                val clickModifier = if (onSubtitleClick != null) {
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable(onClick = onSubtitleClick)
                } else {
                    Modifier
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = clickModifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }

            if (!meta.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (onPlay != null || onShuffle != null || starred != null || extraActions != null) {
                Spacer(Modifier.height(20.dp))
                HeaderActions(
                    onPlay = onPlay,
                    onShuffle = onShuffle,
                    starred = starred,
                    onToggleStar = onToggleStar,
                    extraActions = extraActions,
                )
            }
        }
    }
}

@Composable
private fun HeaderActions(
    onPlay: (() -> Unit)?,
    onShuffle: (() -> Unit)?,
    starred: Boolean?,
    onToggleStar: () -> Unit,
    extraActions: (@Composable RowScope.() -> Unit)?,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onPlay != null) {
            Button(
                onClick = onPlay,
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                // Weighted (measured after the heart and the extra actions), so those always keep their 48dp and
                // the two buttons share the rest of the row, up to 160dp each.
                modifier = Modifier
                    .weight(1f, fill = false)
                    .height(48.dp)
                    .widthIn(max = 160.dp),
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.ui_play), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onShuffle != null) {
            FilledTonalButton(
                onClick = onShuffle,
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                // Weighted (measured after the heart and the extra actions), so those always keep their 48dp and
                // the two buttons share the rest of the row, up to 160dp each.
                modifier = Modifier
                    .weight(1f, fill = false)
                    .height(48.dp)
                    .widthIn(max = 160.dp),
            ) {
                Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.ui_shuffle), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (starred != null) {
            IconToggleButton(checked = starred, onCheckedChange = { onToggleStar() }) {
                Icon(
                    imageVector = if (starred) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = stringResource(
                        if (starred) R.string.ui_favorite_remove else R.string.ui_favorite_add,
                    ),
                    tint = if (starred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        extraActions?.invoke(this)
    }
}
