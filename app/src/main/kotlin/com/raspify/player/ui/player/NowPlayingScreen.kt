package com.raspify.player.ui.player

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.NowPlayingStyle
import com.raspify.player.playback.NowPlaying
import com.raspify.player.playback.PlaybackUiState
import com.raspify.player.playback.PlayerConnection
import com.raspify.player.playback.RepeatMode
import com.raspify.player.ui.components.ArtworkBackdrop
import com.raspify.player.ui.components.CoverArt
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.radio.LiveBadge
import com.raspify.player.ui.theme.ArtworkTheme
import com.raspify.player.ui.theme.LocalArtworkColors
import com.raspify.player.ui.theme.LocalBaseColorScheme
import com.raspify.player.ui.theme.LocalDarkBaseColorScheme
import com.raspify.player.ui.theme.LocalDarkTheme
import com.raspify.player.ui.theme.SystemBarsStyle
import com.raspify.player.ui.theme.isDark
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The full-screen Now Playing, shown by `AppRoot` as an overlay that slides up from the bottom.
 *
 * Immersive and always dark, whatever the app theme, in the style chosen in Settings → "Aspetto"
 * (`AppSettings.nowPlayingStyle`):
 *  - "Sfocato" (BLURRED, the default): the cover blurred and darkened fills the screen and fades into a color taken
 *    from the artwork;
 *  - "Sfumato" (GRADIENT): no picture, a deep gradient from an artwork color into the background
 *    ([NowPlayingGradientBackdrop]);
 *  - "Essenziale" (MINIMAL): the plain dark background ([NowPlayingMinimalBackdrop]).
 *
 * Text and controls are tinted with the artwork colors through [ArtworkTheme] (when artwork theming is enabled in
 * the settings). From top to bottom:
 *  - a top row with the collapse chevron, the "In riproduzione" label (with the album name) and the queue
 *    button, which opens [QueueSheet];
 *  - the large rounded cover, which slides to the next/previous cover when the song changes, shrinks a
 *    little while paused, and collapses the screen when swiped down;
 *  - title and artist (tapping the title or the album opens the album, tapping the artist opens the
 *    artist, then the screen collapses) and a heart, shown only when the song's source supports favorites;
 *  - for songs, the "Casuale continuo" chip ([EndlessShuffleChip]) while endless shuffle is on;
 *  - the seek bar with elapsed and remaining time;
 *  - shuffle, previous, a big play/pause button (with a buffering ring), next and repeat.
 *
 * In landscape the cover moves to the left of the controls. System bar insets are respected.
 *
 * Live items (internet radio, [PlaybackUiState.isLive]) show the live title over the station name, the "IN DIRETTA"
 * badge ([LiveBadge]) in place of the seek bar, no heart and no album or artist links, in every style.
 *
 * @param onCollapse closes Now Playing (the overlay slides down).
 * @param nav navigator for the album and artist links.
 */
@Composable
fun NowPlayingScreen(onCollapse: () -> Unit, nav: AppNavigator) {
    val container = LocalAppContainer.current
    val player = container.player
    val state by player.state.collectAsStateWithLifecycle()
    val sources by container.sources.sources.collectAsStateWithLifecycle()
    // The default style first: the saved one arrives a moment later (the overlay is rarely opened that fast).
    // The app-lived state (already loaded once the activity composes), so a recreation or a return to this screen
    // never composes a frame of the default layout.
    val savedSettings by container.settingsState.collectAsStateWithLifecycle()
    val settings = savedSettings ?: AppSettings()
    // While the screen slides away after the queue was cleared, keep showing the last song.
    val nowPlaying = rememberLastNonNull(state.nowPlaying)
    var showQueue by rememberSaveable { mutableStateOf(false) }

    NowPlayingTheme(artworkUri = nowPlaying?.artworkUri) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (settings.nowPlayingStyle) {
                    NowPlayingStyle.BLURRED -> NowPlayingBackdrop(artworkUri = nowPlaying?.artworkUri)
                    NowPlayingStyle.GRADIENT -> NowPlayingGradientBackdrop()
                    NowPlayingStyle.MINIMAL -> NowPlayingMinimalBackdrop()
                }
                if (nowPlaying == null) {
                    NothingPlaying(onCollapse = onCollapse)
                } else {
                    val sourceId = nowPlaying.sourceId
                    val albumId = nowPlaying.albumId
                    val artistId = nowPlaying.artistId
                    // Only songs have a heart: never an internet radio station.
                    val isSong = nowPlaying.songId != null
                    val canStar = remember(sources, sourceId, isSong) {
                        isSong && sourceId != null && container.sources.get(sourceId)?.capabilities?.starring == true
                    }
                    val openAlbum: (() -> Unit)? = if (sourceId != null && albumId != null) {
                        {
                            nav.openAlbum(sourceId, albumId)
                            onCollapse()
                        }
                    } else {
                        null
                    }
                    val openArtist: (() -> Unit)? = if (sourceId != null && artistId != null) {
                        {
                            nav.openArtist(sourceId, artistId)
                            onCollapse()
                        }
                    } else {
                        null
                    }
                    NowPlayingContent(
                        state = state,
                        nowPlaying = nowPlaying,
                        player = player,
                        starred = if (canStar) nowPlaying.starred else null,
                        onCollapse = onCollapse,
                        onShowQueue = { showQueue = true },
                        onOpenAlbum = openAlbum,
                        onOpenArtist = openArtist,
                    )
                }
            }
        }
        if (showQueue && nowPlaying != null) {
            QueueSheet(onDismiss = { showQueue = false })
        }
    }
}

