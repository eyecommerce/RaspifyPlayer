package com.raspify.player.ui.home

import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.Playlist
import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.ui.components.AlbumCarousel
import com.raspify.player.ui.components.CoverArt
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.ErrorState
import com.raspify.player.ui.components.ExitMenuItem
import com.raspify.player.ui.components.SectionHeader
import com.raspify.player.ui.components.SourceSwitcher
import com.raspify.player.ui.components.rememberAudioPermissionState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.radio.RadioHomeSection
import com.raspify.player.ui.theme.isDark
import com.raspify.player.ui.util.LocalBottomContentPadding
import com.raspify.player.ui.util.coverUri
import com.raspify.player.ui.util.screenContentPadding
import com.raspify.player.ui.util.songCountText
import com.raspify.player.ui.util.toUserMessage

/** Height of the ambient brand glow drawn behind the top of the screen. */
private val GlowHeight = 380.dp

/** Card width of the first carousel, a little larger to lead the page. */
private val LeadCardSize = 172.dp

/** Card width of the other carousels. */
private val CardSize = 148.dp

/** Upper bound for the width of the onboarding / empty-library cards (tablets, landscape). */
private val HeroMaxWidth = 560.dp

/** Placeholder carousels shown while the active source is still unknown. */
private const val STARTING_PLACEHOLDERS = 3

/** Placeholder cards per placeholder carousel (the row is clipped at the screen edge). */
private const val PLACEHOLDER_CARDS = 4

/**
 * Home: the large "Raspify" title with the source switcher, the search and settings actions and an overflow menu
 * ("Download", "Personalizza Home", "Esci"), then the sections in the order and with the switches the user chose in
 * "Personalizza Home" (`AppSettings.homeSections`):
 *  - the quick actions ("Casuale: tutta la libreria", and "Preferiti" when the source supports favourites);
 *  - "Scaricati": the albums of the source's completed downloads ("Mostra tutto" opens the downloads), servers only;
 *  - "Radio": the station cards ([RadioHomeSection], nothing without stations);
 *  - the album carousels ("Aggiunti di recente", "Ascoltati di recente", "Più ascoltati", "Da scoprire",
 *    "Album preferiti"), each with "Mostra tutto";
 *  - "Playlist": the source's playlists ("Mostra tutto" switches to the Playlists tab).
 *
 * A section the active source cannot provide is hidden. The fetched sections load in parallel: each shows a
 * placeholder while loading and disappears if it fails or is empty. Pull down to refresh. When nothing can be shown
 * the screen explains why instead: a welcome card on first launch (on-device library without permission and no
 * server yet), a permission card, an empty-library message, or an error with "Riprova" when every section failed.
 *
 * @param nav app navigation.
 */
@Composable
fun HomeScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val homeViewModel: HomeViewModel = viewModel { HomeViewModel(container) }
    val state by homeViewModel.state.collectAsStateWithLifecycle()
    // Also notices a permission granted from the system settings while the app was in the background.
    val permission = rememberAudioPermissionState(onResult = { granted ->
        if (granted) homeViewModel.onPermissionGranted()
    })
    val requestPhoneMusic: () -> Unit = {
        if (permission.granted) homeViewModel.onPermissionGranted() else permission.request()
    }
    // The permission may also be granted elsewhere (Settings, a library tab) while Home kept its "permission missing"
    // content; the state above was then created already granted and reports no change. Reload once it is granted.
    // No loop: Home stores PermissionRequired only while the permission is missing.
    val waitingForPermission = state.content == HomeContent.PermissionRequired
    LaunchedEffect(permission.granted, waitingForPermission) {
        if (permission.granted && waitingForPermission) homeViewModel.onPermissionGranted()
    }

    // The Surface gives texts and icons the theme's content colors.
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // Inner Box: Surface stretches its direct children to its own size, the glow must keep its height.
        Box(modifier = Modifier.fillMaxSize()) {
            AmbientGlow(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(GlowHeight),
            )
            HomeBodyContent(
                state = state,
                nav = nav,
                permissionPermanentlyDenied = permission.permanentlyDenied,
                onRequestPhoneMusic = requestPhoneMusic,
                onRefresh = homeViewModel::refresh,
                onRetry = homeViewModel::retry,
                onShuffleAll = homeViewModel::shuffleAll,
                onPlayStarred = homeViewModel::playStarred,
                onUseServer = homeViewModel::useServer,
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            )
        }
    }
}

