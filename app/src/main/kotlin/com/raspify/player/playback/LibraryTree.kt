@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.ContextType
import com.raspify.player.core.MediaIds
import com.raspify.player.core.MediaRef
import com.raspify.player.core.PlayContext
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.SearchResult
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.downloads.OfflineAwareSource
import com.raspify.player.data.prefs.LibraryViewMode
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The Android Auto (and any MediaBrowser) browse tree, built on the active [MusicSource]:
 *
 * ```
 * root
 *  ├─ Home       "Mix casuale", "Preferiti", then album sections (recently added / played, most played)
 *  ├─ Album      every album, alphabetical, paged, grid
 *  ├─ Artisti    every artist (list) -> "Riproduci casuale" + albums (grid)
 *  └─ Playlist   every playlist (list) -> "Riproduci casuale" + songs
 * ```
 *
 * Songs inside a container carry a [PlayContext], so tapping one queues the whole container from that song.
 * Nothing here throws: failures and empty lists become a single informational (Italian) placeholder item.
 * Must be used from the main thread (the session's application thread); source calls are main-safe.
 *
 * Android Auto asks for whole lists without paging, and Media3 silently drops whatever does not fit in 256 KB (about
 * 250 rows). So a list longer than [PART_SIZE] rows is shown as rows that each open one part of it: "Abba – Bob
 * Marley" (Album 1–100), "Brani 101–200". Tapping a song inside a part still queues its whole album or playlist.
 *
 * Extra Home groups come from providers ([downloadsNodes]: "Scaricati", [radioNodes]: "Radio"): their rows are inserted
 * right after the quick actions, and every `node/downloads/...` or `node/radio/...` id is handed to its provider
 * (see [MediaIds.Nodes]). A provider that fails only loses its own rows.
 */
class LibraryTree(
    private val context: Context,
    private val sources: SourceManager,
    private val downloadsNodes: DownloadsNodes,
    private val radioNodes: RadioNodes,
) {
    /**
     * Content style for album lists in Android Auto: the cover grid, or list rows when the user picked
     * "Album in elenco su Android Auto" (`AppSettings.autoAlbumViewMode`).
     */
    fun albumStyle(): Int = albumStyleFor(sources.settingsState.value?.autoAlbumViewMode)

    /** Max root children the connected browser accepts (Android Auto sends it with the root hints). */
    private var rootChildrenLimit = TABS.size

    private val searchCache = object : LinkedHashMap<String, CachedSearch>(SEARCH_CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearch>?): Boolean =
            size > SEARCH_CACHE_SIZE
    }

    private class CachedSearch(val result: Result<SearchResult>, val createdAt: Long)

    /** Every album of one source in tab order, kept a while so the parts of the Album tab line up with each other. */
    private var albumSnapshot: AlbumSnapshot? = null

    private class AlbumSnapshot(
        val sourceId: String,
        val offline: Boolean,
        val createdAt: Long,
        val albums: List<Album>,
    )

    private val failed = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Ids of the tabs (and tab parts) whose last load failed, so the browser shows an error row ("Server non
     * raggiungibile"). Android Auto keeps showing that row until told the node changed: [PlaybackService] watches
     * this set to have them reloaded once the source answers again. A successful load removes the id.
     */
    val failedNodes: StateFlow<Set<String>> = failed.asStateFlow()

    /** Answers `onGetLibraryRoot` without any I/O (the legacy browser binder thread waits on it). */
    fun root(params: LibraryParams?): LibraryResult<MediaItem> {
        val limit = params?.extras?.getInt(MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT, 0) ?: 0
        rootChildrenLimit = if (limit > 0) limit else TABS.size

        val rootExtras = Bundle().apply {
            putBoolean(EXTRA_SEARCH_SUPPORTED, true)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, albumStyle())
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        }
        val resultParams = LibraryParams.Builder().setExtras(rootExtras).build()
        return LibraryResult.ofItem(rootItem(), resultParams)
    }

    /** Answers `onGetChildren`. `pageSize == Int.MAX_VALUE` is a browser without paging (Android Auto). */
    suspend fun children(parentId: String, page: Int, pageSize: Int): LibraryResult<ImmutableList<MediaItem>> {
        val ref = MediaIds.parse(parentId) ?: return LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        val outcome = attempt {
            when (ref) {
                MediaRef.Root -> tabs().take(rootChildrenLimit).slicePage(page, pageSize)
                is MediaRef.Node -> nodeChildren(ref.path, page, pageSize)
                    ?: return LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                is MediaRef.AlbumRef -> albumChildren(ref, page, pageSize)
                is MediaRef.ArtistRef -> artistChildren(ref, page, pageSize)
                is MediaRef.PlaylistRef -> playlistChildren(ref, page, pageSize)
                is MediaRef.SongRef, is MediaRef.Action, is MediaRef.RadioRef ->
                    return LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
        }
        if (page == 0 && isTabNode(ref)) {
            val failedNow = outcome.isFailure
            failed.update { if (failedNow) it + parentId else it - parentId }
        }
        val items = outcome.getOrElse { error ->
            Log.w(TAG, "Browsing $parentId failed", error)
            if (page == 0) listOf(failureItem(error)) else emptyList()
        }
        val result = if (items.isEmpty() && page == 0) listOf(emptyItem(ref)) else items
        return LibraryResult.ofItemList(result, null)
    }

    /** Answers `onGetItem` for any id of this tree. */
    suspend fun item(mediaId: String): LibraryResult<MediaItem> {
        val ref = MediaIds.parse(mediaId) ?: return LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        return attempt {
            when (ref) {
                MediaRef.Root -> rootItem()
                is MediaRef.Node -> nodeItem(ref.path, mediaId)
                is MediaRef.AlbumRef ->
                    MediaItemFactory.album(sources.require(ref.sourceId).getAlbum(ref.albumId).album)
                is MediaRef.ArtistRef ->
                    MediaItemFactory.artist(sources.require(ref.sourceId).getArtist(ref.artistId).artist)
                is MediaRef.PlaylistRef ->
                    MediaItemFactory.playlist(sources.require(ref.sourceId).getPlaylist(ref.playlistId).playlist)
                is MediaRef.SongRef -> sources.require(ref.sourceId).getSong(ref.songId)
                    ?.let { MediaItemFactory.song(it, ref.context, artworkSize = ArtworkUris.SIZE_THUMB) }
                is MediaRef.Action -> actionItem(ref)
                is MediaRef.RadioRef -> radioNodes.stationItem(ref)
            }
        }.fold(
            onSuccess = { item ->
                if (item != null) {
                    LibraryResult.ofItem(item, null)
                } else {
                    LibraryResult.ofError<MediaItem>(SessionError.ERROR_BAD_VALUE)
                }
            },
            onFailure = { error ->
                Log.w(TAG, "Loading item $mediaId failed", error)
                LibraryResult.ofError<MediaItem>(describeFailure(context, error).toSessionError())
            },
        )
    }

    /** Runs a search on the active source (cached briefly) and returns how many result items it produced. */
    suspend fun search(query: String): Int {
        val result = cachedSearch(query)
        return result.getOrNull()?.let { it.songs.size + it.albums.size + it.artists.size }?.takeIf { it > 0 } ?: 1
    }

    /** Answers `onGetSearchResult`: songs first (playing one queues all song results), then albums and artists. */
    suspend fun searchResult(query: String, page: Int, pageSize: Int): LibraryResult<ImmutableList<MediaItem>> {
        val items = cachedSearch(query).fold(
            onSuccess = { result ->
                val songsTitle = context.getString(R.string.playback_group_songs)
                val albumsTitle = context.getString(R.string.playback_group_albums)
                val artistsTitle = context.getString(R.string.playback_group_artists)
                val searchContext = PlayContext(ContextType.SEARCH, query.trim())
                buildList {
                    result.songs.forEach { song ->
                        add(
                            MediaItemFactory.song(song, searchContext, artworkSize = ArtworkUris.SIZE_THUMB)
                                .withExtras { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, songsTitle) },
                        )
                    }
                    result.albums.forEach { album ->
                        add(
                            MediaItemFactory.album(album).withExtras {
                                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, albumsTitle)
                                putInt(
                                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM,
                                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                                )
                            },
                        )
                    }
                    result.artists.forEach { artist ->
                        add(
                            MediaItemFactory.artist(artist).withExtras {
                                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, artistsTitle)
                                putInt(
                                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM,
                                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                                )
                            },
                        )
                    }
                }.slicePage(page, pageSize)
            },
            onFailure = { error -> if (page == 0) listOf(failureItem(error)) else emptyList() },
        )
        val result = if (items.isEmpty() && page == 0) {
            listOf(infoItem(context.getString(R.string.playback_search_empty, query.trim()), null))
        } else {
            items
        }
        return LibraryResult.ofItemList(result, null)
    }

    /** Forgets failed loads that nobody is looking at any more (see [failedNodes]). */
    fun forgetFailures(ids: Collection<String>) {
        val forgotten = ids.toSet()
        failed.update { it - forgotten }
    }

    /** Drops cached data; call when the active source changes. */
    fun invalidate() {
        searchCache.clear()
        albumSnapshot = null
        failed.value = emptySet()
    }

    // ---------------------------------------------------------------------------------------------------------
    // Tree levels

    private fun rootItem(): MediaItem = MediaItemFactory.browsable(
        mediaId = MediaIds.ROOT,
        title = context.getString(R.string.app_name),
    )

    private fun tabs(): List<MediaItem> = listOf(
        tab(MediaIds.Tabs.HOME, R.string.playback_tab_home, R.drawable.ic_auto_home, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED) {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, albumStyle())
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        },
        tab(MediaIds.Tabs.ALBUMS, R.string.playback_tab_albums, R.drawable.ic_auto_album, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS) {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, albumStyle())
        },
        tab(MediaIds.Tabs.ARTISTS, R.string.playback_tab_artists, R.drawable.ic_auto_artist, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS) {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        },
        tab(MediaIds.Tabs.PLAYLISTS, R.string.playback_tab_playlists, R.drawable.ic_auto_playlist, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS) {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        },
    )

    private fun tab(
        name: String,
        @StringRes title: Int,
        @DrawableRes icon: Int,
        mediaType: Int,
        childStyles: Bundle.() -> Unit,
    ): MediaItem = MediaItemFactory.browsable(
        mediaId = MediaIds.node(name),
        title = context.getString(title),
        artworkUri = ArtworkUris.resource(context, icon),
        mediaType = mediaType,
        extras = Bundle().apply(childStyles),
    )

    /** Children of a `node/...` id, or null for an id this tree never produces. */
    private suspend fun nodeChildren(path: List<String>, page: Int, pageSize: Int): List<MediaItem>? {
        when (path.firstOrNull()) {
            MediaIds.Nodes.DOWNLOADS -> return downloadsNodes.children(path, page, pageSize)
            MediaIds.Nodes.RADIO -> return radioNodes.children(path, page, pageSize)
        }
        if (path.size == 1) {
            return when (path[0]) {
                MediaIds.Tabs.HOME -> home().slicePage(page, pageSize)
                MediaIds.Tabs.ALBUMS -> albumsTab(page, pageSize)
                MediaIds.Tabs.ARTISTS -> artistsTab(page, pageSize)
                MediaIds.Tabs.PLAYLISTS -> playlistsTab(page, pageSize)
                else -> null
            }
        }
        val part = parsePart(path) ?: return null
        return partChildren(part).slicePage(page, pageSize)
    }

    /** The browsable item of a `node/...` id: a tab, or a part of a long list (found among its parent's rows). */
    private suspend fun nodeItem(path: List<String>, mediaId: String): MediaItem? {
        when (path.firstOrNull()) {
            MediaIds.Nodes.DOWNLOADS -> return downloadsNodes.item(path)
            MediaIds.Nodes.RADIO -> return radioNodes.item(path)
        }
        if (path.size == 1) return tabs().firstOrNull { it.mediaId == mediaId }
        val parentRows = when (val part = parsePart(path) ?: return null) {
            is TabPart -> nodeChildren(listOf(part.tab), 0, Int.MAX_VALUE)
            is ContainerPart -> when (part.kind) {
                KIND_ALBUM -> albumChildren(MediaRef.AlbumRef(part.sourceId, part.containerId), 0, Int.MAX_VALUE)
                KIND_ARTIST -> artistChildren(MediaRef.ArtistRef(part.sourceId, part.containerId), 0, Int.MAX_VALUE)
                else -> playlistChildren(MediaRef.PlaylistRef(part.sourceId, part.containerId), 0, Int.MAX_VALUE)
            }
        }
        return parentRows?.firstOrNull { it.mediaId == mediaId }
    }

    /** Quick actions, the providers' groups ("Scaricati", "Radio"), then up to three album sections with group titles. */
    private suspend fun home(): List<MediaItem> {
        val source = sources.activeSource()
        val capabilities = source.capabilities
        val sections = HOME_SECTIONS.filter { it.type in capabilities.albumListTypes }
        val (results, providerRows) = coroutineScope {
            val providers = async { providerHomeItems(source) }
            val lists = sections.map { section ->
                async { attempt { source.getAlbumList(section.type, HOME_SECTION_SIZE, 0) } }
            }
            lists.awaitAll() to providers.await()
        }
        // Server offline (or no permission): a placeholder is more useful than actions that cannot play.
        if (results.isNotEmpty() && results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
        // Nothing configured and no music on the device: an empty list becomes the "set up Raspify" placeholder,
        // unless a provider still has something to offer (the user's own radio stations need no music source).
        if (results.isNotEmpty() && results.all { it.getOrNull().isNullOrEmpty() } && providerRows.isEmpty() &&
            noSourceConfigured()
        ) {
            return emptyList()
        }

        return buildList {
            add(
                actionItem(
                    MediaRef.Action(source.id, MediaIds.Actions.SHUFFLE_ALL, null),
                    subtitle = source.name,
                ),
            )
            if (capabilities.starring) add(actionItem(MediaRef.Action(source.id, MediaIds.Actions.PLAY_STARRED, null)))
            addAll(providerRows)

            val seen = HashSet<String>()
            sections.zip(results).forEach { (section, result) ->
                val groupTitle = context.getString(section.title)
                result.getOrNull().orEmpty().forEach { album ->
                    val item = MediaItemFactory.album(album)
                    // Android Auto lists should not repeat an id; keep the first section an album appears in.
                    if (seen.add(item.mediaId)) {
                        add(item.withExtras { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle) })
                    }
                }
            }
        }
    }

    /** The Home rows of the providers, "Scaricati" first; a provider that fails adds nothing. */
    private suspend fun providerHomeItems(source: MusicSource): List<MediaItem> {
        val downloads = attempt { downloadsNodes.homeItems(source) }.getOrElse { error ->
            Log.w(TAG, "Downloads home rows failed", error)
            emptyList()
        }
        val radio = attempt { radioNodes.homeItems(source) }.getOrElse { error ->
            Log.w(TAG, "Radio home rows failed", error)
            emptyList()
        }
        return downloads + radio
    }

    /** Albums alphabetically: paged on the source itself, or for Android Auto every album, in parts when needed. */
    private suspend fun albumsTab(page: Int, pageSize: Int): List<MediaItem> {
        val source = sources.activeSource()
        val type = albumOrder(source) ?: return emptyList()
        if (pageSize == Int.MAX_VALUE) {
            if (page > 0) return emptyList()
            return rowsOrParts(allAlbums(source), MediaIds.node(MediaIds.Tabs.ALBUMS, source.id), ALBUM_PARTS, { it.name }) {
                MediaItemFactory.album(it)
            }
        }
        val offset = page.toLong() * pageSize
        if (page < 0 || pageSize <= 0 || offset > Int.MAX_VALUE) return emptyList()
        return source.getAlbumList(type, pageSize.coerceAtMost(MAX_SOURCE_PAGE), offset.toInt())
            .take(pageSize)
            .map { MediaItemFactory.album(it) }
    }

    private suspend fun artistsTab(page: Int, pageSize: Int): List<MediaItem> {
        val source = sources.activeSource()
        val artists = source.getArtists()
        if (pageSize != Int.MAX_VALUE) return artists.slicePage(page, pageSize).map { MediaItemFactory.artist(it) }
        if (page > 0) return emptyList()
        return rowsOrParts(artists, MediaIds.node(MediaIds.Tabs.ARTISTS, source.id), ARTIST_PARTS, { it.name }) {
            MediaItemFactory.artist(it)
        }
    }

    private suspend fun playlistsTab(page: Int, pageSize: Int): List<MediaItem> {
        val source = sources.activeSource()
        if (!source.capabilities.playlists) return emptyList()
        val playlists = source.getPlaylists()
        if (pageSize != Int.MAX_VALUE) return playlists.slicePage(page, pageSize).map { MediaItemFactory.playlist(it) }
        if (page > 0) return emptyList()
        return rowsOrParts(playlists, MediaIds.node(MediaIds.Tabs.PLAYLISTS, source.id), PLAYLIST_PARTS, { it.name }) {
            MediaItemFactory.playlist(it)
        }
    }

    private suspend fun albumChildren(ref: MediaRef.AlbumRef, page: Int, pageSize: Int): List<MediaItem> {
        val detail = sources.require(ref.sourceId).getAlbum(ref.albumId)
        if (detail.songs.isEmpty()) return emptyList()
        val playContext = PlayContext(ContextType.ALBUM, ref.albumId)
        val shuffle = shuffleItem(ref.sourceId, playContext, detail.album.name)
        val partsId = MediaIds.node(PART_NODE, KIND_ALBUM, ref.sourceId, ref.albumId)
        return containerRows(shuffle, detail.songs, page, pageSize, partsId, SONG_PARTS, { it.title }) {
            MediaItemFactory.song(it, playContext, artworkSize = ArtworkUris.SIZE_THUMB)
        }
    }

    private suspend fun artistChildren(ref: MediaRef.ArtistRef, page: Int, pageSize: Int): List<MediaItem> {
        val detail = sources.require(ref.sourceId).getArtist(ref.artistId)
        if (detail.albums.isEmpty()) return emptyList()
        val playContext = PlayContext(ContextType.ARTIST, ref.artistId)
        val shuffle = shuffleItem(ref.sourceId, playContext, detail.artist.name)
        val partsId = MediaIds.node(PART_NODE, KIND_ARTIST, ref.sourceId, ref.artistId)
        return containerRows(shuffle, detail.albums, page, pageSize, partsId, ARTIST_ALBUM_PARTS, { it.name }) {
            MediaItemFactory.album(it)
        }
    }

    private suspend fun playlistChildren(ref: MediaRef.PlaylistRef, page: Int, pageSize: Int): List<MediaItem> {
        val detail = sources.require(ref.sourceId).getPlaylist(ref.playlistId)
        if (detail.songs.isEmpty()) return emptyList()
        val playContext = PlayContext(ContextType.PLAYLIST, ref.playlistId)
        val shuffle = shuffleItem(ref.sourceId, playContext, detail.playlist.name)
        val partsId = MediaIds.node(PART_NODE, KIND_PLAYLIST, ref.sourceId, ref.playlistId)
        return containerRows(shuffle, detail.songs, page, pageSize, partsId, SONG_PARTS, { it.title }) {
            MediaItemFactory.song(it, playContext, artworkSize = ArtworkUris.SIZE_THUMB)
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Long lists, in parts (see the class docs)

    /** A part of a tab (`node/<tab>/<src>/<start>`) or of a container (`node/part/<kind>/<src>/<id>/<start>`). */
    private sealed interface Part

    private data class TabPart(val tab: String, val sourceId: String, val start: Int) : Part

    private data class ContainerPart(val kind: String, val sourceId: String, val containerId: String, val start: Int) :
        Part

    private fun parsePart(path: List<String>): Part? {
        val start = path.lastOrNull()?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
        return when {
            path.size == 3 && path[0] in PARTED_TABS -> TabPart(path[0], path[1], start)
            path.size == 5 && path[0] == PART_NODE && path[1] in CONTAINER_KINDS ->
                ContainerPart(path[1], path[2], path[3], start)
            else -> null
        }
    }

    private suspend fun partChildren(part: Part): List<MediaItem> = when (part) {
        is TabPart -> {
            val source = sources.require(part.sourceId)
            when (part.tab) {
                MediaIds.Tabs.ALBUMS -> allAlbums(source).partAt(part.start).map { MediaItemFactory.album(it) }
                MediaIds.Tabs.ARTISTS -> source.getArtists().partAt(part.start).map { MediaItemFactory.artist(it) }
                else -> source.getPlaylists().partAt(part.start).map { MediaItemFactory.playlist(it) }
            }
        }
        is ContainerPart -> {
            val source = sources.require(part.sourceId)
            when (part.kind) {
                KIND_ALBUM -> {
                    val playContext = PlayContext(ContextType.ALBUM, part.containerId)
                    source.getAlbum(part.containerId).songs.partAt(part.start)
                        .map { MediaItemFactory.song(it, playContext, artworkSize = ArtworkUris.SIZE_THUMB) }
                }
                KIND_ARTIST -> source.getArtist(part.containerId).albums.partAt(part.start)
                    .map { MediaItemFactory.album(it) }
                else -> {
                    val playContext = PlayContext(ContextType.PLAYLIST, part.containerId)
                    source.getPlaylist(part.containerId).songs.partAt(part.start)
                        .map { MediaItemFactory.song(it, playContext, artworkSize = ArtworkUris.SIZE_THUMB) }
                }
            }
        }
    }

    /**
     * Every row of [items] when they fit in one Android Auto list, otherwise one row per part of [PART_SIZE] items
     * (ids `<partsId>/<start>`).
     */
    private fun <T> rowsOrParts(
        items: List<T>,
        partsId: String,
        style: PartStyle,
        nameOf: (T) -> String,
        toRow: (T) -> MediaItem,
    ): List<MediaItem> {
        if (items.size <= PART_SIZE) return items.map(toRow)
        return partRanges(items.size.coerceAtMost(MAX_PARTED_ITEMS), PART_SIZE).map { range ->
            partRow("$partsId/${range.first}", nameOf(items[range.first]), nameOf(items[range.last]), range, style)
        }
    }

    /** A container's rows: [head] ("Riproduci casuale"), then [items], or the parts of [items] when they do not fit. */
    private fun <T> containerRows(
        head: MediaItem,
        items: List<T>,
        page: Int,
        pageSize: Int,
        partsId: String,
        style: PartStyle,
        nameOf: (T) -> String,
        toRow: (T) -> MediaItem,
    ): List<MediaItem> {
        if (pageSize != Int.MAX_VALUE || items.size <= PART_SIZE) {
            return (listOf(head) + items.map(toRow)).slicePage(page, pageSize)
        }
        if (page > 0) return emptyList()
        return listOf(head) + rowsOrParts(items, partsId, style, nameOf, toRow)
    }

    /** One row opening the items [range] of a long list, titled with its first and last names and its positions. */
    private fun partRow(mediaId: String, firstName: String, lastName: String, range: IntRange, style: PartStyle): MediaItem {
        val names = context.getString(R.string.playback_part_names, firstName, lastName)
        val positions = context.getString(style.positions, range.first + 1, range.last + 1)
        return MediaItemFactory.browsable(
            mediaId = mediaId,
            title = if (style.numberedTitle) positions else names,
            subtitle = if (style.numberedTitle) names else positions,
            artworkUri = ArtworkUris.resource(context, style.icon),
            mediaType = style.mediaType,
            extras = Bundle().apply {
                // A row even inside a grid tab; its own items keep the look of the list they come from.
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                putInt(
                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                    if (style.gridChildren) {
                        albumStyle()
                    } else {
                        MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
                    },
                )
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            },
        )
    }

    /** The source's albums in tab order, up to [MAX_PARTED_ITEMS] (fetched page by page, then kept a few minutes). */
    private suspend fun allAlbums(source: MusicSource): List<Album> {
        // Keyed by the offline state too: the downloads-only list must not outlive a recovery (and vice versa).
        val offline = (source as? OfflineAwareSource)?.servingFromDownloads?.value == true
        albumSnapshot?.let { snapshot ->
            val fresh = SystemClock.elapsedRealtime() - snapshot.createdAt < ALBUM_SNAPSHOT_TTL_MS
            if (snapshot.sourceId == source.id && snapshot.offline == offline && fresh) return snapshot.albums
        }
        val type = albumOrder(source) ?: return emptyList()
        val albums = ArrayList<Album>()
        while (albums.size < MAX_PARTED_ITEMS) {
            val page = source.getAlbumList(type, MAX_SOURCE_PAGE, albums.size)
            albums += page
            // A random list has no pages to walk through.
            if (page.size < MAX_SOURCE_PAGE || type == AlbumListType.RANDOM) break
        }
        val result = if (albums.size > MAX_PARTED_ITEMS) albums.subList(0, MAX_PARTED_ITEMS).toList() else albums
        albumSnapshot = AlbumSnapshot(source.id, offline, SystemClock.elapsedRealtime(), result)
        return result
    }

    private fun albumOrder(source: MusicSource): AlbumListType? {
        val types = source.capabilities.albumListTypes
        return ALBUM_ORDER_PREFERENCE.firstOrNull { it in types } ?: types.firstOrNull()
    }

    private fun <T> List<T>.partAt(start: Int): List<T> =
        if (start >= size) emptyList() else subList(start, minOf(size, start + PART_SIZE))

    // ---------------------------------------------------------------------------------------------------------
    // Item helpers

    private fun shuffleItem(sourceId: String, playContext: PlayContext, subtitle: String): MediaItem = actionItem(
        MediaRef.Action(sourceId, MediaIds.Actions.SHUFFLE_CONTEXT, MediaIds.contextArg(playContext)),
        subtitle = subtitle,
    )

    /** A playable pseudo-item (shuffle all, starred, shuffle/play a container), always shown as a list row. */
    private fun actionItem(action: MediaRef.Action, subtitle: String? = null): MediaItem {
        val (title, icon) = when (action.name) {
            MediaIds.Actions.SHUFFLE_ALL -> R.string.playback_action_shuffle_all to R.drawable.ic_auto_shuffle
            MediaIds.Actions.PLAY_STARRED -> R.string.playback_action_starred to R.drawable.ic_auto_favorite
            MediaIds.Actions.SHUFFLE_CONTEXT -> R.string.playback_action_shuffle to R.drawable.ic_auto_shuffle
            else -> R.string.playback_action_play to R.drawable.ic_auto_play
        }
        val defaultSubtitle = if (action.name == MediaIds.Actions.PLAY_STARRED) {
            context.getString(R.string.playback_action_starred_subtitle)
        } else {
            null
        }
        return MediaItemFactory.browsable(
            mediaId = MediaIds.action(action.sourceId, action.name, action.arg),
            title = context.getString(title),
            subtitle = subtitle ?: defaultSubtitle,
            artworkUri = ArtworkUris.resource(context, icon),
            mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
            extras = Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            },
            playable = true,
        )
    }

    /** A row that is neither playable nor browsable: tells the driver what is going on. */
    private fun infoItem(title: String, subtitle: String?): MediaItem {
        val base = MediaItemFactory.browsable(
            mediaId = MediaIds.node(INFO_NODE),
            title = title,
            subtitle = subtitle,
            extras = Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            },
        )
        return base.buildUpon()
            .setMediaMetadata(base.mediaMetadata.buildUpon().setIsBrowsable(false).setIsPlayable(false).build())
            .build()
    }

    private fun failureItem(error: Throwable): MediaItem {
        val text = describeFailure(context, error)
        return infoItem(text.title, text.detail)
    }

    private suspend fun emptyItem(parent: MediaRef): MediaItem {
        val path = (parent as? MediaRef.Node)?.path
        // An empty music tab with only the on-device library configured: the user has not set anything up yet.
        val tab = path?.singleOrNull()
        if (tab != null && tab != MediaIds.Tabs.PLAYLISTS && noSourceConfigured()) {
            return infoItem(context.getString(R.string.playback_error_no_source), null)
        }
        // What the list holds: the tab, or the kind of container a part belongs to.
        val list = if (path?.firstOrNull() == PART_NODE) path.getOrNull(1) else path?.firstOrNull()
        val title = when {
            list == MediaIds.Nodes.RADIO -> R.string.playback_empty_stations
            list == MediaIds.Nodes.DOWNLOADS -> R.string.playback_empty_downloads
            list == MediaIds.Tabs.ARTISTS -> R.string.playback_empty_artists
            list == MediaIds.Tabs.PLAYLISTS -> R.string.playback_empty_playlists
            list == KIND_ALBUM || list == KIND_PLAYLIST -> R.string.playback_empty_songs
            list != null || parent is MediaRef.ArtistRef -> R.string.playback_empty_albums
            else -> R.string.playback_empty_songs
        }
        return infoItem(context.getString(title), context.getString(R.string.playback_empty_hint))
    }

    /** True when only the on-device library exists and it is the active (empty) source. */
    private suspend fun noSourceConfigured(): Boolean = attempt {
        sources.awaitReady().servers.isEmpty() && sources.activeSource().kind == SourceKind.LOCAL
    }.getOrDefault(false)

    private suspend fun cachedSearch(query: String): Result<SearchResult> {
        val source = attempt { sources.activeSource() }.getOrElse { return Result.failure(it) }
        val trimmed = query.trim()
        val key = source.id + '\n' + trimmed
        val now = SystemClock.elapsedRealtime()
        searchCache[key]?.let { cached ->
            // A failure is kept only for the search -> results round trip: retrying after reconnecting must work.
            val ttl = if (cached.result.isSuccess) SEARCH_CACHE_TTL_MS else FAILED_SEARCH_CACHE_TTL_MS
            if (now - cached.createdAt < ttl) return cached.result
        }
        val result = if (trimmed.isEmpty()) {
            Result.success(SearchResult())
        } else {
            attempt { source.search(trimmed, MediaResolver.SEARCH_LIMIT) }
        }
        searchCache[key] = CachedSearch(result, now)
        return result
    }

    private fun isTabNode(ref: MediaRef): Boolean = ref is MediaRef.Node && ref.path.firstOrNull() in TABS

    private fun MediaItem.withExtras(block: Bundle.() -> Unit): MediaItem {
        val extras = Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply(block)
        return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    /** Slice for Media3 paging; `pageSize == Int.MAX_VALUE` means "everything" (legacy browsers without paging). */
    private fun <T> List<T>.slicePage(page: Int, pageSize: Int): List<T> {
        if (page < 0 || pageSize <= 0) return emptyList()
        val from = page.toLong() * pageSize
        if (from >= size) return emptyList()
        val to = minOf(size.toLong(), from + pageSize).toInt()
        return subList(from.toInt(), to)
    }

    private class HomeSection(val type: AlbumListType, val title: Int)

    /** How the rows opening the parts of one kind of list look. */
    private class PartStyle(
        /** "Album %1$d–%2$d": the positions of the part's first and last items. */
        @param:StringRes val positions: Int,
        @param:DrawableRes val icon: Int,
        val mediaType: Int,
        val gridChildren: Boolean,
        /** Positions as the title ("Brani 1–100"), for lists not sorted by name; otherwise the first and last names. */
        val numberedTitle: Boolean,
    )

    companion object {
        private const val TAG = "LibraryTree"

        /** Root children, in tab order. */
        val TABS: List<String> = listOf(
            MediaIds.Tabs.HOME,
            MediaIds.Tabs.ALBUMS,
            MediaIds.Tabs.ARTISTS,
            MediaIds.Tabs.PLAYLISTS,
        )

        /** Root hint key understood by Android Auto (Media3 also sets it from the available commands). */
        private const val EXTRA_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"

        private const val INFO_NODE = "info"
        private const val HOME_SECTION_SIZE = 10

        /**
         * Most rows in one list sent without paging. Media3 cuts such a list at 256 KB and a row takes about 1 KB
         * (more with long titles), so 100 leaves ample room; longer lists are split into parts.
         */
        const val PART_SIZE = 100

        /** Items reachable through parts: [PART_SIZE] parts of [PART_SIZE] items. */
        private const val MAX_PARTED_ITEMS = PART_SIZE * PART_SIZE

        /** First node segment of the parts of a container's list, then [CONTAINER_KINDS]. */
        private const val PART_NODE = "part"
        private const val KIND_ALBUM = "album"
        private const val KIND_ARTIST = "artist"
        private const val KIND_PLAYLIST = "playlist"
        private val CONTAINER_KINDS = setOf(KIND_ALBUM, KIND_ARTIST, KIND_PLAYLIST)
        private val PARTED_TABS = setOf(MediaIds.Tabs.ALBUMS, MediaIds.Tabs.ARTISTS, MediaIds.Tabs.PLAYLISTS)

        /** Subsonic's getAlbumList2 maximum size. */
        private const val MAX_SOURCE_PAGE = 500

        private const val ALBUM_SNAPSHOT_TTL_MS = 5 * 60_000L

        private const val SEARCH_CACHE_SIZE = 8
        private const val SEARCH_CACHE_TTL_MS = 60_000L
        private const val FAILED_SEARCH_CACHE_TTL_MS = 5_000L

        private val HOME_SECTIONS = listOf(
            HomeSection(AlbumListType.NEWEST, R.string.playback_group_newest),
            HomeSection(AlbumListType.RECENT, R.string.playback_group_recent),
            HomeSection(AlbumListType.FREQUENT, R.string.playback_group_frequent),
        )

        private val ALBUM_ORDER_PREFERENCE = listOf(
            AlbumListType.ALPHABETICAL_BY_NAME,
            AlbumListType.ALPHABETICAL_BY_ARTIST,
            AlbumListType.NEWEST,
        )

        private val ALBUM_PARTS = PartStyle(
            R.string.playback_part_albums, R.drawable.ic_auto_album, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
            gridChildren = true, numberedTitle = false,
        )
        private val ARTIST_PARTS = PartStyle(
            R.string.playback_part_artists, R.drawable.ic_auto_artist, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS,
            gridChildren = false, numberedTitle = false,
        )
        private val PLAYLIST_PARTS = PartStyle(
            R.string.playback_part_playlists, R.drawable.ic_auto_playlist, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
            gridChildren = false, numberedTitle = false,
        )

        /** An artist's albums: newest first, not by name. */
        private val ARTIST_ALBUM_PARTS = PartStyle(
            R.string.playback_part_albums, R.drawable.ic_auto_album, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
            gridChildren = true, numberedTitle = true,
        )
        private val SONG_PARTS = PartStyle(
            R.string.playback_part_songs, R.drawable.ic_auto_note, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            gridChildren = false, numberedTitle = true,
        )
    }
}

/** The index ranges of the parts a list of [size] items is split into, [partSize] items each (the last may be shorter). */
internal fun partRanges(size: Int, partSize: Int): List<IntRange> {
    require(partSize > 0) { "partSize must be positive" }
    return (0 until size step partSize).map { start -> start until minOf(size, start + partSize) }
}

/** Media3 content-style value for album lists in Android Auto. */
internal fun albumStyleFor(mode: LibraryViewMode?): Int =
    if (mode == LibraryViewMode.LIST) {
        MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
    } else {
        MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
    }