// ---- Theme and backdrop ----

/**
 * Dark theme for Now Playing: the app's own scheme when it is dark, otherwise its dark counterpart (same accent, or
 * the dark Material You scheme), tinted with the artwork colors by [ArtworkTheme]. The system bar icons turn light
 * while the screen is shown.
 */
@Composable
private fun NowPlayingTheme(artworkUri: Uri?, content: @Composable () -> Unit) {
    val base = LocalBaseColorScheme.current
    val darkCounterpart = LocalDarkBaseColorScheme.current
    val darkBase = if (base.isDark) base else darkCounterpart
    SystemBarsStyle(darkBackground = true)
    CompositionLocalProvider(
        LocalBaseColorScheme provides darkBase,
        LocalDarkTheme provides true,
    ) {
        ArtworkTheme(artworkUri = artworkUri, content = content)
    }
}

/**
 * The blurred cover (crossfading on song changes) under a dark veil that turns into an artwork-derived
 * color towards the bottom, where the controls are. Falls back to the plain background color.
 */
@Composable
private fun NowPlayingBackdrop(artworkUri: Uri?) {
    val artworkColors = LocalArtworkColors.current
    val tint by animateColorAsState(
        targetValue = artworkColors?.backdrop(darkTheme = true) ?: MaterialTheme.colorScheme.background,
        animationSpec = tween(BackdropFadeMs),
        label = "nowPlayingBackdropTint",
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawRect(tint) },
    ) {
        Crossfade(
            targetState = artworkUri,
            animationSpec = tween(BackdropFadeMs),
            label = "nowPlayingBackdrop",
        ) { uri ->
            ArtworkBackdrop(artworkUri = uri, modifier = Modifier.fillMaxSize(), blurRadius = BackdropBlur)
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.55f),
                            0.4f to tint.copy(alpha = 0.6f),
                            0.75f to tint.copy(alpha = 0.9f),
                            1f to tint,
                        ),
                    )
                },
        )
    }
}

// ---- Layout ----

