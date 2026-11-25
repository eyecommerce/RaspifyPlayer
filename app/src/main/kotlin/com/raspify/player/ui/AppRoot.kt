package com.raspify.player.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.raspify.player.R
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.data.prefs.StartTab
import com.raspify.player.ui.detail.AlbumDetailScreen
import com.raspify.player.ui.detail.ArtistDetailScreen
import com.raspify.player.ui.components.OfflineBanner
import com.raspify.player.ui.detail.PlaylistDetailScreen
import com.raspify.player.ui.downloads.DownloadsScreen
import com.raspify.player.ui.home.HomeScreen
import com.raspify.player.ui.library.AlbumsScreen
import com.raspify.player.ui.library.ArtistsScreen
import com.raspify.player.ui.library.PlaylistsScreen
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.navigation.Routes
import com.raspify.player.ui.player.MiniPlayer
import com.raspify.player.ui.player.NowPlayingScreen
import com.raspify.player.ui.radio.RadioEditScreen
import com.raspify.player.ui.radio.RadioScreen
import com.raspify.player.ui.search.SearchScreen
import com.raspify.player.ui.settings.EqualizerScreen
import com.raspify.player.ui.settings.HomeCustomizeScreen
import com.raspify.player.ui.settings.ServerEditScreen
import com.raspify.player.ui.settings.SettingsScreen
import com.raspify.player.ui.util.LocalBottomContentPadding
import com.raspify.player.ui.util.LocalSnackbarHostState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app shell (phone UI): the [NavHost] with every screen, the bottom chrome (floating [MiniPlayer]
 * above the 4-tab bottom navigation bar), the full-screen Now Playing overlay sliding up from the
 * bottom, and the app-wide snackbar host.
 *
 * Screens are laid out edge-to-edge behind the bottom chrome and read its height from
 * [LocalBottomContentPadding]; [LocalSnackbarHostState] is provided for confirmations. Playback errors
 * (`PlaybackUiState.errorMessage`) are shown as snackbars and then dismissed on the player.
 *
 * At a cold start the app opens on the tab chosen in Settings → "Aspetto" (`AppSettings.startTab`): Home shows
 * first (nothing waits for the settings), then the saved tab is selected as soon as the settings are read, unless the
 * user has already moved on. It is applied once per launch: not again after a configuration change or a process
 * recreation (the saved navigation state wins), and not when the setting changes while the app is open.
 *
 * Requires [LocalAppContainer] and the Raspify theme (see `MainActivity`). [MiniPlayer] receives
 * `Modifier.fillMaxWidth()` and owns its own margins and card look.
 */
@Composable
fun AppRoot() {
    val container = LocalAppContainer.current
    val playback by container.player.state.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val nowPlayingState = rememberSaveable { mutableStateOf(false) }
    val navigator = remember(navController, nowPlayingState) { RootNavigator(navController, nowPlayingState) }
    val snackbarHostState = remember { SnackbarHostState() }

    val currentEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentEntry?.destination?.route
    // The tab owning the visible screen: the tab root itself, or for pages pushed on top of a tab
    // (album, artist...) the last tab that was shown or picked.
    val routeTab = Tab.forRoute(currentRoute)
    var lastTab by rememberSaveable { mutableStateOf(Tab.HOME) }
    LaunchedEffect(routeTab) {
        if (routeTab != null) lastTab = routeTab
    }
    val selectedTab = routeTab ?: lastTab
    val showNavigationBar = currentRoute !in RoutesWithoutNavigationBar
    val hasNowPlaying = playback.nowPlaying != null
    val showMiniPlayer = hasNowPlaying && currentRoute !in RoutesWithoutMiniPlayer
    val nowPlayingVisible = nowPlayingState.value

    // Start tab: once per launch (saved, so a recreated activity or process keeps its own navigation instead).
    var startTabApplied by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (startTabApplied) return@LaunchedEffect
        val startTab = withTimeoutOrNull(START_TAB_WAIT_MS) { container.settings.flow.first().startTab }
        startTabApplied = true
        val tab = startTab?.toTab() ?: return@LaunchedEffect
        if (tab == Tab.HOME) return@LaunchedEffect
        // Only while the user is still on the untouched Home page: never yank them away from where they went.
        val untouched = runCatching {
            navController.currentBackStackEntry?.destination?.route == Routes.HOME &&
                navController.previousBackStackEntry == null
        }.getOrDefault(false)
        if (untouched && !nowPlayingState.value) {
            lastTab = tab
            runCatching { navigator.selectTab(tab, reselected = false) }
        }
    }

    // Nothing left to show (queue cleared): close Now Playing.
    LaunchedEffect(hasNowPlaying) {
        if (!hasNowPlaying) nowPlayingState.value = false
    }

    val errorMessage = playback.errorMessage
    LaunchedEffect(errorMessage) {
        if (errorMessage != null) {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = errorMessage,
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            container.player.dismissError()
        }
    }

    val density = LocalDensity.current
    var bottomChromeHeight by remember { mutableStateOf(0.dp) }

    CompositionLocalProvider(
        LocalSnackbarHostState provides snackbarHostState,
        // Material3's default content color is black: screens without their own Surface/Scaffold (the detail
        // pages) must still draw untinted texts and icons in the theme's color, readable on the dark background.
        LocalContentColor provides MaterialTheme.colorScheme.onBackground,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            CompositionLocalProvider(LocalBottomContentPadding provides bottomChromeHeight) {
                RaspifyNavHost(navController = navController, nav = navigator, modifier = Modifier.fillMaxSize())
            }

            BottomChrome(
                showMiniPlayer = showMiniPlayer,
                showNavigationBar = showNavigationBar,
                selectedTab = selectedTab,
                onExpandPlayer = { navigator.openNowPlaying() },
                onSelectTab = { tab ->
                    val reselected = tab == selectedTab
                    lastTab = tab
                    navigator.selectTab(tab, reselected = reselected)
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { size -> bottomChromeHeight = with(density) { size.height.toDp() } },
            )

            NowPlayingOverlay(
                visible = nowPlayingVisible,
                onCollapse = { nowPlayingState.value = false },
                nav = navigator,
            )

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .then(
                        if (nowPlayingVisible) {
                            Modifier.navigationBarsPadding()
                        } else {
                            Modifier.padding(bottom = bottomChromeHeight)
                        },
                    ),
            )
        }
    }
}