/**
 * Lays out the [HomeBody] that matches [state]: the feed, a hero card (welcome, permission, empty phone
 * library) or a full-area message (empty server library, error).
 */
@Composable
private fun HomeBodyContent(
    state: HomeUiState,
    nav: AppNavigator,
    permissionPermanentlyDenied: Boolean,
    onRequestPhoneMusic: () -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onShuffleAll: () -> Unit,
    onPlayStarred: () -> Unit,
    onUseServer: (serverId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        when (val body = state.toBody()) {
            is HomeBody.Feed -> HomeFeed(
                body = body,
                isRefreshing = state.isRefreshing,
                nav = nav,
                onRefresh = onRefresh,
                onRetry = onRetry,
                onShuffleAll = onShuffleAll,
                onPlayStarred = onPlayStarred,
            )

            HomeBody.Welcome -> HomeHero(nav = nav) {
                HeroCard(
                    icon = Icons.Rounded.Headphones,
                    title = stringResource(R.string.home_welcome_title),
                    message = stringResource(R.string.home_welcome_message),
                    points = listOf(
                        HeroPoint(Icons.Rounded.Dns, stringResource(R.string.home_welcome_point_server)),
                        HeroPoint(Icons.Rounded.PhoneAndroid, stringResource(R.string.home_welcome_point_phone)),
                        HeroPoint(Icons.Rounded.DirectionsCar, stringResource(R.string.home_welcome_point_car)),
                    ),
                    primaryLabel = stringResource(R.string.home_add_server),
                    onPrimary = { nav.openServerEditor(null) },
                    secondaryLabel = stringResource(
                        if (permissionPermanentlyDenied) R.string.home_use_phone_music_settings else R.string.home_use_phone_music,
                    ),
                    onSecondary = onRequestPhoneMusic,
                )
            }

            is HomeBody.Permission -> HomeHero(nav = nav) {
                HeroCard(
                    icon = Icons.Rounded.LibraryMusic,
                    title = stringResource(R.string.ui_permission_title),
                    message = stringResource(R.string.ui_permission_message),
                    primaryLabel = stringResource(
                        if (permissionPermanentlyDenied) R.string.ui_permission_open_settings else R.string.ui_permission_grant,
                    ),
                    onPrimary = onRequestPhoneMusic,
                    secondaryLabel = stringResource(R.string.home_use_server, body.server.name),
                    onSecondary = { onUseServer(body.server.id) },
                )
            }

            is HomeBody.LocalEmpty -> HomeHero(nav = nav) {
                val server = body.server
                HeroCard(
                    icon = Icons.Rounded.MusicOff,
                    title = stringResource(R.string.home_empty_local_title),
                    message = stringResource(R.string.home_empty_local_message),
                    primaryLabel = if (server != null) {
                        stringResource(R.string.home_use_server, server.name)
                    } else {
                        stringResource(R.string.home_add_server)
                    },
                    onPrimary = {
                        if (server != null) onUseServer(server.id) else nav.openServerEditor(null)
                    },
                    secondaryLabel = stringResource(R.string.home_refresh),
                    onSecondary = onRetry,
                )
            }

            is HomeBody.ServerEmpty -> HomeMessage(nav = nav) {
                EmptyState(
                    icon = Icons.Rounded.LibraryMusic,
                    title = stringResource(R.string.home_empty_server_title),
                    message = stringResource(R.string.home_empty_server_message, body.sourceName),
                    actionLabel = stringResource(R.string.home_refresh),
                    onAction = onRetry,
                )
            }

            is HomeBody.Error -> HomeMessage(nav = nav) {
                ErrorState(message = body.error.toUserMessage(), onRetry = onRetry)
            }
        }
    }
}

