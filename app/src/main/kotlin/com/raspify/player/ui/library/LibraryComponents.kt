package com.raspify.player.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raspify.player.R
import com.raspify.player.data.prefs.AlbumGridSize
import com.raspify.player.ui.components.AudioPermissionPrompt
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.ErrorState
import com.raspify.player.ui.components.SourceSwitcher
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.isMissingPermission
import com.raspify.player.ui.util.isPermissionError
import com.raspify.player.ui.util.screenContentPadding
import com.raspify.player.ui.util.showMessage
import com.raspify.player.ui.util.toUserMessage
import kotlinx.coroutines.flow.Flow

/**
 * Minimum cell width of the cover grids at the default ("Medie") size: two columns on phones, more on tablets and in
 * landscape. The grids follow the user's size through [coverGridCells].
 */
internal val CoverGridMinCellSize: Dp = coverGridMinCellWidthDp(AlbumGridSize.MEDIUM).dp

/** Horizontal gap between the cells of a cover grid. */
internal val CoverGridHorizontalSpacing: Dp = COVER_GRID_SPACING_DP.dp

/** Vertical gap between the rows of a cover grid (the cards add a little padding of their own). */
internal val CoverGridVerticalSpacing: Dp = 16.dp

/** Content padding of a cover grid: side margins, and room for the bottom bar and mini player below. */
@Composable
internal fun coverGridContentPadding(): PaddingValues =
    screenContentPadding(top = 8.dp, horizontal = 16.dp, extraBottom = 24.dp)

/**
 * Common frame of the library tabs.
 *
 * The header shows the tab [title] in a bold headline with an optional [subtitle] below it (the album order,
 * the number of artists...), the tab's own [actions] followed by "Cerca" and "Impostazioni", and the
 * [SourceSwitcher] chip, so the source can be changed (or fixed, when it is offline) right where its content
 * is shown. The header tints to `surfaceContainer` while [scrolled] is true, like a pinned top app bar.
 *
 * [content] fills the rest of the screen. Scrolling content must add `LocalBottomContentPadding` itself
 * (see [coverGridContentPadding]); the shared Loading/Error/Empty states already do. Everything sits on a
 * [Surface], so texts and icons get the theme's content colors.
 *
 * @param title tab title ("Album", "Artisti", "Playlist").
 * @param subtitle short line under the title; null or empty hides it.
 * @param nav used by the search and settings actions and by the source switcher.
 * @param scrolled whether content is scrolled under the header.
 * @param actions extra top bar actions shown before search and settings (e.g. the album order menu).
 * @param headerAccessory controls shown after the source switcher, on its line (e.g. the "Solo scaricati" chip).
 * @param content the tab content.
 */
@Composable
internal fun LibraryScaffold(
    title: String,
    subtitle: String?,
    nav: AppNavigator,
    scrolled: Boolean,
    actions: @Composable RowScope.() -> Unit = {},
    headerAccessory: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val headerColor = animateColorAsState(
        targetValue = if (scrolled) colors.surfaceContainer else colors.background,
        animationSpec = tween(durationMillis = 250),
        label = "libraryHeaderColor",
    )
    // Edge-to-edge: the header extends behind the status bar, everything stays clear of side cutouts/bars.
    val headerInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    val contentInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)

    Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // Read in the draw phase only: the tint animates without recomposing the header.
                    .drawBehind { drawRect(headerColor.value) }
                    .windowInsetsPadding(headerInsets)
                    .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 12.dp),
            ) {
                // A plain row rather than a fixed-height top app bar: the two-line title can grow with large fonts.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LibraryTitle(title = title, subtitle = subtitle, modifier = Modifier.weight(1f))
                    actions()
                    IconButton(onClick = { nav.openSearch() }) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = stringResource(R.string.library_search),
                        )
                    }
                    IconButton(onClick = { nav.openSettings() }) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.library_settings),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (headerAccessory == null) {
                    SourceSwitcher(nav = nav)
                } else {
                    Row(
                        modifier = Modifier.padding(end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // The switcher gives way to the accessory when a long source name would push it off screen.
                        SourceSwitcher(nav = nav, modifier = Modifier.weight(1f, fill = false))
                        headerAccessory()
                    }
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .windowInsetsPadding(contentInsets),
                content = content,
            )
        }
    }
}

/** Bold tab title with an optional secondary line; resizes smoothly when the subtitle appears. */
@Composable
private fun LibraryTitle(title: String, subtitle: String?, modifier: Modifier = Modifier) {
    Column(modifier = modifier.animateContentSize()) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (!subtitle.isNullOrEmpty()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Pull-to-refresh container of the library lists, with the indicator in the accent color.
 *
 * @param refreshing true while a reload runs (the indicator spins at the top).
 * @param onRefresh called when the user pulls down far enough.
 * @param modifier extra modifiers; the box fills the available space.
 * @param content the scrolling list or grid.
 */
@Composable
internal fun LibraryRefreshBox(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
        state = state,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = state,
                isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter),
                color = MaterialTheme.colorScheme.primary,
            )
        },
        content = content,
    )
}

/**
 * Full-area error of a library tab: the audio permission prompt when the on-device library may not be read,
 * otherwise a clear Italian message with "Riprova".
 *
 * @param error what went wrong.
 * @param onRetry reloads the tab (also called once the permission is granted).
 * @param modifier extra modifiers.
 */
@Composable
internal fun LibraryError(
    error: Throwable,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (error.isPermissionError) {
        // Also retries when the permission was granted on another screen while this tab kept its failed state.
        AudioPermissionPrompt(onGranted = onRetry, modifier = modifier, retryIfGranted = error.isMissingPermission)
    } else {
        ErrorState(message = error.toUserMessage(), onRetry = onRetry, modifier = modifier)
    }
}

/**
 * Empty state for an on-device library without music: suggests adding a Subsonic/Navidrome server.
 *
 * @param nav opens the server editor.
 * @param modifier extra modifiers.
 */
@Composable
internal fun LocalLibraryEmpty(
    nav: AppNavigator,
    modifier: Modifier = Modifier,
) {
    EmptyState(
        icon = Icons.Rounded.LibraryMusic,
        title = stringResource(R.string.library_local_empty_title),
        message = stringResource(R.string.library_local_empty_message),
        actionLabel = stringResource(R.string.library_add_server),
        onAction = { nav.openServerEditor(null) },
        modifier = modifier,
    )
}

/**
 * Shows every error emitted by [errors] (pull-to-refresh reloads that failed while the previous content stayed
 * on screen) as a snackbar: "Aggiornamento non riuscito." followed by the reason.
 *
 * @param errors the ViewModel's refresh error stream.
 */
@Composable
internal fun RefreshErrorSnackbars(errors: Flow<Throwable>) {
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    LaunchedEffect(errors, snackbar, resources) {
        val scope = this
        errors.collect { error ->
            val message = resources.getString(R.string.library_refresh_failed, error.toUserMessage(resources))
            snackbar.showMessage(scope, message)
        }
    }
}