@Composable
private fun NowPlayingContent(
    state: PlaybackUiState,
    nowPlaying: NowPlaying,
    player: PlayerConnection,
    starred: Boolean?,
    onCollapse: () -> Unit,
    onShowQueue: () -> Unit,
    onOpenAlbum: (() -> Unit)?,
    onOpenArtist: (() -> Unit)?,
) {
    val live = state.isLive
    val title = when {
        // A station: what it plays now, over its name; just the name until the stream says what is on.
        live -> state.liveTitle ?: nowPlaying.title
        else -> nowPlaying.title.ifBlank { stringResource(R.string.player_unknown_title) }
    }
    val artist = when {
        live -> nowPlaying.stationName?.takeIf { state.liveTitle != null }
        else -> nowPlaying.artist?.takeIf { it.isNotBlank() } ?: stringResource(R.string.ui_unknown_artist)
    }

    val cover = @Composable { modifier: Modifier, padding: PaddingValues ->
        CoverArea(
            nowPlaying = nowPlaying,
            queuePosition = state.currentIndex,
            queueSize = state.queue.size,
            isPlaying = state.isPlaying,
            onCollapse = onCollapse,
            modifier = modifier,
            contentPadding = padding,
        )
    }
    val trackInfo = @Composable { modifier: Modifier ->
        TrackInfo(
            title = title,
            artist = artist,
            starred = starred,
            onToggleStar = player::toggleStar,
            onOpenAlbum = onOpenAlbum,
            onOpenArtist = onOpenArtist,
            modifier = modifier,
        )
    }
    val seekBar = @Composable { modifier: Modifier ->
        if (live) {
            // A live stream has no position to seek to: the "IN DIRETTA" badge takes the seek bar's place.
            Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                LiveBadge()
            }
        } else {
            PlayerSeekBar(
                player = player,
                durationMs = state.durationMs,
                trackKey = nowPlaying.mediaId,
                modifier = modifier,
            )
        }
    }
    val endlessChip = @Composable { modifier: Modifier ->
        // Songs only: a station never runs in endless shuffle. The chip takes no space while endless mode is off.
        if (!live) EndlessShuffleChip(modifier = modifier)
    }
    val controls = @Composable { modifier: Modifier ->
        PlaybackControls(
            isPlaying = state.isPlaying,
            isBuffering = state.isBuffering,
            shuffle = state.shuffle,
            repeatMode = state.repeatMode,
            onToggleShuffle = player::toggleShuffle,
            onPrevious = player::previous,
            onPlayPause = player::togglePlayPause,
            onNext = player::next,
            onCycleRepeat = player::cycleRepeatMode,
            modifier = modifier,
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val landscape = maxWidth > maxHeight
        Column(modifier = Modifier.fillMaxSize()) {
            NowPlayingTopBar(
                album = nowPlaying.album,
                onCollapse = onCollapse,
                onShowQueue = onShowQueue,
                onOpenAlbum = onOpenAlbum,
            )
            if (landscape) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    cover(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        PaddingValues(start = 24.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        trackInfo(Modifier.padding(horizontal = 12.dp))
                        endlessChip(Modifier.padding(start = 12.dp, top = 8.dp))
                        seekBar(Modifier.padding(start = 2.dp, end = 2.dp, top = 12.dp))
                        controls(Modifier.padding(top = 8.dp))
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = MaxPortraitContentWidth)
                        .fillMaxWidth(),
                ) {
                    cover(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        PaddingValues(horizontal = 28.dp, vertical = 12.dp),
                    )
                    trackInfo(Modifier.padding(start = 28.dp, end = 16.dp, top = 12.dp))
                    endlessChip(Modifier.padding(start = 28.dp, top = 10.dp))
                    seekBar(Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp))
                    controls(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp))
                }
            }
        }
    }
}

@Composable
private fun NowPlayingTopBar(
    album: String?,
    onCollapse: () -> Unit,
    onShowQueue: (() -> Unit)?,
    onOpenAlbum: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onCollapse) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(R.string.player_collapse),
                modifier = Modifier.size(32.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.player_now_playing),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            if (!album.isNullOrBlank()) {
                Text(
                    text = album,
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .optionalClickable(stringResource(R.string.player_open_album), onOpenAlbum)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (onShowQueue != null) {
            IconButton(onClick = onShowQueue) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = stringResource(R.string.player_show_queue),
                )
            }
        } else {
            // Keeps the label centered.
            Spacer(Modifier.size(48.dp))
        }
    }
}

/** Shown only if Now Playing is opened while nothing was ever loaded (e.g. restored after process death). */
@Composable
private fun NothingPlaying(onCollapse: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        NowPlayingTopBar(album = null, onCollapse = onCollapse, onShowQueue = null, onOpenAlbum = null)
        // EmptyState keeps clear of the navigation bar through LocalBottomContentPadding (set by AppRoot).
        EmptyState(
            icon = Icons.Rounded.MusicNote,
            title = stringResource(R.string.player_nothing_playing),
            message = stringResource(R.string.player_nothing_playing_message),
            modifier = Modifier.weight(1f),
        )
    }
}

// ---- Cover ----

/**
 * What the cover shows: the song (its media id drives the change animation) and where it sits in the
 * queue (it gives the direction of the animation).
 */