// ---- Feed ----

@Composable
private fun HomeFeed(
    body: HomeBody.Feed,
    isRefreshing: Boolean,
    nav: AppNavigator,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onShuffleAll: () -> Unit,
    onPlayStarred: () -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = screenContentPadding(),
        ) {
            item(key = "header", contentType = "header") {
                HomeHeader(nav = nav)
            }

            body.notice?.let { notice ->
                item(key = "notice", contentType = "notice") {
                    HomeNoticeRow(notice = notice, onRetry = onRetry, modifier = Modifier.animateItem())
                }
            }

            val source = body.source
            val sections = body.sections
            if (source == null || sections == null) {
                if (source != null && HomeSectionKind.QUICK_ACTIONS in body.visible) {
                    item(key = "quick_actions", contentType = "quick_actions") {
                        QuickActions(
                            canStar = source.canStar,
                            onShuffleAll = onShuffleAll,
                            onPlayStarred = onPlayStarred,
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
                items(
                    count = STARTING_PLACEHOLDERS,
                    key = { index -> "starting_$index" },
                    contentType = { "placeholder" },
                ) { index ->
                    CarouselPlaceholder(
                        cardSize = if (index == 0) LeadCardSize else CardSize,
                        modifier = Modifier
                            .animateItem()
                            .padding(top = 12.dp),
                    )
                }
            } else {
                // The first carousel of the page (whichever section it is) leads with larger cards.
                var leadAvailable = true
                val nextCardSize: () -> Dp = {
                    if (leadAvailable) {
                        leadAvailable = false
                        LeadCardSize
                    } else {
                        CardSize
                    }
                }

                for (kind in body.visible) {
                    when {
                        kind == HomeSectionKind.QUICK_ACTIONS ->
                            item(key = "quick_actions", contentType = "quick_actions") {
                                QuickActions(
                                    canStar = source.canStar,
                                    onShuffleAll = onShuffleAll,
                                    onPlayStarred = onPlayStarred,
                                    modifier = Modifier.animateItem(),
                                )
                            }

                        kind == HomeSectionKind.DOWNLOADED -> if (body.downloaded.isNotEmpty()) {
                            val cardSize = nextCardSize()
                            item(key = "section_${kind.name}", contentType = "carousel") {
                                AlbumCarousel(
                                    title = stringResource(R.string.home_section_downloaded),
                                    albums = body.downloaded,
                                    onAlbumClick = { album -> nav.openAlbum(album.sourceId, album.id) },
                                    onShowAll = nav::openDownloads,
                                    modifier = Modifier
                                        .animateItem()
                                        .padding(top = 12.dp),
                                    cardSize = cardSize,
                                )
                            }
                        }

                        // Shows nothing (and takes no space) while there are no stations.
                        kind == HomeSectionKind.RADIO -> item(key = "section_${kind.name}", contentType = "radio") {
                            RadioHomeSection(
                                nav = nav,
                                modifier = Modifier
                                    .animateItem()
                                    .padding(top = 12.dp),
                            )
                        }

                        kind.isLoadedFromSource -> when (val sectionState = sections.stateOf(kind)) {
                            SectionState.Loading -> {
                                val cardSize = nextCardSize()
                                item(key = "placeholder_${kind.name}", contentType = "placeholder") {
                                    CarouselPlaceholder(
                                        cardSize = cardSize,
                                        modifier = Modifier
                                            .animateItem()
                                            .padding(top = 12.dp),
                                    )
                                }
                            }

                            is SectionState.Loaded -> if (!sectionState.isEmpty) {
                                val cardSize = nextCardSize()
                                item(key = "section_${kind.name}", contentType = "carousel") {
                                    SourceSectionCarousel(
                                        kind = kind,
                                        state = sectionState,
                                        nav = nav,
                                        cardSize = cardSize,
                                        modifier = Modifier
                                            .animateItem()
                                            .padding(top = 12.dp),
                                    )
                                }
                            }

                            // A section that failed is simply left out; the others keep working. Null: not fetched yet.
                            is SectionState.Failed, null -> Unit
                        }

                        // A section kind this version does not know: nothing to show.
                        else -> Unit
                    }
                }
            }
        }
    }
}

/** The carousel of a section fetched from the source: albums with "Mostra tutto" to the list, or the playlists. */
@Composable
private fun SourceSectionCarousel(
    kind: HomeSectionKind,
    state: SectionState.Loaded,
    nav: AppNavigator,
    cardSize: Dp,
    modifier: Modifier = Modifier,
) {
    val type = kind.albumListType()
    if (type != null) {
        AlbumCarousel(
            title = stringResource(kind.titleRes()),
            albums = state.albums,
            onAlbumClick = { album -> nav.openAlbum(album.sourceId, album.id) },
            onShowAll = { nav.openAlbumList(type) },
            modifier = modifier,
            cardSize = cardSize,
        )
    } else {
        PlaylistCarousel(
            title = stringResource(kind.titleRes()),
            playlists = state.playlists,
            onPlaylistClick = { playlist -> nav.openPlaylist(playlist.sourceId, playlist.id) },
            onShowAll = nav::openPlaylists,
            cardSize = cardSize,
            modifier = modifier,
        )
    }
}

@StringRes
private fun HomeSectionKind.titleRes(): Int = when (this) {
    HomeSectionKind.NEWEST -> R.string.home_section_newest
    HomeSectionKind.RECENT -> R.string.home_section_recent
    HomeSectionKind.FREQUENT -> R.string.home_section_frequent
    HomeSectionKind.RANDOM -> R.string.home_section_random
    HomeSectionKind.STARRED -> R.string.home_section_starred
    HomeSectionKind.DOWNLOADED -> R.string.home_section_downloaded
    HomeSectionKind.PLAYLISTS -> R.string.home_section_playlists
    // Sections without a carousel title of their own.
    else -> R.string.ui_tab_home
}

/** A [SectionHeader] followed by a horizontal row of playlist cards (the Home "Playlist" section). */
@Composable
private fun PlaylistCarousel(
    title: String,
    playlists: List<Playlist>,
    onPlaylistClick: (Playlist) -> Unit,
    onShowAll: () -> Unit,
    cardSize: Dp,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(title = title, onAction = onShowAll)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(items = playlists, key = { "playlist:${it.id}" }) { playlist ->
                HomePlaylistCard(playlist = playlist, onClick = { onPlaylistClick(playlist) }, size = cardSize)
            }
        }
    }
}

