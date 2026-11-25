@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.MediaIds
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.data.downloads.DownloadedSong
import com.raspify.player.data.downloads.DownloadsRepository
import com.raspify.player.data.downloads.OfflineAwareSource
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext

/**
 * The "Scaricati" group of the Android Auto Home tab, plugged into
 * [LibraryTree]: one list row right after "Mix casuale" and "Preferiti", shown only when the active source has
 * completed downloads, opening the browsable node `node/downloads/<src>` whose children are the albums of the
 * downloaded songs (grid, most recently downloaded first). Tapping an album opens the normal `album/<src>/<id>`
 * path, which works offline through [OfflineAwareSource].
 *
 * A list longer than [LibraryTree.PART_SIZE] albums sent without paging (Android Auto) is shown as rows that each
 * open one part of it (`node/downloads/<src>/part/<n>`, "Album 1–100").
 *
 * [changes] also brings the whole tree back when the active source starts or stops serving from its downloads.
 *
 * Contract: called on the main thread (the session's application thread); every suspend function is main-safe (lists
 * are derived on [Dispatchers.Default]) and never throws (failures become no rows, or an empty list that
 * [LibraryTree] shows as "Nessun brano scaricato").
 *
 * @param context for strings and icons (`R.drawable.ic_auto_download`).
 * @param downloads the downloaded songs.
 * @param sources the sources (the active one's offline state).
 */
