package com.raspify.player.ui.detail

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.ContextType
import com.raspify.player.core.MediaIds
import com.raspify.player.core.PlayContext
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.ArtistDetail
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.LibraryViewMode
import com.raspify.player.ui.components.AlbumCard
import com.raspify.player.ui.components.DetailHeader
import com.raspify.player.ui.components.SectionHeader
import com.raspify.player.ui.library.AlbumListRow
import com.raspify.player.ui.library.coverGridMinCellWidth
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.theme.ArtworkTheme
import com.raspify.player.ui.util.albumCountText
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.screenContentPadding
import com.raspify.player.ui.util.songCountText

/**
 * Scroll distance after which the top bar turns opaque: the header title (below the 200dp round picture and
 * a 24dp gap) then starts sliding under the bar.
 */
private val ArtistHeaderCollapseThreshold = 224.dp

/** Side margin of the album grid; the header and the section title cancel it to stay edge to edge. */
private val GridSidePadding = 16.dp

private val GridSpacing = 12.dp

private const val KEY_HEADER = "header"
private const val KEY_ALBUMS_TITLE = "albums_title"
private const val KEY_EMPTY = "empty"
private const val CONTENT_ALBUM = "album"
private const val CONTENT_ALBUM_ROW = "albumRow"

/**
 * Artist page: the artwork header (round picture, name, "N album • N brani", "Riproduci", "Casuale" and a
 * heart when the source supports favourites), then the artist's albums: a grid of covers (at the cover size of
 * Settings → "Aspetto") or compact rows with year or number of songs, following the albums' view mode
 * (`AppSettings.albumViewMode`, the toggle of the Albums tab).
 *
 * "Riproduci" and "Casuale" hand an artist play request to the playback service (see [MediaIds.Actions]),
 * which collects the songs of every album itself. The page is tinted with the picture colors through
 * [ArtworkTheme], which follows the user's artwork theming setting.
 *
 * @param sourceId source the artist belongs to (from the route; it may differ from the active source).
 * @param artistId artist id within that source.
 * @param nav app navigation.
 */
