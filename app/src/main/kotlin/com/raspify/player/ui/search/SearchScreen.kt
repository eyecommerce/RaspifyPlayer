package com.raspify.player.ui.search

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.Song
import com.raspify.player.playback.PlaybackUiState
import com.raspify.player.ui.components.AlbumCarousel
import com.raspify.player.ui.components.ArtistAvatar
import com.raspify.player.ui.components.AudioPermissionPrompt
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.ErrorState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.components.SectionHeader
import com.raspify.player.ui.components.SongRow
import com.raspify.player.ui.components.rememberSongMenuActions
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalBottomContentPadding
import com.raspify.player.ui.util.isMissingPermission
import com.raspify.player.ui.util.isPermissionError
import com.raspify.player.ui.util.screenContentPadding
import com.raspify.player.ui.util.toUserMessage

/**
 * Search: a top bar with the back arrow and an auto-focused search field, then the results of the active
 * source grouped as "Artisti" (round avatars), "Album" (carousel) and "Brani" (song list; tapping a song plays
 * the song results from it).
 *
 * The search starts after a short typing pause once at least two characters are typed; a thin progress bar
 * shows a newer search running while the previous results stay visible. Idle, no-results and error states
 * (with "Riprova", or the permission request for the on-device library) are explained in Italian.
 *
 * @param nav app navigation.
 */
@Composable
fun SearchScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val searchViewModel: SearchViewModel = viewModel { SearchViewModel(container) }
    val state by searchViewModel.state.collectAsStateWithLifecycle()
    val playback by container.player.state.collectAsStateWithLifecycle()
    val activeSource by container.sources.active.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    // Focus the field (which opens the keyboard) only on the first visit, not when coming back from a result.
    var autoFocusDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!autoFocusDone) {
            autoFocusDone = true
            focusRequester.requestFocus()
        }
    }

    // While the keyboard is open it covers the bottom chrome: keep content above whichever is taller.
    val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val bottomPadding = maxOf(imeBottom, LocalBottomContentPadding.current)

    val showsResults = state.content.let { it is SearchContent.Results || it is SearchContent.NoResults }

    // The Surface gives texts and icons the theme's content colors.
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        ) {
            SearchTopBar(
                query = searchViewModel.query,
                onQueryChange = searchViewModel::onQueryChange,
                onClear = {
                    searchViewModel.clear()
                    focusRequester.requestFocus()
                },
                onBack = nav::back,
                onSearch = { focusManager.clearFocus() },
                focusRequester = focusRequester,
                showProgress = state.isSearching && showsResults,
            )
            CompositionLocalProvider(LocalBottomContentPadding provides bottomPadding) {
                SearchBody(
                    // null = a search is running and there is nothing worth keeping on screen meanwhile.
                    shown = if (state.isSearching && !showsResults) null else state.content,
                    typedLength = searchViewModel.query.trim().length,
                    sourceName = activeSource.name,
                    playback = playback,
                    nav = nav,
                    onPlay = { songs, index ->
                        focusManager.clearFocus()
                        searchViewModel.play(songs, index)
                    },
                    onScrollStarted = { focusManager.clearFocus() },
                    onRetry = searchViewModel::retry,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }
    }
}

/**
 * Everything below the search field, cross-fading between idle prompt, loading, results, no results and
 * error. [shown] null means "searching, nothing to keep on screen".
 */
@Composable
private fun SearchBody(
    shown: SearchContent?,
    typedLength: Int,
    sourceName: String,
    playback: PlaybackUiState,
    nav: AppNavigator,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onScrollStarted: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = shown,
        modifier = modifier,
        transitionSpec = { fadeIn(animationSpec = tween(180)) togetherWith fadeOut(animationSpec = tween(120)) },
        // Only a change of kind animates; new results for a new text simply replace the old ones.
        contentKey = { it?.let { target -> target::class } },
        label = "searchContent",
    ) { target ->
        when (target) {
            null -> LoadingState()

            SearchContent.Idle -> EmptyState(
                icon = Icons.Rounded.Search,
                title = stringResource(R.string.search_idle_title),
                message = if (typedLength in 1 until SearchViewModel.MIN_QUERY_LENGTH) {
                    stringResource(R.string.search_min_chars, SearchViewModel.MIN_QUERY_LENGTH)
                } else {
                    stringResource(R.string.search_idle_message, sourceName)
                },
            )

            is SearchContent.Results -> SearchResults(
                content = target,
                playback = playback,
                nav = nav,
                onPlay = onPlay,
                onScrollStarted = onScrollStarted,
            )

            is SearchContent.NoResults -> EmptyState(
                icon = Icons.Rounded.SearchOff,
                title = stringResource(R.string.search_no_results_title),
                message = stringResource(R.string.search_no_results_message, target.query),
            )

            is SearchContent.Error -> if (target.error.isPermissionError) {
                AudioPermissionPrompt(onGranted = onRetry, retryIfGranted = target.error.isMissingPermission)
            } else {
                ErrorState(message = target.error.toUserMessage(), onRetry = onRetry)
            }
        }
    }
}