class DownloadsNodes(
    private val context: Context,
    private val downloads: DownloadsRepository,
    private val sources: SourceManager,
) {

    /** Rows inserted in the Home tab right after the quick actions: "Scaricati" when [source] has downloads. */
    suspend fun homeItems(source: MusicSource): List<MediaItem> {
        if (source.id == LOCAL_SOURCE_ID) return emptyList()
        val albums = completedAlbums(source.id)
        return if (albums.isEmpty()) emptyList() else listOf(downloadsRow(source.id))
    }

    /**
     * Children of a `node/downloads/...` id. [path] is the decoded node path without the `node` prefix
     * (`path[0] == MediaIds.Nodes.DOWNLOADS`). `pageSize == Int.MAX_VALUE` means no paging (Android Auto): such a
     * list stays within `LibraryTree.PART_SIZE` rows. Null for an id this provider never produced.
     */
    suspend fun children(path: List<String>, page: Int, pageSize: Int): List<MediaItem>? {
        val target = DownloadsNodePath.parse(path) ?: return null
        val albums = completedAlbums(target.sourceId)
        return when (target) {
            is DownloadsNodePath.Albums -> {
                if (pageSize != Int.MAX_VALUE) return albums.pageOf(page, pageSize).map { MediaItemFactory.album(it) }
                if (page != 0) return emptyList()
                if (albums.size <= LibraryTree.PART_SIZE) return albums.map { MediaItemFactory.album(it) }
                downloadsPartRanges(albums.size, LibraryTree.PART_SIZE).indices.map { index ->
                    partRow(target.sourceId, index, albums.size)
                }
            }
            is DownloadsNodePath.Part -> {
                val range = downloadsPartRanges(albums.size, LibraryTree.PART_SIZE).getOrNull(target.index)
                    ?: return emptyList()
                albums.subList(range.first, range.last + 1)
                    .pageOf(page, pageSize)
                    .map { MediaItemFactory.album(it) }
            }
        }
    }

    /** The browsable item of a `node/downloads/...` id ([path] as in [children]), or null. */
    suspend fun item(path: List<String>): MediaItem? = when (val target = DownloadsNodePath.parse(path)) {
        null -> null
        is DownloadsNodePath.Albums -> downloadsRow(target.sourceId)
        is DownloadsNodePath.Part -> {
            val size = completedAlbums(target.sourceId).size
            if (target.index < downloadsPartRanges(size, LibraryTree.PART_SIZE).size) {
                partRow(target.sourceId, target.index, size)
            } else {
                null
            }
        }
    }

    /**
     * Node ids whose children changed, for the service to have Android Auto reload them:
     * - `node/downloads/<src>` when the active source's downloaded albums change, plus the Home tab when the
     *   "Scaricati" row appears or disappears (debounced: downloads complete in bursts), plus every tab while the
     *   source is serving from its downloads;
     * - every tab when the active source starts or stops serving from its downloads (a tab served from the downloads
     *   counts as loaded for [LibraryTree], so nothing else would bring the full tree back), and when the download
     *   index finishes its first load.
     *
     * Collecting it also supervises the active source's return online (see [OfflineAwareSource.offlineState]).
     */
    val changes: Flow<Collection<String>> = merge(servingChanges(), loadedChanges(), downloadChanges())

    /** Every tab when the active source's offline state flips. */
    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    private fun servingChanges(): Flow<Collection<String>> = sources.active
        .flatMapLatest { source -> (source as? OfflineAwareSource)?.offlineState ?: flowOf(false) }
        .distinctUntilChanged()
        .drop(1)
        .map { tabIds() }

    /** Every tab (and the "Scaricati" node) once, when the download index finishes loading after a cold start. */
    private fun loadedChanges(): Flow<Collection<String>> = flow {
        if (downloads.isLoaded.value) return@flow
        downloads.isLoaded.first { it }
        emit(tabIds() + MediaIds.node(MediaIds.Nodes.DOWNLOADS, sources.active.value.id))
    }

    /**
     * Re-announces the "Scaricati" row and node when completed downloads change. The debounce runs on the set of
     * completed keys, not on the whole map: while anything downloads, the repository publishes a new map about every
     * second (progress), which would restart the debounce forever and hold every update back until the batch ends.
     */
    @kotlin.OptIn(FlowPreview::class)
    private fun downloadChanges(): Flow<Collection<String>> = flow {
        var previous: DownloadsNodeSnapshot? = null
        val completedKeys = downloads.downloads
            .map(::completedDownloadKeys)
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
        combine(sources.active, completedKeys) { source, _ -> source }
            .debounce(CHANGE_DEBOUNCE_MS)
            .collect { source ->
                val albums = completedAlbums(source.id, wait = false)
                val current = DownloadsNodeSnapshot(source.id, albums.map { it.id })
                val ids = downloadsNodeChanges(previous, current).toMutableList()
                previous = current
                if (ids.isEmpty()) return@collect
                val serving = (source as? OfflineAwareSource)?.servingFromDownloads?.value == true
                if (serving) ids += tabIds().filter { it !in ids }
                emit(ids)
            }
    }

    private fun tabIds(): List<String> = LibraryTree.TABS.map { MediaIds.node(it) }

    /** The completed albums of [sourceId] (after the index loaded, unless [wait] is false); empty on any failure. */
    private suspend fun completedAlbums(sourceId: String, wait: Boolean = true): List<Album> = try {
        if (wait) downloads.awaitLoaded()
        withContext(Dispatchers.Default) { downloads.completedAlbums(sourceId) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "Downloaded albums of $sourceId unavailable", error)
        emptyList()
    }

    /** "Scaricati": a list row whose children are shown as a grid. */
    private fun downloadsRow(sourceId: String): MediaItem = MediaItemFactory.browsable(
        mediaId = MediaIds.node(MediaIds.Nodes.DOWNLOADS, sourceId),
        title = context.getString(R.string.offline_downloads_title),
        subtitle = context.getString(R.string.offline_downloads_subtitle),
        artworkUri = ArtworkUris.resource(context, R.drawable.ic_auto_download),
        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
        extras = listRowWithGridChildren(),
    )

    /** "Album 1–100": a row opening part [index] of a list of [size] albums. */
    private fun partRow(sourceId: String, index: Int, size: Int): MediaItem {
        val range = downloadsPartRanges(size, LibraryTree.PART_SIZE)[index]
        return MediaItemFactory.browsable(
            mediaId = MediaIds.node(MediaIds.Nodes.DOWNLOADS, sourceId, DownloadsNodePath.PART, index.toString()),
            title = context.getString(R.string.playback_part_albums, range.first + 1, range.last + 1),
            artworkUri = ArtworkUris.resource(context, R.drawable.ic_auto_album),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
            extras = listRowWithGridChildren(),
        )
    }

    private fun listRowWithGridChildren(): Bundle = Bundle().apply {
        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, albumStyleFor(sources.settingsState.value?.autoAlbumViewMode))
        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
    }

    private fun <T> List<T>.pageOf(page: Int, pageSize: Int): List<T> {
        if (page < 0 || pageSize <= 0) return emptyList()
        val from = page.toLong() * pageSize
        if (from >= size) return emptyList()
        return subList(from.toInt(), minOf(size.toLong(), from + pageSize).toInt())
    }

    private companion object {
        const val TAG = "DownloadsNodes"

        /** Downloads complete in bursts: one reload for a burst. */
        const val CHANGE_DEBOUNCE_MS = 1_500L
    }
}