// ---- Navigation graph ----

private const val ARG_TYPE = "type"

/** How long a cold start waits for the saved start tab before staying on Home. */
private const val START_TAB_WAIT_MS = 3_000L
private const val ARG_ID = "id"
private const val ARG_SOURCE_ID = "sourceId"

/** Full-screen routes with their own top bar and no bottom navigation (keyboard-heavy or settings). */
private val RoutesWithoutNavigationBar = setOf(
    Routes.SEARCH,
    Routes.SETTINGS,
    Routes.SERVER_EDIT,
    Routes.EQUALIZER,
    Routes.HOME_CUSTOMIZE,
    Routes.RADIO_EDIT,
)

/** Forms where the mini player would sit over the keyboard. */
private val RoutesWithoutMiniPlayer = setOf(Routes.SERVER_EDIT, Routes.RADIO_EDIT)

@Composable
private fun RaspifyNavHost(
    navController: NavHostController,
    nav: AppNavigator,
    modifier: Modifier = Modifier,
) {
    val detailArguments = remember {
        listOf(
            navArgument(ARG_SOURCE_ID) { type = NavType.StringType },
            navArgument(ARG_ID) { type = NavType.StringType },
        )
    }
    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        modifier = modifier,
        enterTransition = { fadeIn(animationSpec = tween(220)) },
        exitTransition = { fadeOut(animationSpec = tween(160)) },
        popEnterTransition = { fadeIn(animationSpec = tween(220)) },
        popExitTransition = { fadeOut(animationSpec = tween(160)) },
    ) {
        // Argument values arrive already Uri-decoded by Navigation (Routes builds them Uri-encoded).
        composable(Routes.HOME) { HomeScreen(nav = nav) }
        composable(
            route = Routes.ALBUMS,
            arguments = listOf(
                navArgument(ARG_TYPE) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            AlbumsScreen(nav = nav, initialType = entry.albumListTypeArg())
        }
        composable(Routes.ARTISTS) { ArtistsScreen(nav = nav) }
        composable(Routes.PLAYLISTS) { PlaylistsScreen(nav = nav) }
        composable(Routes.SEARCH) { SearchScreen(nav = nav) }
        composable(Routes.SETTINGS) { SettingsScreen(nav = nav) }
        composable(
            route = Routes.SERVER_EDIT,
            arguments = listOf(
                navArgument(ARG_ID) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            ServerEditScreen(serverId = entry.arguments?.getString(ARG_ID), nav = nav)
        }
        composable(route = Routes.ALBUM, arguments = detailArguments) { entry ->
            AlbumDetailScreen(sourceId = entry.stringArg(ARG_SOURCE_ID), albumId = entry.stringArg(ARG_ID), nav = nav)
        }
        composable(route = Routes.ARTIST, arguments = detailArguments) { entry ->
            ArtistDetailScreen(sourceId = entry.stringArg(ARG_SOURCE_ID), artistId = entry.stringArg(ARG_ID), nav = nav)
        }
        composable(route = Routes.PLAYLIST, arguments = detailArguments) { entry ->
            PlaylistDetailScreen(sourceId = entry.stringArg(ARG_SOURCE_ID), playlistId = entry.stringArg(ARG_ID), nav = nav)
        }
        // Feature screens, each in its own file.
        composable(Routes.DOWNLOADS) { DownloadsScreen(nav = nav) }
        composable(Routes.EQUALIZER) { EqualizerScreen(nav = nav) }
        composable(Routes.HOME_CUSTOMIZE) { HomeCustomizeScreen(nav = nav) }
        composable(Routes.RADIO) { RadioScreen(nav = nav) }
        composable(
            route = Routes.RADIO_EDIT,
            arguments = listOf(
                navArgument(ARG_ID) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            RadioEditScreen(stationId = entry.arguments?.getString(ARG_ID), nav = nav)
        }
    }
}

private fun NavBackStackEntry.stringArg(name: String): String = arguments?.getString(name).orEmpty()

private fun NavBackStackEntry.albumListTypeArg(): AlbumListType? {
    val raw = arguments?.getString(ARG_TYPE) ?: return null
    return AlbumListType.entries.firstOrNull { it.name == raw }
}

// ---- Bottom chrome ----

/** The four bottom navigation tabs. [pattern] is the NavHost route, [target] the route navigated to. */
private enum class Tab(
    val pattern: String,
    val target: String,
    val icon: ImageVector,
    @get:StringRes val label: Int,
) {
    HOME(Routes.HOME, Routes.HOME, Icons.Rounded.Home, R.string.ui_tab_home),
    ALBUMS(Routes.ALBUMS, Routes.albums(), Icons.Rounded.Album, R.string.ui_tab_albums),
    ARTISTS(Routes.ARTISTS, Routes.ARTISTS, Icons.Rounded.Person, R.string.ui_tab_artists),
    PLAYLISTS(Routes.PLAYLISTS, Routes.PLAYLISTS, Icons.AutoMirrored.Rounded.QueueMusic, R.string.ui_tab_playlists),
    ;

    companion object {
        fun forRoute(route: String?): Tab? = entries.firstOrNull { it.pattern == route }
    }
}

/** The bottom-bar tab of a start tab setting. */
private fun StartTab.toTab(): Tab = when (this) {
    StartTab.HOME -> Tab.HOME
    StartTab.ALBUMS -> Tab.ALBUMS
    StartTab.ARTISTS -> Tab.ARTISTS
    StartTab.PLAYLISTS -> Tab.PLAYLISTS
}

/** Mini player (when something is loaded) stacked above the navigation bar, anchored to the bottom. */
@Composable
private fun BottomChrome(
    showMiniPlayer: Boolean,
    showNavigationBar: Boolean,
    selectedTab: Tab,
    onExpandPlayer: () -> Unit,
    onSelectTab: (Tab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        // "Offline: solo brani scaricati" while the active source serves from its downloads (no space otherwise).
        OfflineBanner(modifier = Modifier.fillMaxWidth())
        AnimatedVisibility(
            visible = showMiniPlayer,
            enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
        ) {
            MiniPlayer(onExpand = onExpandPlayer, modifier = Modifier.fillMaxWidth())
        }
        AnimatedVisibility(
            visible = showNavigationBar,
            enter = expandVertically(expandFrom = Alignment.Top),
            exit = shrinkVertically(shrinkTowards = Alignment.Top),
        ) {
            RaspifyNavigationBar(selectedTab = selectedTab, onSelectTab = onSelectTab)
        }
        if (!showNavigationBar) {
            // Keep content (and the mini player) clear of the system navigation bar.
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsBottomHeight(WindowInsets.navigationBars),
            )
        }
    }
}

@Composable
private fun RaspifyNavigationBar(selectedTab: Tab, onSelectTab: (Tab) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selectedTab,
                onClick = { onSelectTab(tab) },
                icon = { Icon(imageVector = tab.icon, contentDescription = null) },
                label = { Text(text = stringResource(tab.label), maxLines = 1) },
            )
        }
    }
}