/** Back arrow and the pill-shaped search field, with a thin progress line underneath. */
@Composable
private fun SearchTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    focusRequester: FocusRequester,
    showProgress: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.search_back),
                )
            }
            Spacer(Modifier.width(4.dp))
            TextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                placeholder = {
                    Text(
                        text = stringResource(R.string.search_placeholder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = { Icon(imageVector = Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = onClear) {
                            Icon(imageVector = Icons.Rounded.Close, contentDescription = stringResource(R.string.search_clear))
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = colors.surfaceContainerHigh,
                    unfocusedContainerColor = colors.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
            )
        }
        // Fixed height, so the content below does not move when the bar appears.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp),
        ) {
            if (showProgress) {
                LinearProgressIndicator(modifier = Modifier.fillMaxSize(), trackColor = Color.Transparent)
            }
        }
    }
}

/** The grouped results: artists, albums, then songs. */
@Composable
private fun SearchResults(
    content: SearchContent.Results,
    playback: PlaybackUiState,
    nav: AppNavigator,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onScrollStarted: () -> Unit,
) {
    val result = content.result
    // A new text starts from the top; coming back from a result restores the position.
    val listState = rememberSaveable(content.query, saver = LazyListState.Saver) { LazyListState() }
    val songMenu = rememberSongMenuActions(nav)
    val currentOnScrollStarted by rememberUpdatedState(onScrollStarted)
    LaunchedEffect(listState) {
        // Scrolling the results hides the keyboard, so they are not half covered.
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling) currentOnScrollStarted()
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = screenContentPadding(top = 4.dp),
    ) {
        if (result.artists.isNotEmpty()) {
            item(key = "artists", contentType = "artists") {
                ArtistResults(
                    artists = result.artists,
                    onArtistClick = { artist -> nav.openArtist(artist.sourceId, artist.id) },
                )
            }
        }
        if (result.albums.isNotEmpty()) {
            item(key = "albums", contentType = "albums") {
                AlbumCarousel(
                    title = stringResource(R.string.search_section_albums),
                    albums = result.albums,
                    onAlbumClick = { album -> nav.openAlbum(album.sourceId, album.id) },
                    modifier = Modifier.padding(top = 8.dp),
                    cardSize = 140.dp,
                )
            }
        }
        if (result.songs.isNotEmpty()) {
            item(key = "songs_header", contentType = "header") {
                SectionHeader(
                    title = stringResource(R.string.search_section_songs),
                    actionLabel = stringResource(R.string.ui_play),
                    onAction = { onPlay(result.songs, 0) },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            itemsIndexed(
                items = result.songs,
                key = { index, song -> "song:$index:${song.id}" },
                contentType = { _, _ -> "song" },
            ) { index, song ->
                val nowPlaying = playback.nowPlaying
                val isCurrent = nowPlaying != null && nowPlaying.sourceId == song.sourceId && nowPlaying.songId == song.id
                SongRow(
                    song = song,
                    onClick = { onPlay(result.songs, index) },
                    isCurrent = isCurrent,
                    isPlaying = playback.isPlaying,
                    actions = songMenu(song),
                )
            }
        }
    }
}

/** "Artisti": a header and a horizontal row of round avatars. */
@Composable
private fun ArtistResults(
    artists: List<Artist>,
    onArtistClick: (Artist) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(title = stringResource(R.string.search_section_artists))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(artists) { artist ->
                ArtistAvatar(artist = artist, onClick = { onArtistClick(artist) }, size = 96.dp)
            }
        }
    }
}
