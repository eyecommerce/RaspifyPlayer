package com.raspify.player.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.SourceKind
import com.raspify.player.ui.components.ArtistRow
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.screenContentPadding

/** Width of the avatar column of [ArtistRow]: the letter headers are centered over it. */
private val AvatarColumnWidth = 56.dp

/**
 * The Artists tab: every artist of the active source in alphabetical order, under sticky letter headers
 * (A-Z, then "#" for names that do not start with a letter), with the total under the title. Tap an artist to
 * open their page; pull down to refresh. The tab reloads by itself when the active source changes, and shows
 * the audio permission prompt, an error with "Riprova" or an empty state when there is nothing to show.
 *
 * @param nav app navigation.
 */
@Composable
fun ArtistsScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel { ArtistsViewModel(container) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    RefreshErrorSnackbars(viewModel.refreshErrors)

    // Every source has its own (saved) scroll position.
    val listState = key(state.sourceId) { rememberLazyListState() }
    val scrolled by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val content = state.content
    val count = if (content is ListContent.Ready) content.data.count else 0
    val resources = LocalResources.current

    LibraryScaffold(
        title = stringResource(R.string.library_artists_title),
        subtitle = if (count > 0) resources.getQuantityString(R.plurals.library_artist_count, count, count) else null,
        nav = nav,
        scrolled = scrolled && content is ListContent.Ready,
    ) {
        when (content) {
            ListContent.Loading -> LoadingState()
            is ListContent.Failed -> LibraryError(error = content.error, onRetry = viewModel::retry)
            is ListContent.Ready -> when {
                content.data.count > 0 -> LibraryRefreshBox(
                    refreshing = content.refreshing,
                    onRefresh = viewModel::refresh,
                ) {
                    ArtistList(
                        index = content.data,
                        listState = listState,
                        onArtistClick = { artist -> nav.openArtist(artist.sourceId, artist.id) },
                    )
                }
                state.sourceKind == SourceKind.LOCAL -> LocalLibraryEmpty(nav = nav)
                else -> EmptyState(
                    icon = Icons.Rounded.Person,
                    title = stringResource(R.string.library_artists_empty_title),
                    message = stringResource(R.string.library_artists_empty_message),
                    actionLabel = stringResource(R.string.library_refresh),
                    onAction = viewModel::retry,
                )
            }
        }
    }
}

@Composable
private fun ArtistList(
    index: ArtistIndex,
    listState: LazyListState,
    onArtistClick: (Artist) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = screenContentPadding(),
    ) {
        index.sections.forEach { section ->
            stickyHeader(key = "letter:${section.letter}", contentType = "letter") { _ ->
                LetterHeader(letter = section.letter)
            }
            items(items = section.artists, key = { "artist:${it.id}" }, contentType = { "artist" }) { artist ->
                ArtistRow(artist = artist, onClick = { onArtistClick(artist) })
            }
        }
    }
}

/** Sticky initial of a group of artists, in the accent color, centered over the avatars below it. */
@Composable
private fun LetterHeader(letter: Char) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // Opaque, so the rows scrolling under the pinned header do not show through.
            .background(MaterialTheme.colorScheme.background)
            .padding(start = 16.dp, top = 10.dp, bottom = 2.dp),
    ) {
        Text(
            text = letter.toString(),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .width(AvatarColumnWidth)
                .semantics { heading() },
        )
    }
}