private data class CoverSlide(
    val mediaId: String,
    val artworkUri: Uri?,
    val queuePosition: Int,
    val queueSize: Int,
) {
    /** True when this song comes after [previous] in play order, wrapping around with "repeat all". */
    fun comesAfter(previous: CoverSlide): Boolean {
        val last = queueSize - 1
        return when {
            previous.queuePosition == last && queuePosition == 0 -> true
            previous.queuePosition == 0 && queuePosition == last -> false
            else -> queuePosition >= previous.queuePosition
        }
    }
}

/**
 * The large cover, centered and as big as the area allows. A downward swipe on the area drags the cover
 * along and collapses the screen past a threshold; a song change slides the new cover in from the side of
 * the move (next/previous).
 */
@Composable
private fun CoverArea(
    nowPlaying: NowPlaying,
    queuePosition: Int,
    queueSize: Int,
    isPlaying: Boolean,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val density = LocalDensity.current
    val collapseDistancePx = with(density) { CollapseDragDistance.toPx() }
    val collapseVelocityPx = with(density) { CollapseFlingVelocity.toPx() }
    val scope = rememberCoroutineScope()
    val dragOffset = remember { Animatable(0f) }
    val dragState = rememberDraggableState { delta ->
        scope.launch { dragOffset.snapTo((dragOffset.value + delta).coerceAtLeast(0f)) }
    }
    val playbackScale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else PausedCoverScale,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow),
        label = "coverPlaybackScale",
    )

    Box(
        modifier = modifier
            .draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                onDragStarted = { dragOffset.stop() },
                onDragStopped = { velocity ->
                    if (dragOffset.value > collapseDistancePx || velocity > collapseVelocityPx) {
                        onCollapse()
                        // Settle back only once the screen is gone (or if it was reopened in the meantime).
                        delay(CollapseResetDelayMs)
                    }
                    dragOffset.animateTo(0f)
                },
            )
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = CoverSlide(nowPlaying.mediaId, nowPlaying.artworkUri, queuePosition, queueSize),
            modifier = Modifier
                .aspectRatio(1f, matchHeightConstraintsFirst = true)
                .graphicsLayer {
                    val offset = dragOffset.value
                    val dragProgress = (offset / collapseDistancePx).coerceIn(0f, 1f)
                    val scale = playbackScale * (1f - DragShrink * dragProgress)
                    translationY = offset
                    scaleX = scale
                    scaleY = scale
                },
            transitionSpec = { coverTransition() },
            contentAlignment = Alignment.Center,
            label = "nowPlayingCover",
            contentKey = { it.mediaId },
        ) { slide ->
            // The visible song always shows its latest artwork, even if only the uri changed.
            LargeCover(artworkUri = if (slide.mediaId == nowPlaying.mediaId) nowPlaying.artworkUri else slide.artworkUri)
        }
    }
}

/** Slide (with a touch of fade and scale) towards the direction of the queue move. */
private fun AnimatedContentTransitionScope<CoverSlide>.coverTransition(): ContentTransform {
    val direction = if (targetState.comesAfter(initialState)) 1 else -1
    val enter = slideInHorizontally(tween(CoverSlideMs, easing = FastOutSlowInEasing)) { width -> direction * width / 3 } +
        fadeIn(tween(CoverSlideMs)) +
        scaleIn(tween(CoverSlideMs), initialScale = 0.92f)
    val exit = slideOutHorizontally(tween(CoverSlideMs, easing = FastOutSlowInEasing)) { width -> -direction * width / 3 } +
        fadeOut(tween(CoverFadeOutMs)) +
        scaleOut(tween(CoverSlideMs), targetScale = 0.92f)
    // No clipping: the cover's shadow and the sliding covers may draw outside the area.
    return (enter togetherWith exit) using SizeTransform(clip = false)
}

@Composable
private fun LargeCover(artworkUri: Uri?) {
    val shape = MaterialTheme.shapes.large
    CoverArt(
        uri = artworkUri,
        modifier = Modifier
            .fillMaxSize()
            .shadow(
                elevation = 28.dp,
                shape = shape,
                clip = false,
                ambientColor = Color.Black,
                spotColor = Color.Black,
            ),
        shape = shape,
        placeholderIcon = Icons.Rounded.MusicNote,
    )
}

// ---- Title, artist and favorite ----