/** Playlist tile matching the album cards: square rounded cover, name, then "N brani". */
@Composable
private fun HomePlaylistCard(playlist: Playlist, onClick: () -> Unit, size: Dp) {
    val coverUri = remember(playlist.sourceId, playlist.coverArtId) { playlist.coverUri() }
    Column(
        modifier = Modifier
            .width(size)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(bottom = 6.dp),
    ) {
        CoverArt(
            uri = coverUri,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            shape = MaterialTheme.shapes.medium,
            placeholderIcon = Icons.AutoMirrored.Rounded.QueueMusic,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = playlist.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        if (playlist.songCount > 0) {
            Text(
                text = songCountText(playlist.songCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/** The large title with the search, settings and overflow actions, and the source switcher below it. */
@Composable
private fun HomeHeader(nav: AppNavigator, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            IconButton(onClick = nav::openSearch) {
                Icon(imageVector = Icons.Rounded.Search, contentDescription = stringResource(R.string.home_action_search))
            }
            IconButton(onClick = nav::openSettings) {
                Icon(imageVector = Icons.Rounded.Settings, contentDescription = stringResource(R.string.home_action_settings))
            }
            HomeOverflowMenu(nav = nav)
        }
        Spacer(Modifier.height(8.dp))
        SourceSwitcher(nav = nav)
    }
}

/** The top-bar overflow menu: the downloads, "Personalizza Home" and "Esci" ([ExitMenuItem]). */
@Composable
private fun HomeOverflowMenu(nav: AppNavigator) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(imageVector = Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.home_action_more))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_menu_downloads)) },
                onClick = {
                    expanded = false
                    nav.openDownloads()
                },
                leadingIcon = { Icon(imageVector = Icons.Rounded.Download, contentDescription = null) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_menu_customize)) },
                onClick = {
                    expanded = false
                    nav.openHomeCustomize()
                },
                leadingIcon = { Icon(imageVector = Icons.Rounded.Dashboard, contentDescription = null) },
            )
            ExitMenuItem(onDismissMenu = { expanded = false })
        }
    }
}

