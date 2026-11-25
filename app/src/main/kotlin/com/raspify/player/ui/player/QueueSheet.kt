@file:OptIn(ExperimentalMaterial3Api::class)

package com.raspify.player.ui.player

import android.net.Uri
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.playback.PlaybackUiState
import com.raspify.player.playback.PlayerConnection
import com.raspify.player.playback.QueueItem
import com.raspify.player.ui.components.CoverArt
import com.raspify.player.ui.components.PlayingIndicator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.formatTotalDuration
import com.raspify.player.ui.util.formatTrackTime
import com.raspify.player.ui.util.joinMeta
import com.raspify.player.ui.util.songCountText
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * The play queue as a modal bottom sheet, opened from Now Playing.
 *
 * It lists `PlaybackUiState.queue` in play order, highlights the current song and opens scrolled to it.
 * Tapping a song plays it, swiping it sideways removes it and dragging its handle moves it. Moving is
 * disabled while shuffle is on (a move would not change the shuffled play order): a short hint explains
 * why. The header shows the number of songs and the total duration, and "Svuota" clears the queue after a
 * confirmation. Editing is disabled while the player is disconnected.
 *
 * Edits are applied to a local copy of the queue first, so drags and swipes respond instantly; the copy
 * follows the player again as soon as it reports the change (never in the middle of a drag).
 *
 * @param onDismiss called when the sheet was dismissed (swipe down, back, tap outside, or after clearing
 *   the queue): the caller stops showing it.
 */
@Composable
fun QueueSheet(onDismiss: () -> Unit) {
    val player = LocalAppContainer.current.player
    val state by player.state.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLow

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = containerColor,
        // Edge to edge: the list scrolls behind the navigation bar and the content keeps clear of the
        // status bar by itself (see QueueSheetContent).
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        QueueSheetContent(
            state = state,
            player = player,
            containerColor = containerColor,
            onClearRequest = { confirmClear = true },
        )
    }

    if (confirmClear) {
        ClearQueueDialog(
            onConfirm = {
                confirmClear = false
                // Close the sheet first, then clear: Now Playing closes by itself once the queue is empty.
                scope.launch { sheetState.hide() }.invokeOnCompletion {
                    onDismiss()
                    player.clearQueue()
                }
            },
            onDismiss = { confirmClear = false },
        )
    }
}