/** A `node/downloads/...` path this provider understands. */
internal sealed interface DownloadsNodePath {
    /** The source whose downloads the node shows. */
    val sourceId: String

    /** `node/downloads/<src>`: every downloaded album. */
    data class Albums(override val sourceId: String) : DownloadsNodePath

    /** `node/downloads/<src>/part/<index>`: one part of a long list. */
    data class Part(override val sourceId: String, val index: Int) : DownloadsNodePath

    companion object {
        /** Segment before the part index. */
        const val PART = "part"

        /** [path] as `LibraryTree` passes it (`path[0] == "downloads"`), or null when it is not one of ours. */
        fun parse(path: List<String>): DownloadsNodePath? {
            if (path.firstOrNull() != MediaIds.Nodes.DOWNLOADS) return null
            val sourceId = path.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                path.size == 2 -> Albums(sourceId)
                path.size == 4 && path[2] == PART -> path[3].toIntOrNull()?.takeIf { it >= 0 }?.let { Part(sourceId, it) }
                else -> null
            }
        }
    }
}

/** What the "Scaricati" node of the active source showed last: its album ids, in order. */
internal data class DownloadsNodeSnapshot(val sourceId: String, val albumIds: List<String>)

/**
 * The node ids to reload when the active source's downloaded albums went from [previous] to [current]: nothing for
 * the first snapshot or after a source switch (the service reloads every tab then), the Home tab when the
 * "Scaricati" row appears or disappears, the source's `node/downloads/<src>` when its albums changed.
 */
internal fun downloadsNodeChanges(previous: DownloadsNodeSnapshot?, current: DownloadsNodeSnapshot): List<String> {
    if (previous == null || previous.sourceId != current.sourceId) return emptyList()
    val ids = ArrayList<String>(2)
    if (previous.albumIds.isEmpty() != current.albumIds.isEmpty()) ids += MediaIds.node(MediaIds.Tabs.HOME)
    if (previous.albumIds != current.albumIds) ids += MediaIds.node(MediaIds.Nodes.DOWNLOADS, current.sourceId)
    return ids
}

/** The parts of a list of [size] albums ([partSize] each, at most [partSize] parts). */
internal fun downloadsPartRanges(size: Int, partSize: Int): List<IntRange> {
    if (size <= 0 || partSize <= 0) return emptyList()
    val reachable = minOf(size.toLong(), partSize.toLong() * partSize).toInt()
    return (0 until reachable step partSize).map { start -> start until minOf(reachable, start + partSize) }
}

/**
 * The keys of the COMPLETED downloads in [downloads]: what the "Scaricati" node depends on. Progress ticks of songs
 * still downloading leave it unchanged, so it is what [DownloadsNodes] debounces.
 */
internal fun completedDownloadKeys(downloads: Map<String, DownloadedSong>): Set<String> =
    downloads.filterValues { it.state == DownloadState.COMPLETED }.keys
