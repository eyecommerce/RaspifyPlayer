@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.MediaIds
import com.raspify.player.core.MediaRef
import com.raspify.player.data.radio.RadioListState
import com.raspify.player.data.radio.RadioRepository
import com.raspify.player.data.source.MusicSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * The "Radio" group of the Android Auto Home tab, plugged into [LibraryTree]:
 * a browsable node `node/radio/<src>` (list style) whose children are the playable stations (`radio/<src>/<id>`
 * items from `MediaItemFactory.radio`, no stream: the service resolves it when one is played), shown when at least
 * one station exists.
 *
 * Called on the main thread (the session's application thread); every suspend function is main-safe (the
 * repository answers from its cache, waiting at most about 2 s for a server) and never throws.
 *
 * @param context for strings and icons (`R.drawable.ic_auto_radio`).
 * @param radio the stations.
 */
class RadioNodes(private val context: Context, private val radio: RadioRepository) {

    /** Rows inserted in the Home tab right after the quick actions (and after the "Scaricati" rows). */
    suspend fun homeItems(source: MusicSource): List<MediaItem> {
        val stations = radio.listFor(source.id)
        if (stations.isEmpty()) return emptyList()
        return listOf(groupItem(source.id, stations.size))
    }

    /**
     * Children of a `node/radio/...` id. [path] is the decoded node path without the `node` prefix
     * (`path[0] == MediaIds.Nodes.RADIO`). `pageSize == Int.MAX_VALUE` means no paging (Android Auto): such a
     * list is kept within `LibraryTree.PART_SIZE` rows. Null for an id this provider never produced.
     */
    suspend fun children(path: List<String>, page: Int, pageSize: Int): List<MediaItem>? {
        val sourceId = sourceIdOf(path) ?: return null
        val stations = radio.listFor(sourceId)
        val range = radioPageRange(stations.size, page, pageSize, LibraryTree.PART_SIZE) ?: return emptyList()
        return stations.subList(range.first, range.last + 1).map { MediaItemFactory.radio(context, it) }
    }

    /** The browsable item of a `node/radio/...` id ([path] as in [children]), or null. */
    suspend fun item(path: List<String>): MediaItem? {
        val sourceId = sourceIdOf(path) ?: return null
        return groupItem(sourceId, radio.listFor(sourceId).size)
    }

    /** The playable item of a station id (`onGetItem` for `radio/<src>/<id>`), or null when unknown. */
    suspend fun stationItem(ref: MediaRef.RadioRef): MediaItem? =
        radio.find(ref.sourceId, ref.stationId)?.let { MediaItemFactory.radio(context, it) }

    /**
     * Node ids whose children changed (stations loaded or edited): the station list of the active source, plus the
     * Home tab when the group appears, disappears or changes its count, and the previous source's list after a
     * switch. Nothing is emitted for the state the collector starts with.
     */
    val changes: Flow<Collection<String>> = flow {
        var previous: RadioListState? = null
        radio.listState
            .map { it.copy(loaded = false) }
            .distinctUntilChanged()
            .collect { state ->
                val before = previous
                previous = state
                if (before != null) {
                    val ids = radioChangeIds(before.sourceId, before.stations.size, state.sourceId, state.stations.size)
                    if (before.stations != state.stations || ids.size > 1) emit(ids)
                }
            }
    }

    private fun groupItem(sourceId: String, count: Int): MediaItem = MediaItemFactory.browsable(
        mediaId = MediaIds.node(MediaIds.Nodes.RADIO, sourceId),
        title = context.getString(R.string.radio_title),
        subtitle = if (count > 0) context.resources.getQuantityString(R.plurals.radio_station_count, count, count) else null,
        artworkUri = ArtworkUris.resource(context, R.drawable.ic_auto_radio),
        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS,
        extras = Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        },
    )

    /** The source id of `radio/<src>`, or null for any other shape. */
    private fun sourceIdOf(path: List<String>): String? {
        if (path.size != 2 || path[0] != MediaIds.Nodes.RADIO) return null
        return path[1].takeIf { it.isNotEmpty() }
    }
}

/**
 * The rows of a list of [size] items for Media3 paging ([page], [pageSize]); `pageSize == Int.MAX_VALUE` (no paging)
 * gives at most [maxUnpaged] rows on page 0 and nothing after. Null when the page is empty or invalid.
 */
internal fun radioPageRange(size: Int, page: Int, pageSize: Int, maxUnpaged: Int): IntRange? {
    if (size <= 0 || page < 0 || pageSize <= 0) return null
    if (pageSize == Int.MAX_VALUE) {
        return if (page == 0) 0 until minOf(size, maxUnpaged) else null
    }
    val from = page.toLong() * pageSize
    if (from >= size) return null
    val to = minOf(size.toLong(), from + pageSize).toInt()
    return from.toInt() until to
}

/**
 * The Android Auto node ids to reload when the station list went from [beforeSourceId] / [beforeCount] stations to
 * [afterSourceId] / [afterCount]: the current list, the previous source's list after a switch, and the Home tab when
 * the "Radio" row changes (it appears, disappears or shows another count).
 */
internal fun radioChangeIds(beforeSourceId: String?, beforeCount: Int, afterSourceId: String?, afterCount: Int): List<String> =
    buildList {
        if (afterSourceId != null) add(MediaIds.node(MediaIds.Nodes.RADIO, afterSourceId))
        if (beforeSourceId != null && beforeSourceId != afterSourceId) add(MediaIds.node(MediaIds.Nodes.RADIO, beforeSourceId))
        if (beforeCount != afterCount || beforeSourceId != afterSourceId) add(MediaIds.node(MediaIds.Tabs.HOME))
    }