@Composable
private fun QueueSheetContent(
    state: PlaybackUiState,
    player: PlayerConnection,
    containerColor: Color,
    onClearRequest: () -> Unit,
) {
    val queue = remember { QueueListState(state.queue, state.currentIndex) }
    // Opens with the current song near the top (the previous one stays visible above it).
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (state.currentIndex - 1).coerceAtLeast(0))
    val haptics = LocalHapticFeedback.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val reorderState = rememberReorderableLazyListState(
        listState,
        scrollThresholdPadding = PaddingValues(bottom = navigationBarBottom),
    ) { from, to ->
        // Reordering only happens with shuffle off: list positions are then the player's item indexes.
        queue.move(from.index, to.index)
        player.moveInQueue(from.index, to.index)
        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    // Follow the player, except during a drag: the local order is ahead of it then.
    val dragging = reorderState.isAnyItemDragging
    LaunchedEffect(state.queue, state.currentIndex, dragging) {
        if (!dragging) {
            val latest = player.state.value
            queue.sync(latest.queue, latest.currentIndex)
        }
    }

    val canEdit = state.connected
    val canReorder = canEdit && !state.shuffle
    val entries = queue.entries
    val totalDurationMs = remember(entries) { entries.sumOf { it.item.durationMs } }
    val move = { from: Int, to: Int ->
        queue.move(from, to)
        player.moveInQueue(from, to)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // A long queue makes the sheet as tall as the screen: stop it below the status bar.
                .heightIn(max = (maxHeight - statusBarTop).coerceAtLeast(0.dp)),
        ) {
            QueueHeader(
                count = entries.size,
                totalDurationMs = totalDurationMs,
                canClear = canEdit && entries.isNotEmpty(),
                onClear = onClearRequest,
            )
            if (state.shuffle) ShuffleHint()
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.player_queue_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = navigationBarBottom + 32.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f, fill = false),
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        end = 8.dp,
                        top = 4.dp,
                        bottom = navigationBarBottom + 16.dp,
                    ),
                ) {
                    itemsIndexed(entries, key = { _, entry -> entry.key }) { index, entry ->
                        ReorderableItem(reorderState, key = entry.key, enabled = canReorder) { isDragging ->
                            QueueRow(
                                item = entry.item,
                                isCurrent = entry.key == queue.currentKey,
                                isPlaying = state.isPlaying,
                                isDragging = isDragging,
                                canEdit = canEdit,
                                canReorder = canReorder,
                                containerColor = containerColor,
                                onPlay = { player.skipToQueueIndex(entry.item.index) },
                                onRemove = {
                                    queue.remove(entry.key)
                                    player.removeFromQueue(entry.item.index)
                                },
                                onMoveUp = if (canReorder && index > 0) {
                                    { move(index, index - 1) }
                                } else {
                                    null
                                },
                                onMoveDown = if (canReorder && index < entries.lastIndex) {
                                    { move(index, index + 1) }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueHeader(
    count: Int,
    totalDurationMs: Long,
    canClear: Boolean,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.player_queue_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = joinMeta(songCountText(count), formatTotalDuration(totalDurationMs)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onClear, enabled = canClear) {
            Icon(
                imageVector = Icons.Rounded.DeleteSweep,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.player_queue_clear))
        }
    }
}

@Composable
private fun ShuffleHint() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Shuffle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.player_queue_shuffle_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One queue row: swipe sideways to remove, drag the handle to move, tap to play. Screen reader users get
 * the same edits as custom actions.
 */
@Composable
private fun ReorderableCollectionItemScope.QueueRow(
    item: QueueItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isDragging: Boolean,
    canEdit: Boolean,
    canReorder: Boolean,
    containerColor: Color,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val haptics = LocalHapticFeedback.current
    val dismissState = rememberSwipeToDismissBoxState()
    val thumbnailUri = remember(item.artworkUri) { item.artworkUri?.toThumbnail() }
    val currentLabel = stringResource(R.string.player_queue_current)
    val removeLabel = stringResource(R.string.player_queue_remove)
    val moveUpLabel = stringResource(R.string.player_queue_move_up)
    val moveDownLabel = stringResource(R.string.player_queue_move_down)
    val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp, label = "queueRowElevation")

    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = { RemoveBackground(direction = dismissState.dismissDirection) },
        modifier = Modifier.padding(vertical = 2.dp),
        enableDismissFromStartToEnd = canEdit,
        enableDismissFromEndToStart = canEdit,
        gesturesEnabled = canEdit && !isDragging,
        onDismiss = { onRemove() },
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = shape,
            color = when {
                isDragging -> colors.surfaceContainerHighest
                isCurrent -> colors.primary.copy(alpha = CurrentRowTint).compositeOver(containerColor)
                else -> containerColor
            },
            shadowElevation = elevation,
        ) {
            Row(
                modifier = Modifier
                    .clickable(onClick = onPlay)
                    .heightIn(min = 64.dp)
                    .padding(start = 8.dp, end = if (canReorder) 0.dp else 16.dp, top = 6.dp, bottom = 6.dp)
                    .semantics {
                        if (isCurrent) stateDescription = currentLabel
                        customActions = buildList {
                            if (canEdit) add(CustomAccessibilityAction(removeLabel) { onRemove(); true })
                            if (onMoveUp != null) add(CustomAccessibilityAction(moveUpLabel) { onMoveUp(); true })
                            if (onMoveDown != null) add(CustomAccessibilityAction(moveDownLabel) { onMoveDown(); true })
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QueueCover(artworkUri = thumbnailUri, isCurrent = isCurrent, isPlaying = isPlaying)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title.ifBlank { stringResource(R.string.player_unknown_title) },
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = if (isCurrent) colors.primary else colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val supporting = joinMeta(item.artist, item.album)
                    if (supporting.isNotEmpty()) {
                        Text(
                            text = supporting,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (item.durationMs > 0L) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatTrackTime(item.durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (canReorder) {
                    // Decorative for screen readers: moving is offered as custom actions on the row.
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier
                            .draggableHandle(
                                onDragStarted = {
                                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                },
                            )
                            .size(48.dp)
                            .padding(12.dp),
                    )
                }
            }
        }
    }
}

/** 48dp cover, veiled with the playing indicator for the current song. */
@Composable
private fun QueueCover(artworkUri: Uri?, isCurrent: Boolean, isPlaying: Boolean) {
    val shape = MaterialTheme.shapes.small
    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        CoverArt(
            uri = artworkUri,
            modifier = Modifier.matchParentSize(),
            shape = shape,
            placeholderIcon = Icons.Rounded.MusicNote,
        )
        if (isCurrent) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(shape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                PlayingIndicator(isPlaying = isPlaying, modifier = Modifier.size(18.dp), color = Color.White)
            }
        }
    }
}

/** What a row reveals while it is swiped: a "remove" color with a bin on the side being uncovered. */
@Composable
private fun RemoveBackground(direction: SwipeToDismissBoxValue) {
    if (direction == SwipeToDismissBoxValue.Settled) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(horizontal = 24.dp),
        contentAlignment = if (direction == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        Icon(
            imageVector = Icons.Rounded.Delete,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
private fun ClearQueueDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Rounded.DeleteSweep, contentDescription = null) },
        title = { Text(stringResource(R.string.player_queue_clear_title)) },
        text = { Text(stringResource(R.string.player_queue_clear_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.player_queue_clear)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.player_queue_cancel)) }
        },
    )
}

