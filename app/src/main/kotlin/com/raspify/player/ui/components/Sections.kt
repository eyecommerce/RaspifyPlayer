package com.raspify.player.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raspify.player.R
import com.raspify.player.core.model.Album

/**
 * Title of a content section (Home carousels, search result groups, artist albums...), with an optional
 * text action on the right.
 *
 * @param title section title, shown bold.
 * @param actionLabel label of the action; defaults to "Mostra tutto" when [onAction] is set.
 * @param onAction action callback; null hides the action.
 * @param modifier extra modifiers. The header already has 16dp start padding to align with list content.
 */
@Composable
fun SectionHeader(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        if (onAction != null) {
            TextButton(onClick = onAction) {
                Text(text = actionLabel ?: stringResource(R.string.ui_show_all))
            }
        }
    }
}

/**
 * A [SectionHeader] followed by a horizontal row of [AlbumCard]s: the building block of Home.
 *
 * @param title section title (e.g. "Aggiunti di recente").
 * @param albums albums to show, in order.
 * @param onAlbumClick called with the tapped album.
 * @param onShowAll "Mostra tutto" callback; null hides the link.
 * @param modifier extra modifiers.
 * @param cardSize width of each card.
 */
@Composable
fun AlbumCarousel(
    title: String,
    albums: List<Album>,
    onAlbumClick: (Album) -> Unit,
    onShowAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    cardSize: Dp = 148.dp,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(title = title, onAction = onShowAll)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(albums) { album ->
                AlbumCard(album = album, onClick = { onAlbumClick(album) }, size = cardSize)
            }
        }
    }
}