/** "Casuale: tutta la libreria" (endless shuffle) and, when the source supports favourites, "Preferiti". */
@Composable
private fun QuickActions(
    canStar: Boolean,
    onShuffleAll: () -> Unit,
    onPlayStarred: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Min intrinsic height: both tiles take the height of the taller one (a two-line label).
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        QuickActionTile(
            icon = Icons.Rounded.Shuffle,
            label = stringResource(R.string.home_quick_shuffle),
            onClick = onShuffleAll,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
        if (canStar) {
            QuickActionTile(
                icon = Icons.Rounded.Favorite,
                label = stringResource(R.string.home_quick_favorites),
                onClick = onPlayStarred,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun QuickActionTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 64.dp),
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerHigh,
        contentColor = colors.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBadge(icon = icon, size = 40.dp, iconSize = 22.dp, shape = MaterialTheme.shapes.small)
            Spacer(Modifier.width(12.dp))
            // Two lines: next to "Preferiti" a phone-width tile leaves about 100 dp for the label, and the shuffle
            // label must stay readable (it says this is endless shuffle of the whole library).
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/**
 * The compact message at the top of the feed ([HomeNotice]): the server's sections failed or the library is empty,
 * while sections that do not need the server (radio) are still shown below. Its button reloads Home.
 */
@Composable
private fun HomeNoticeRow(notice: HomeNotice, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val isError = notice is HomeNotice.Failed
    val title: String
    val message: String
    val actionLabel: String
    when (notice) {
        is HomeNotice.Failed -> {
            title = stringResource(R.string.ui_error_title)
            message = notice.error.toUserMessage()
            actionLabel = stringResource(R.string.ui_retry)
        }
        is HomeNotice.Empty -> {
            title = stringResource(
                if (notice.isLocal) R.string.home_empty_local_title else R.string.home_empty_server_title,
            )
            message = if (notice.isLocal) {
                stringResource(R.string.home_empty_local_message)
            } else {
                stringResource(R.string.home_empty_server_message, notice.sourceName)
            }
            actionLabel = stringResource(R.string.home_refresh)
        }
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerHigh,
        contentColor = colors.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isError) Icons.Rounded.CloudOff else Icons.Rounded.LibraryMusic,
                contentDescription = null,
                tint = if (isError) colors.error else colors.primary,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            TextButton(onClick = onRetry) { Text(actionLabel) }
        }
    }
}

/** A gradient badge in the accent colors with a white (on-primary) icon. */
@Composable
private fun IconBadge(
    icon: ImageVector,
    size: Dp,
    iconSize: Dp,
    shape: Shape,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val brush = remember(colors.primary, colors.tertiary) {
        Brush.linearGradient(listOf(colors.primary, lerp(colors.primary, colors.tertiary, 0.35f)))
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(brush),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(iconSize))
    }
}

/**
 * A pulsing skeleton with the same footprint as an [AlbumCarousel] of [cardSize] cards, so the page does
 * not jump when the albums arrive.
 */