/** Title and artist (or, for a station, live title and station name; [artist] null hides the second line). */
@Composable
private fun TrackInfo(
    title: String,
    artist: String?,
    starred: Boolean?,
    onToggleStar: () -> Unit,
    onOpenAlbum: (() -> Unit)?,
    onOpenArtist: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.extraSmall)
                    .optionalClickable(stringResource(R.string.player_open_album), onOpenAlbum)
                    .basicMarquee(),
            )
            if (artist != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = artist,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .optionalClickable(stringResource(R.string.player_open_artist), onOpenArtist),
                )
            }
        }
        if (starred != null) {
            Spacer(Modifier.width(8.dp))
            FavoriteButton(starred = starred, onToggle = onToggleStar)
        }
    }
}

@Composable
private fun FavoriteButton(starred: Boolean, onToggle: () -> Unit) {
    val tint by animateColorAsState(
        targetValue = if (starred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "favoriteTint",
    )
    IconToggleButton(
        checked = starred,
        onCheckedChange = { onToggle() },
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            imageVector = if (starred) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = stringResource(if (starred) R.string.ui_favorite_remove else R.string.ui_favorite_add),
            tint = tint,
            modifier = Modifier.size(28.dp),
        )
    }
}

/** Makes the element tappable (with an accessibility label) only when there is somewhere to go. */
private fun Modifier.optionalClickable(label: String, onClick: (() -> Unit)?): Modifier =
    if (onClick == null) this else clickable(onClickLabel = label, onClick = onClick)

// ---- Controls ----

@Composable
private fun PlaybackControls(
    isPlaying: Boolean,
    isBuffering: Boolean,
    shuffle: Boolean,
    repeatMode: RepeatMode,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconToggleButton(
            checked = shuffle,
            onCheckedChange = { onToggleShuffle() },
            modifier = Modifier.size(48.dp),
        ) {
            ModeIcon(
                icon = Icons.Rounded.Shuffle,
                active = shuffle,
                contentDescription = stringResource(R.string.player_shuffle),
            )
        }
        IconButton(onClick = onPrevious, modifier = Modifier.size(56.dp)) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = stringResource(R.string.player_previous),
                modifier = Modifier.size(38.dp),
            )
        }
        PlayPauseButton(
            isPlaying = isPlaying,
            isBuffering = isBuffering,
            onClick = onPlayPause,
            filled = true,
            size = 84.dp,
            iconSize = 40.dp,
        )
        IconButton(onClick = onNext, modifier = Modifier.size(56.dp)) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = stringResource(R.string.player_next),
                modifier = Modifier.size(38.dp),
            )
        }
        IconButton(onClick = onCycleRepeat, modifier = Modifier.size(48.dp)) {
            ModeIcon(
                icon = if (repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                active = repeatMode != RepeatMode.OFF,
                contentDescription = stringResource(
                    when (repeatMode) {
                        RepeatMode.OFF -> R.string.player_repeat_off
                        RepeatMode.ALL -> R.string.player_repeat_all
                        RepeatMode.ONE -> R.string.player_repeat_one
                    },
                ),
            )
        }
    }
}

/** Shuffle/repeat glyph: accent colored with a small dot underneath when the mode is on. */
@Composable
private fun ModeIcon(icon: ImageVector, active: Boolean, contentDescription: String) {
    val color by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = InactiveModeAlpha)
        },
        label = "modeIconColor",
    )
    Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = color,
        modifier = Modifier
            .size(26.dp)
            .drawBehind {
                if (active) {
                    drawCircle(
                        color = color,
                        radius = 2.dp.toPx(),
                        center = Offset(size.width / 2f, size.height + 4.dp.toPx()),
                    )
                }
            },
    )
}

// ---- Constants ----

private val MaxPortraitContentWidth = 560.dp
private val BackdropBlur = 64.dp
private const val BackdropFadeMs = 600

private const val CoverSlideMs = 380
private const val CoverFadeOutMs = 220

/** Cover scale while paused: it "breathes in" when playback resumes. */
private const val PausedCoverScale = 0.9f

/** Downward drag distance or fling speed (per second) on the cover that collapses the screen. */
private val CollapseDragDistance = 120.dp
private val CollapseFlingVelocity = 900.dp

/** How much the cover shrinks while it is dragged down to the collapse threshold. */
private const val DragShrink = 0.08f

/** Wait before putting a dragged cover back after collapsing: longer than the overlay's slide-out. */
private const val CollapseResetDelayMs = 400L

private const val InactiveModeAlpha = 0.72f
