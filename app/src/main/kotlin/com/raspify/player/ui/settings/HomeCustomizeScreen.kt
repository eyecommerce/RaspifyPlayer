package com.raspify.player.ui.settings

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.data.prefs.HomeSectionSetting
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.library.rememberLibrarySettingsWriter
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalBottomContentPadding
import kotlinx.coroutines.flow.map
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Key of the explanation at the top of the list (lower case: never the name of a section kind). */
private const val KEY_INTRO = "customize_intro"

/**
 * "Personalizza Home" (`Routes.HOME_CUSTOMIZE`, from Settings → "Aspetto" and the Home overflow menu): every Home
 * section as a card with its name, a short explanation and a switch, in the Home order. Dragging a card by its handle
 * reorders the sections (`sh.calvin.reorderable`); screen readers get "Sposta su" / "Sposta giù" actions instead.
 * Every change is saved at once with `SettingsRepository.setHomeSections` (the order when the drag ends); "Ripristina"
 * in the top bar brings back the default order with every section on. Home follows the changes live.
 *
 * Sections the active source cannot provide stay listed (the choice is per app, not per source) and are simply not
 * shown on Home.
 *
 * @param nav app navigation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeCustomizeScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val savedFlow = remember(container) { container.settings.flow.map { it.homeSections } }
    val saved by savedFlow.collectAsStateWithLifecycle(initialValue = null)
    // The screen's own copy: it leads while the user drags, and is written back on every change.
    var sections by remember { mutableStateOf<List<HomeSectionSetting>?>(null) }
    LaunchedEffect(saved) {
        val stored = saved
        if (sections == null && stored != null) sections = stored
    }
    val save = rememberLibrarySettingsWriter()
    val commit: (List<HomeSectionSetting>) -> Unit = { updated ->
        sections = updated
        save { it.setHomeSections(updated) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.custom_home_title)) },
                navigationIcon = { SettingsBackButton(onBack = nav::back) },
                actions = {
                    IconButton(
                        onClick = { commit(HomeSectionSetting.DEFAULTS) },
                        enabled = sections != null,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = stringResource(R.string.custom_home_reset_description),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val current = sections
        if (current == null) {
            LoadingState(modifier = Modifier.padding(padding))
        } else {
            HomeCustomizeList(
                sections = current,
                contentPadding = PaddingValues(
                    top = padding.calculateTopPadding() + 4.dp,
                    bottom = LocalBottomContentPadding.current + 24.dp,
                ),
                onMoveWhileDragging = { updated -> sections = updated },
                onCommit = commit,
            )
        }
    }
}

/**
 * The reorderable list. [onMoveWhileDragging] follows the drag without saving; [onCommit] saves (drag ended, switch,
 * accessibility move).
 */