@Composable
private fun CarouselPlaceholder(cardSize: Dp, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "carouselPlaceholder")
    val pulse = transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "carouselPlaceholderAlpha",
    )
    val shade = MaterialTheme.colorScheme.surfaceContainerHigh
    val loading = stringResource(R.string.ui_loading)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = loading }
            // Read in the draw phase only: the pulse never recomposes.
            .graphicsLayer { alpha = pulse.value },
    ) {
        Box(
            modifier = Modifier
                .height(48.dp)
                .padding(start = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            PlaceholderBar(width = 168.dp, height = 20.dp, color = shade)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            userScrollEnabled = false,
        ) {
            items(count = PLACEHOLDER_CARDS) {
                Column(
                    modifier = Modifier
                        .width(cardSize)
                        .padding(bottom = 6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(MaterialTheme.shapes.medium)
                            .background(shade),
                    )
                    Spacer(Modifier.height(10.dp))
                    PlaceholderBar(width = cardSize * 0.8f, height = 14.dp, color = shade)
                    Spacer(Modifier.height(8.dp))
                    PlaceholderBar(width = cardSize * 0.5f, height = 12.dp, color = shade)
                }
            }
        }
    }
}

@Composable
private fun PlaceholderBar(width: Dp, height: Dp, color: Color) {
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(percent = 50))
            .background(color),
    )
}

/**
 * Soft raspberry (and a hint of the tertiary color) glow behind the title area. It stays put while the
 * content scrolls over it, and fades out well before its bottom edge.
 */
@Composable
private fun AmbientGlow(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val strength = if (colors.isDark) 1f else 0.55f
    val main = colors.primary.copy(alpha = 0.30f * strength)
    val accent = colors.tertiary.copy(alpha = 0.14f * strength)
    Box(
        modifier = modifier.drawWithCache {
            val mainBrush = Brush.radialGradient(
                colors = listOf(main, Color.Transparent),
                center = Offset(x = size.width * 0.15f, y = -size.height * 0.1f),
                radius = size.height * 0.95f,
            )
            val accentBrush = Brush.radialGradient(
                colors = listOf(accent, Color.Transparent),
                center = Offset(x = size.width * 0.95f, y = 0f),
                radius = size.height * 0.7f,
            )
            onDrawBehind {
                drawRect(brush = mainBrush)
                drawRect(brush = accentBrush)
            }
        },
    )
}

// ---- Messages (onboarding, empty library, errors) ----

/** Header plus a message filling the rest of the screen ([EmptyState], [ErrorState]). */
@Composable
private fun HomeMessage(nav: AppNavigator, content: @Composable BoxScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        HomeHeader(nav = nav)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            content = content,
        )
    }
}

/** Header plus a [HeroCard]; scrollable, so the card also fits small screens and landscape. */
@Composable
private fun HomeHero(nav: AppNavigator, card: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = LocalBottomContentPadding.current + 16.dp),
    ) {
        HomeHeader(nav = nav)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            card()
        }
    }
}

/** An icon and a short line listed inside a [HeroCard]. */
private class HeroPoint(val icon: ImageVector, val text: String)

/**
 * A large welcoming card: gradient badge, headline, message, optional bullet [points], a filled primary
 * button and an optional tonal secondary button, both full width.
 */
@Composable
private fun HeroCard(
    icon: ImageVector,
    title: String,
    message: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    points: List<HeroPoint> = emptyList(),
) {
    val colors = MaterialTheme.colorScheme
    val background = remember(colors.primary, colors.surfaceContainerHigh, colors.surfaceContainer) {
        Brush.linearGradient(
            listOf(
                colors.primary.copy(alpha = 0.24f).compositeOver(colors.surfaceContainerHigh),
                colors.surfaceContainer,
            ),
        )
    }
    Column(
        modifier = modifier
            .widthIn(max = HeroMaxWidth)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .background(background)
            .padding(24.dp),
    ) {
        IconBadge(icon = icon, size = 56.dp, iconSize = 28.dp, shape = CircleShape)
        Spacer(Modifier.height(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurfaceVariant,
        )
        if (points.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            points.forEach { point ->
                Row(
                    modifier = Modifier.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = point.icon,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = point.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface,
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onPrimary,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Text(text = primaryLabel, textAlign = TextAlign.Center)
        }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(
                onClick = onSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text(text = secondaryLabel, textAlign = TextAlign.Center)
            }
        }
    }
}
