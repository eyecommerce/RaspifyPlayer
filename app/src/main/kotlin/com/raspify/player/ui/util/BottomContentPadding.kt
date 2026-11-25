package com.raspify.player.ui.util

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Height of the app chrome that floats over the bottom of every screen: the bottom navigation bar, the
 * mini player (when something is playing) and the system navigation bar inset. Provided by `AppRoot`.
 *
 * Screens are drawn edge-to-edge *behind* that chrome (content shows through around the floating mini
 * player), so every scrolling container must add this value to its bottom content padding, otherwise the
 * last items stay hidden behind the bar. For example:
 *
 * ```
 * LazyColumn(contentPadding = PaddingValues(bottom = LocalBottomContentPadding.current + 16.dp)) { ... }
 * // or simply
 * LazyColumn(contentPadding = screenContentPadding()) { ... }
 * ```
 *
 * Non-scrolling screens (forms, empty/error states) can apply it as a plain bottom padding. The value
 * changes when the mini player or the bottom bar appears or disappears, so read it in composition.
 * It already includes the navigation bar inset: do not add `navigationBarsPadding()` on top of it.
 */
val LocalBottomContentPadding = compositionLocalOf { 0.dp }

/**
 * Content padding for a screen's main scrolling list: [top] and [horizontal] as given, bottom =
 * [LocalBottomContentPadding] + [extraBottom] (a little breathing room under the last item).
 */
@Composable
fun screenContentPadding(top: Dp = 0.dp, horizontal: Dp = 0.dp, extraBottom: Dp = 16.dp): PaddingValues =
    PaddingValues(
        start = horizontal,
        top = top,
        end = horizontal,
        bottom = LocalBottomContentPadding.current + extraBottom,
    )