@Composable
fun ArtistDetailScreen(sourceId: String, artistId: String, nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel(key = "artist/$sourceId/$artistId") {
        ArtistDetailViewModel(container, sourceId, artistId)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val collapsed by gridState.rememberHeaderCollapsed(ArtistHeaderCollapseThreshold)
    DetailMessagesEffect(viewModel.messages)

    val detail = state.contentOrNull
    val artworkUri = remember(detail) { detail?.headerArtworkUri() }

    ArtworkTheme(artworkUri = artworkUri) {
        DetailFrame(
            state = state,
            title = detail?.artist?.name,
            collapsed = collapsed,
            onBack = nav::back,
            onRetry = viewModel::reload,
        ) { loaded ->
            ArtistContent(
                detail = loaded.content,
                canStar = loaded.canStar,
                artworkUri = artworkUri,
                gridState = gridState,
                nav = nav,
                onToggleStar = viewModel::toggleStar,
            )
        }
    }
}

@Composable
private fun ArtistContent(
    detail: ArtistDetail,
    canStar: Boolean,
    artworkUri: Uri?,
    gridState: LazyGridState,
    nav: AppNavigator,
    onToggleStar: () -> Unit,
) {
    val container = LocalAppContainer.current
    val player = container.player
    // Defaults first (grid, medium covers): the saved choice arrives a moment later.
    // The app-lived state (already loaded once the activity composes), so a recreation or a return to this screen
    // never composes a frame of the default layout.
    val savedSettings by container.settingsState.collectAsStateWithLifecycle()
    val settings = savedSettings ?: AppSettings()
    val asList = settings.albumViewMode == LibraryViewMode.LIST
    val artist = detail.artist
    val albums = detail.albums
    val albumCount = albums.size
    val songCount = remember(albums) { albums.sumOf { it.songCount } }
    val hasAlbums = albums.isNotEmpty()
    val playRequest = remember(artist.sourceId, artist.id) {
        artistPlayRequest(artist, MediaIds.Actions.PLAY_CONTEXT)
    }
    val shuffleRequest = remember(artist.sourceId, artist.id) {
        artistPlayRequest(artist, MediaIds.Actions.SHUFFLE_CONTEXT)
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(coverGridMinCellWidth(settings.albumGridSize)),
        modifier = Modifier.fillMaxSize(),
        state = gridState,
        contentPadding = screenContentPadding(horizontal = GridSidePadding),
        // Compact rows bring their own vertical padding.
        verticalArrangement = Arrangement.spacedBy(if (asList) 0.dp else GridSpacing),
        horizontalArrangement = Arrangement.spacedBy(GridSpacing),
    ) {
        item(key = KEY_HEADER, span = { GridItemSpan(maxLineSpan) }, contentType = KEY_HEADER) {
            DetailHeader(
                artworkUri = artworkUri,
                title = artist.name,
                meta = joinMeta(
                    if (albumCount > 0) albumCountText(albumCount) else null,
                    if (songCount > 0) songCountText(songCount) else null,
                ),
                onPlay = if (hasAlbums) ({ player.playMediaId(playRequest) }) else null,
                onShuffle = if (hasAlbums) ({ player.playMediaId(shuffleRequest) }) else null,
                starred = if (canStar) artist.starred else null,
                onToggleStar = onToggleStar,
                circularArtwork = true,
                modifier = Modifier.fullBleed(GridSidePadding),
                topBarHeight = DetailTopBarHeight,
            )
        }
        if (hasAlbums) {
            item(key = KEY_ALBUMS_TITLE, span = { GridItemSpan(maxLineSpan) }, contentType = KEY_ALBUMS_TITLE) {
                SectionHeader(
                    title = stringResource(R.string.detail_artist_albums),
                    modifier = Modifier.fullBleed(GridSidePadding),
                )
            }
            if (asList) {
                items(
                    items = albums,
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = { CONTENT_ALBUM_ROW },
                ) { album ->
                    AlbumListRow(
                        album = album,
                        onClick = { nav.openAlbum(album.sourceId, album.id) },
                        showArtist = false,
                        modifier = Modifier.fullBleed(GridSidePadding),
                    )
                }
            } else {
                items(items = albums, contentType = { CONTENT_ALBUM }) { album ->
                    AlbumCard(album = album, onClick = { nav.openAlbum(album.sourceId, album.id) })
                }
            }
        } else {
            item(key = KEY_EMPTY, span = { GridItemSpan(maxLineSpan) }, contentType = KEY_EMPTY) {
                DetailEmptyState(
                    icon = Icons.Rounded.Album,
                    title = stringResource(R.string.detail_artist_empty_title),
                    message = stringResource(R.string.detail_artist_empty_message),
                )
            }
        }
    }
}

/**
 * Media id asking the playback service to play ([MediaIds.Actions.PLAY_CONTEXT]) or shuffle
 * ([MediaIds.Actions.SHUFFLE_CONTEXT]) every song of [artist].
 */
private fun artistPlayRequest(artist: Artist, action: String): String = MediaIds.action(
    sourceId = artist.sourceId,
    name = action,
    arg = MediaIds.contextArg(PlayContext(ContextType.ARTIST, artist.id)),
)

/** Large artist picture of the header; falls back to an album cover when the artist has no picture. */
private fun ArtistDetail.headerArtworkUri(): Uri? = ArtworkUris.cover(
    sourceId = artist.sourceId,
    coverArtId = artist.coverArtId ?: albums.firstNotNullOfOrNull { it.coverArtId },
    sizePx = ArtworkUris.SIZE_LARGE,
)

/**
 * Lets a full-span grid item cancel the grid's horizontal content padding ([horizontalPadding] on each side),
 * so the header backdrop reaches the screen edges and the section title lines up with the album cards.
 */
private fun Modifier.fullBleed(horizontalPadding: Dp): Modifier = layout { measurable, constraints ->
    val extra = if (constraints.hasBoundedWidth) (horizontalPadding * 2).roundToPx() else 0
    val placeable = measurable.measure(
        if (extra == 0) {
            constraints
        } else {
            constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra)
        },
    )
    val width = (placeable.width - extra).coerceIn(constraints.minWidth, constraints.maxWidth)
    layout(width, placeable.height) { placeable.place(-extra / 2, 0) }
}