// ---- Local queue model ----

/** One row of the sheet: a queue item plus a key that survives moves and removals. */
@Immutable
private data class QueueEntry(val key: Long, val item: QueueItem)

/**
 * The sheet's local copy of the queue. Drags and swipes change it right away; [sync] then aligns it with
 * the player. Rows keep their key across syncs (matched by media id, in order), so item animations, swipe
 * states and the dragged row stay attached to the right song, even when a song is queued twice.
 */
@Stable
private class QueueListState(queue: List<QueueItem>, currentIndex: Int) {
    /** Rows in play order. */
    var entries: List<QueueEntry> by mutableStateOf(emptyList())
        private set

    /** Key of the row of the song loaded in the player; it follows that row through local moves. */
    var currentKey: Long? by mutableStateOf(null)
        private set

    private var nextKey = 0L

    init {
        sync(queue, currentIndex)
    }

    /** Replaces the rows with the player's [queue], reusing the keys of the songs already shown. */
    fun sync(queue: List<QueueItem>, currentIndex: Int) {
        val keysByMediaId = HashMap<String, ArrayDeque<Long>>()
        entries.forEach { entry -> keysByMediaId.getOrPut(entry.item.mediaId) { ArrayDeque() }.addLast(entry.key) }
        val synced = queue.map { item ->
            QueueEntry(key = keysByMediaId[item.mediaId]?.removeFirstOrNull() ?: nextKey++, item = item)
        }
        entries = synced
        currentKey = synced.getOrNull(currentIndex)?.key
    }

    /** Moves the row at position [from] to position [to]. */
    fun move(from: Int, to: Int) {
        val current = entries
        if (from == to || from !in current.indices || to !in current.indices) return
        entries = current.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Removes the row with [key]. */
    fun remove(key: Long) {
        entries = entries.filterNot { it.key == key }
    }
}

/** The same cover at list-thumbnail size: queue items carry the large Now Playing artwork. */
private fun Uri.toThumbnail(): Uri {
    val request = ArtworkUris.parse(this) ?: return this
    return ArtworkUris.cover(request.sourceId, request.coverArtId, ArtworkUris.SIZE_THUMB) ?: this
}

/** Tint of the current song's row, over the sheet color. */
private const val CurrentRowTint = 0.14f