// ---- Now Playing overlay ----

/** Full-screen Now Playing, above everything (bottom bar included), sliding up from the bottom. */
@Composable
private fun NowPlayingOverlay(
    visible: Boolean,
    onCollapse: () -> Unit,
    nav: AppNavigator,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.fillMaxSize(),
        enter = slideInVertically(animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing)) { it },
        exit = slideOutVertically(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { it },
    ) {
        // Registered after the NavHost's own back handling, so it wins while the overlay is shown.
        BackHandler(onBack = onCollapse)
        val navigationBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        CompositionLocalProvider(LocalBottomContentPadding provides navigationBarInset) {
            // Opaque surface: blocks touches to the screens below and avoids see-through during the slide.
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                NowPlayingScreen(onCollapse = onCollapse, nav = nav)
            }
        }
    }
}

// ---- AppNavigator implementation ----

/**
 * [AppNavigator] backed by the NavHost controller. Every navigation also collapses the Now Playing
 * overlay, so links inside Now Playing (artist, album) land on the requested page.
 */
private class RootNavigator(
    private val navController: NavHostController,
    private val nowPlayingVisible: MutableState<Boolean>,
) : AppNavigator {

    override fun openAlbum(sourceId: String, albumId: String) =
        openDetail(Routes.ALBUM, Routes.album(sourceId, albumId), sourceId, albumId)

    override fun openArtist(sourceId: String, artistId: String) =
        openDetail(Routes.ARTIST, Routes.artist(sourceId, artistId), sourceId, artistId)

    override fun openPlaylist(sourceId: String, playlistId: String) =
        openDetail(Routes.PLAYLIST, Routes.playlist(sourceId, playlistId), sourceId, playlistId)

    /**
     * "Mostra tutto": the albums in the [type] order become the Albums tab's page, replacing whatever that tab showed
     * before (the requested order must win), so the bottom bar shows the list again when the user comes back to it.
     */
    override fun openAlbumList(type: AlbumListType) {
        collapseNowPlaying()
        val current = navController.currentBackStackEntry
        val listOnTop = current?.destination?.route == Routes.ALBUMS
        // Double tap while the transition runs: this very list is already on top.
        if (listOnTop && current.arguments?.getString(ARG_TYPE) == type.name) return
        // Saved back stacks are keyed by destination, and the list shares the Albums tab's destination. If the tab's
        // old stack stayed saved, leaving the list through the bottom bar could not save it: its entry (and its
        // ViewModel, still loading on every source switch) would be orphaned until the activity finishes, and the tab
        // would come back with its old page. So drop the old stack, and its ViewModels, first. Nothing is saved
        // (no-op) when the tab was never left.
        navController.graph.findNode(Routes.ALBUMS)?.let { albums -> navController.clearBackStack(albums.id) }
        navController.navigate(Routes.albums(type)) {
            // Like a tab switch, without restoring the Albums stack. Another list already on top (a second
            // "Mostra tutto" during the transition) is replaced, not saved, for the same reason as above.
            popUpTo(navController.graph.findStartDestination().id) { saveState = !listOnTop }
            launchSingleTop = true
        }
    }

    override fun openSearch() {
        collapseNowPlaying()
        navController.navigate(Routes.SEARCH) { launchSingleTop = true }
    }

    override fun openSettings() {
        collapseNowPlaying()
        navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
    }

    override fun openServerEditor(serverId: String?) {
        collapseNowPlaying()
        navController.navigate(Routes.serverEdit(serverId)) { launchSingleTop = true }
    }

    override fun openNowPlaying() {
        nowPlayingVisible.value = true
    }

    override fun openDownloads() = openScreen(Routes.DOWNLOADS)

    override fun openEqualizer() = openScreen(Routes.EQUALIZER)

    override fun openHomeCustomize() = openScreen(Routes.HOME_CUSTOMIZE)

    override fun openRadio() = openScreen(Routes.RADIO)

    override fun openRadioEditor(stationId: String?) = openScreen(Routes.radioEdit(stationId))

    override fun openPlaylists() = selectTab(Tab.PLAYLISTS, reselected = false)

    /** Pushes a screen without arguments (or with its arguments in [route]), not twice on double taps. */
    private fun openScreen(route: String) {
        collapseNowPlaying()
        navController.navigate(route) { launchSingleTop = true }
    }

    override fun back() {
        if (nowPlayingVisible.value) {
            collapseNowPlaying()
        } else if (navController.previousBackStackEntry != null) {
            navController.popBackStack()
        }
    }

    /**
     * Bottom navigation: switches tab keeping each tab's own back stack. Re-selecting the current tab
     * pops back to its root page.
     */
    fun selectTab(tab: Tab, reselected: Boolean) {
        collapseNowPlaying()
        if (reselected && navController.popBackStack(tab.pattern, inclusive = false)) return
        navController.navigate(tab.target) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    /** Pushes a detail page, unless that very page is already on top (double taps, "go to" the same album). */
    private fun openDetail(pattern: String, route: String, sourceId: String, id: String) {
        collapseNowPlaying()
        val current = navController.currentBackStackEntry
        val alreadyShown = current != null &&
            current.destination.route == pattern &&
            current.arguments?.getString(ARG_SOURCE_ID) == sourceId &&
            current.arguments?.getString(ARG_ID) == id
        if (!alreadyShown) navController.navigate(route)
    }

    private fun collapseNowPlaying() {
        nowPlayingVisible.value = false
    }
}
