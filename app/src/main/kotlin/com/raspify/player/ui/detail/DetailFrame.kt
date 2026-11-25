package com.raspify.player.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raspify.player.R
import com.raspify.player.ui.components.AudioPermissionPrompt
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.ErrorState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.util.LocalBottomContentPadding
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.isMissingPermission
import com.raspify.player.ui.util.isPermissionError
import com.raspify.player.ui.util.showMessage
import com.raspify.player.ui.util.toUserMessage
import kotlinx.coroutines.flow.Flow

/**
 * Height of the detail top bar below the status bar. Passed to `DetailHeader(topBarHeight = ...)` so the
 * header leaves exactly this space free for the bar drawn over it.
 */
internal val DetailTopBarHeight: Dp = 64.dp

private const val STATE_FADE_IN_MS = 220
private const val STATE_FADE_OUT_MS = 160
private const val TOP_BAR_FADE_MS = 200

/** Opacity of the round scrim behind the back arrow while the bar is transparent. */
private const val BACK_SCRIM_ALPHA = 0.35f
private val BackScrimRadius = 20.dp

/**
 * Common frame of the detail pages: [content] once the page is loaded, otherwise a loading indicator, an
 * error with "Riprova", or the audio permission prompt (on-device library without permission), with a
 * crossfade between them. A top bar with the back arrow is drawn over everything: transparent over the
 * header artwork, it turns opaque and shows [title] once [collapsed].
 *
 * @param state the page state.
 * @param title page title for the top bar (album, artist or playlist name); null while unknown.
 * @param collapsed whether the page header has scrolled under the top bar (see [rememberHeaderCollapsed]).
 * @param onBack back arrow action.
 * @param onRetry reloads the page ("Riprova", audio permission granted).
 * @param content the loaded page, usually a lazy list whose first item is a `DetailHeader`.
 */
@Composable
internal fun <T> DetailFrame(
    state: DetailUiState<T>,
    title: String?,
    collapsed: Boolean,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    content: @Composable (DetailUiState.Loaded<T>) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = state,
            modifier = Modifier
                .fillMaxSize()
                // Edge-to-edge: in landscape the system navigation bar (or a cutout) sits on one side, over the
                // end of the rows ("⋮" menus) or the start of the page. Keep everything clear of it.
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            transitionSpec = { fadeIn(tween(STATE_FADE_IN_MS)) togetherWith fadeOut(tween(STATE_FADE_OUT_MS)) },
            label = "detailState",
            // Animate only between kinds of state: a refreshed content (e.g. a toggled heart) just recomposes.
            contentKey = { it::class },
        ) { target ->
            when (target) {
                is DetailUiState.Loading -> LoadingState()
                is DetailUiState.Failed -> DetailError(error = target.error, onRetry = onRetry)
                is DetailUiState.Loaded -> content(target)
            }
        }
        DetailTopBar(
            title = title,
            collapsed = collapsed && state is DetailUiState.Loaded,
            onBack = onBack,
        )
    }
}

/** Error of a page that could not be loaded: the permission prompt for the local library, else a message. */
@Composable
private fun DetailError(error: Throwable, onRetry: () -> Unit) {
    if (error.isPermissionError) {
        // Also retries when the permission was granted on another screen while this page kept its failed state.
        AudioPermissionPrompt(onGranted = onRetry, retryIfGranted = error.isMissingPermission)
    } else {
        ErrorState(message = error.toUserMessage(), onRetry = onRetry)
    }
}

/**
 * The bar over the top of a detail page. While [collapsed] is false it is transparent and only shows the back
 * arrow (on a soft round scrim, readable over any artwork); when [collapsed] it fades to an opaque surface
 * showing [title], and stops touches from reaching the list scrolled beneath it.
 */
@Composable
private fun DetailTopBar(
    title: String?,
    collapsed: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val barColor = colors.surfaceContainer
    val scrimColor = colors.background
    // Read only in draw lambdas below: the fade redraws the bar without recomposing it.
    val progress by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = tween(TOP_BAR_FADE_MS),
        label = "detailTopBar",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind { drawRect(barColor.copy(alpha = progress)) }
            // Transparent, the bar lets drags through so the header area scrolls the page; opaque, it is a
            // real surface and must not let taps reach the rows scrolled under it.
            .then(if (collapsed) Modifier.pointerInput(Unit) {} else Modifier)
            .statusBarsPadding()
            // The background above spans the whole width; the back arrow and the title keep clear of a side bar.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .height(DetailTopBarHeight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.drawBehind {
                    drawCircle(
                        color = scrimColor.copy(alpha = BACK_SCRIM_ALPHA * (1f - progress)),
                        radius = BackScrimRadius.toPx(),
                    )
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.detail_back),
                )
            }
            AnimatedVisibility(
                visible = collapsed && !title.isNullOrBlank(),
                modifier = Modifier.weight(1f),
                enter = fadeIn(tween(TOP_BAR_FADE_MS)),
                exit = fadeOut(tween(TOP_BAR_FADE_MS)),
                label = "detailTopBarTitle",
            ) {
                Text(
                    text = title.orEmpty(),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp, end = 16.dp),
                )
            }
        }
    }
}

/**
 * True once the page header (the first item) has scrolled more than [threshold] (or off screen): the
 * [DetailFrame] top bar then turns opaque and shows the title. Pick a [threshold] at which the big header
 * title reaches the bar.
 */
@Composable
internal fun LazyListState.rememberHeaderCollapsed(threshold: Dp): State<Boolean> {
    val thresholdPx = with(LocalDensity.current) { threshold.roundToPx() }
    return remember(this, thresholdPx) {
        derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > thresholdPx }
    }
}

/** Grid version of [LazyListState.rememberHeaderCollapsed]; the header must be the first item of the grid. */
@Composable
internal fun LazyGridState.rememberHeaderCollapsed(threshold: Dp): State<Boolean> {
    val thresholdPx = with(LocalDensity.current) { threshold.roundToPx() }
    return remember(this, thresholdPx) {
        derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > thresholdPx }
    }
}

/** Shows the one-off [messages] of a [DetailViewModel] in the app snackbar while the page is displayed. */
@Composable
internal fun DetailMessagesEffect(messages: Flow<Int>) {
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    LaunchedEffect(messages, snackbar, resources) {
        val scope = this
        messages.collect { messageRes -> snackbar.showMessage(scope, resources.getString(messageRes)) }
    }
}

/**
 * [EmptyState] used as a list item under the page header (e.g. an empty playlist): same look, without the
 * bottom-bar padding of the full-screen version, since the list already reserves it.
 */
@Composable
internal fun DetailEmptyState(
    icon: ImageVector,
    title: String,
    message: String? = null,
) {
    CompositionLocalProvider(LocalBottomContentPadding provides 0.dp) {
        EmptyState(icon = icon, title = title, message = message)
    }
}