@Composable
private fun HomeCustomizeList(
    sections: List<HomeSectionSetting>,
    contentPadding: PaddingValues,
    onMoveWhileDragging: (List<HomeSectionSetting>) -> Unit,
    onCommit: (List<HomeSectionSetting>) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    // The callbacks below outlive a recomposition: always act on the latest list.
    val latest by rememberUpdatedState(sections)
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val fromKind = homeCustomizeKindOf(from.key) ?: return@rememberReorderableLazyListState
        val toKind = homeCustomizeKindOf(to.key) ?: return@rememberReorderableLazyListState
        onMoveWhileDragging(homeCustomizeMove(latest, fromKind, toKind))
        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        contentPadding = contentPadding,
    ) {
        item(key = KEY_INTRO, contentType = KEY_INTRO) {
            Text(
                text = stringResource(R.string.custom_home_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 12.dp),
            )
        }
        itemsIndexed(sections, key = { _, setting -> setting.section.name }, contentType = { _, _ -> "section" }) { index, setting ->
            ReorderableItem(reorderState, key = setting.section.name) { isDragging ->
                SectionCard(
                    setting = setting,
                    isDragging = isDragging,
                    onEnabledChange = { enabled ->
                        onCommit(homeCustomizeSetEnabled(latest, setting.section, enabled))
                    },
                    onDragStarted = { haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) },
                    onDragStopped = { onCommit(latest) },
                    onMoveUp = if (index > 0) {
                        { onCommit(homeCustomizeMoveAt(latest, index, index - 1)) }
                    } else {
                        null
                    },
                    onMoveDown = if (index < sections.lastIndex) {
                        { onCommit(homeCustomizeMoveAt(latest, index, index + 1)) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/**
 * One section: icon badge, name, explanation, switch (the whole card toggles it) and the drag handle. Lifted while
 * dragged.
 */
@Composable
private fun ReorderableCollectionItemScope.SectionCard(
    setting: HomeSectionSetting,
    isDragging: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onDragStarted: () -> Unit,
    onDragStopped: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val kind = setting.section
    val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp, label = "sectionCardElevation")
    val container by animateColorAsState(
        targetValue = if (isDragging) colors.surfaceContainerHighest else colors.surfaceContainer,
        label = "sectionCardColor",
    )
    val moveUpLabel = stringResource(R.string.custom_home_move_up)
    val moveDownLabel = stringResource(R.string.custom_home_move_down)
    val title = kind.titleRes()?.let { stringResource(it) } ?: kind.name
    val summary = kind.summaryRes()?.let { stringResource(it) }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = container,
        shadowElevation = elevation,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp),
    ) {
        Row(
            modifier = Modifier
                .toggleable(value = setting.enabled, role = Role.Switch, onValueChange = onEnabledChange)
                .semantics {
                    customActions = listOfNotNull(
                        onMoveUp?.let { move -> CustomAccessibilityAction(moveUpLabel) { move(); true } },
                        onMoveDown?.let { move -> CustomAccessibilityAction(moveDownLabel) { move(); true } },
                    )
                }
                .heightIn(min = 72.dp)
                .padding(start = 16.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsIcon(
                icon = kind.icon(),
                tint = if (setting.enabled) colors.primary else colors.onSurfaceVariant,
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                )
                if (summary != null) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            // The card handles the toggle (and its semantics); the switch only shows the value.
            Switch(checked = setting.enabled, onCheckedChange = null)
            // Decorative for screen readers: moving is offered as custom actions on the card.
            Icon(
                imageVector = Icons.Rounded.DragHandle,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier
                    .draggableHandle(
                        onDragStarted = { onDragStarted() },
                        onDragStopped = onDragStopped,
                    )
                    .size(48.dp)
                    .padding(12.dp),
            )
        }
    }
}

@StringRes
private fun HomeSectionKind.titleRes(): Int? = when (this) {
    HomeSectionKind.QUICK_ACTIONS -> R.string.custom_section_quick_actions
    HomeSectionKind.DOWNLOADED -> R.string.custom_section_downloaded
    HomeSectionKind.RADIO -> R.string.custom_section_radio
    HomeSectionKind.NEWEST -> R.string.custom_section_newest
    HomeSectionKind.RECENT -> R.string.custom_section_recent
    HomeSectionKind.FREQUENT -> R.string.custom_section_frequent
    HomeSectionKind.RANDOM -> R.string.custom_section_random
    HomeSectionKind.STARRED -> R.string.custom_section_starred
    HomeSectionKind.PLAYLISTS -> R.string.custom_section_playlists
}

@StringRes
private fun HomeSectionKind.summaryRes(): Int? = when (this) {
    HomeSectionKind.QUICK_ACTIONS -> R.string.custom_section_quick_actions_summary
    HomeSectionKind.DOWNLOADED -> R.string.custom_section_downloaded_summary
    HomeSectionKind.RADIO -> R.string.custom_section_radio_summary
    HomeSectionKind.NEWEST -> R.string.custom_section_newest_summary
    HomeSectionKind.RECENT -> R.string.custom_section_recent_summary
    HomeSectionKind.FREQUENT -> R.string.custom_section_frequent_summary
    HomeSectionKind.RANDOM -> R.string.custom_section_random_summary
    HomeSectionKind.STARRED -> R.string.custom_section_starred_summary
    HomeSectionKind.PLAYLISTS -> R.string.custom_section_playlists_summary
}

private fun HomeSectionKind.icon(): ImageVector = when (this) {
    HomeSectionKind.QUICK_ACTIONS -> Icons.Rounded.Bolt
    HomeSectionKind.DOWNLOADED -> Icons.Rounded.DownloadDone
    HomeSectionKind.RADIO -> Icons.Rounded.Radio
    HomeSectionKind.NEWEST -> Icons.Rounded.NewReleases
    HomeSectionKind.RECENT -> Icons.Rounded.History
    HomeSectionKind.FREQUENT -> Icons.AutoMirrored.Rounded.TrendingUp
    HomeSectionKind.RANDOM -> Icons.Rounded.Explore
    HomeSectionKind.STARRED -> Icons.Rounded.Favorite
    HomeSectionKind.PLAYLISTS -> Icons.AutoMirrored.Rounded.QueueMusic
}
