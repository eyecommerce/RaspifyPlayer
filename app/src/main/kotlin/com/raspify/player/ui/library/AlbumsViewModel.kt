package com.raspify.player.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.AppContainer
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.downloads.DownloadsRepository
import com.raspify.player.data.downloads.backOnline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Number of albums requested per page. */
internal const val ALBUM_PAGE_SIZE = 60

/** Every order the sort menu can offer, in menu order; each source lists only the ones it supports. */
private val SortMenuOrder = listOf(
    AlbumListType.ALPHABETICAL_BY_NAME,
    AlbumListType.ALPHABETICAL_BY_ARTIST,
    AlbumListType.NEWEST,
    AlbumListType.RECENT,
    AlbumListType.FREQUENT,
    AlbumListType.STARRED,
    AlbumListType.RANDOM,
)

/**
 * UI state of the Albums tab.
 *
 * @property sourceId id of the source shown; null until the settings are loaded.
 * @property sourceKind kind of that source (on-device library or server), used to tailor the empty state.
 * @property sortOptions the orders the source supports, in menu order.
 * @property sort the order shown; null when the source supports none.
 * @property content what to show below the header.
 * @property downloadedOnly "Solo scaricati": only the albums of the completed downloads are shown.
 */
internal data class AlbumsUiState(
    val sourceId: String? = null,
    val sourceKind: SourceKind = SourceKind.LOCAL,
    val sortOptions: List<AlbumListType> = emptyList(),
    val sort: AlbumListType? = null,
    val content: AlbumsContent = AlbumsContent.Loading,
    val downloadedOnly: Boolean = false,
) {
    /** The "Solo scaricati" chip is offered (server sources only). */
    val canFilterDownloaded: Boolean
        get() = sourceCanDownload(sourceKind)
}

/** What the Albums tab shows below its header. */
internal sealed interface AlbumsContent {
    /** First page loading: nothing to show yet. */
    data object Loading : AlbumsContent

    /** The source cannot list albums in any order. */
    data object Unsupported : AlbumsContent

    /** The first page failed. Show it with `toUserMessage()`; `isPermissionError` asks for the audio permission. */
    data class Failed(val error: Throwable) : AlbumsContent

    /**
     * The albums loaded so far.
     *
     * @property albums the albums, in the chosen order, without duplicated ids.
     * @property nextOffset offset of the next page on the source.
     * @property endReached no more pages (a short page came back, or the order is random).
     * @property refreshing a pull-to-refresh reload runs with this list still on screen.
     * @property loadingMore the next page is loading (footer spinner).
     * @property loadMoreError the next page failed; the footer offers "Riprova".
     */
    data class Loaded(
        val albums: List<Album>,
        val nextOffset: Int,
        val endReached: Boolean,
        val refreshing: Boolean = false,
        val loadingMore: Boolean = false,
        val loadMoreError: Throwable? = null,
    ) : AlbumsContent
}

/**
 * ViewModel of the Albums tab: the albums of the active source in the chosen [AlbumListType] order, loaded
 * [ALBUM_PAGE_SIZE] at a time as the user scrolls. A random order loads a single page; [refresh] draws a new
 * one. Everything reloads when the active source changes.
 *
 * The order the user picks (or [initialType]) is remembered across source switches and applied whenever the
 * active source supports it; otherwise the tab falls back to alphabetical by title, or newest first.
 *
 * With "Solo scaricati" ([setDownloadedOnly], server sources only) the tab shows the albums of the source's completed
 * downloads instead, in the chosen order where the download index can apply it, following the downloads as they
 * complete or are removed; no network is needed.
 *
 * @param container the app dependencies.
 * @param initialType order requested by the caller (e.g. "Mostra tutto" on Home); null = default order.
 */
internal class AlbumsViewModel(container: AppContainer, initialType: AlbumListType?) : ViewModel() {

    private val sources = container.sources

    /** The download index (created lazily by the container; its constructor does no I/O). */
    private val downloads: DownloadsRepository by lazy { container.downloads }

    private val _state = MutableStateFlow(AlbumsUiState())

    /** The state to render. */
    val state: StateFlow<AlbumsUiState> = _state.asStateFlow()

    private val refreshFailures = Channel<Throwable>(Channel.CONFLATED)

    /** Failures of pull-to-refresh reloads; the previous albums stayed on screen. Shown as snackbars. */
    val refreshErrors: Flow<Throwable> = refreshFailures.receiveAsFlow()

    /** The order asked for, kept across source switches; used whenever the active source supports it. */
    private var requestedSort: AlbumListType? = initialType

    /** The source being shown; null until the settings are loaded. */
    private var source: MusicSource? = null

    /**
     * The load in flight (first page, refresh or next page). Loading a first page cancels it, so a page of
     * an old order or source can never be shown.
     */
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            // Wait for the real active source, so a server user never sees the local library flash first.
            sources.awaitReady()
            // A new instance also means an edited server (address, credentials): reload in both cases.
            sources.active.collect { active -> showSource(active) }
        }
        viewModelScope.launch {
            // Back online after serving from the downloads (same source instance, so `active` stays silent).
            sources.backOnline().collect { back -> if (back === source) reloadAfterReconnect() }
        }
    }

    /** Shows the albums in the [type] order (one of [AlbumsUiState.sortOptions]), starting from the top. */
    fun selectSort(type: AlbumListType) {
        val current = _state.value
        if (type !in current.sortOptions) return
        requestedSort = type
        if (type == current.sort) return
        _state.value = current.copy(sort = type, content = AlbumsContent.Loading)
        if (current.downloadedOnly) showDownloaded() else loadFirstPage(refresh = false)
    }

    /**
     * Turns "Solo scaricati" on or off. On, the albums of the completed downloads replace the source's list (only for
     * sources that can download); off, the source's list loads again.
     */
    fun setDownloadedOnly(enabled: Boolean) {
        val current = _state.value
        if (enabled == current.downloadedOnly) return
        if (enabled && !current.canFilterDownloaded) return
        _state.value = current.copy(
            downloadedOnly = enabled,
            content = if (current.sort == null && !enabled) AlbumsContent.Unsupported else AlbumsContent.Loading,
        )
        if (enabled) {
            showDownloaded()
        } else {
            loadJob?.cancel()
            loadFirstPage(refresh = false)
        }
    }

    /**
     * Loads the first page again from scratch, e.g. from "Riprova", the empty list's "Aggiorna" or after the audio
     * permission was granted. Like [refresh], it skips the source's cache.
     */
    fun retry() {
        if (_state.value.downloadedOnly) {
            showDownloaded()
            return
        }
        if (_state.value.sort == null) return
        dropCachedLists()
        _state.update { it.copy(content = AlbumsContent.Loading) }
        loadFirstPage(refresh = false)
    }

    /**
     * Pull-to-refresh (and "Ricarica" for the random order): loads the first page again, bypassing the source's
     * cache, while the current albums stay visible. Without albums on screen it acts as [retry].
     */
    fun refresh() {
        if (_state.value.downloadedOnly) {
            // Nothing to fetch: derive the list again (a new draw for the random order).
            showDownloaded()
            return
        }
        val content = _state.value.content
        if (content !is AlbumsContent.Loaded) {
            retry()
            return
        }
        if (content.refreshing) return
        dropCachedLists()
        // The list is about to be replaced: a next page still loading would belong to the old one.
        _state.update {
            it.copy(content = content.copy(refreshing = true, loadingMore = false, loadMoreError = null))
        }
        loadFirstPage(refresh = true)
    }

    /**
     * Loads the next page, if there is one. Safe to call repeatedly (e.g. on every scroll near the end): it
     * does nothing while a load runs, after the last page, or after a failure (see [retryLoadMore]).
     */
    fun loadMore() {
        val current = _state.value
        val content = current.content as? AlbumsContent.Loaded ?: return
        if (content.endReached || content.refreshing || content.loadingMore || content.loadMoreError != null) return
        if (loadJob?.isActive == true) return
        val from = source ?: return
        val sort = current.sort ?: return
        _state.value = current.copy(content = content.copy(loadingMore = true))
        loadJob = viewModelScope.launch {
            try {
                val page = from.getAlbumList(sort, ALBUM_PAGE_SIZE, content.nextOffset)
                updateLoaded { it.appending(page) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateLoaded { it.copy(loadingMore = false, loadMoreError = e) }
            }
        }
    }

    /** Tries the failed next page again ("Riprova" in the footer). */
    fun retryLoadMore() {
        updateLoaded { it.copy(loadMoreError = null) }
        loadMore()
    }

    /**
     * The source reaches its server again: the list on screen was the downloaded subset, and a next page would be
     * fetched from the server at an offset counted on that subset. Load the first page again, keeping the list on
     * screen. Nothing to do with "Solo scaricati", which never used the server. No cache to drop: the offline
     * answers never entered the server's cache.
     */
    private fun reloadAfterReconnect() {
        val current = _state.value
        if (current.downloadedOnly || current.sort == null) return
        loadJob?.cancel()
        val content = current.content
        _state.value = current.copy(
            content = if (content is AlbumsContent.Loaded) {
                content.copy(refreshing = true, loadingMore = false, loadMoreError = null)
            } else {
                AlbumsContent.Loading
            },
        )
        loadFirstPage(refresh = true)
    }

    private fun showSource(active: MusicSource) {
        source = active
        loadJob?.cancel()
        val options = SortMenuOrder.filter { it in active.capabilities.albumListTypes }
        val sort = requestedSort?.takeIf { it in options } ?: defaultSort(options)
        // The filter carries over from server to server; the on-device library has no downloads.
        val downloadedOnly = _state.value.downloadedOnly && sourceCanDownload(active.kind)
        _state.value = AlbumsUiState(
            sourceId = active.id,
            sourceKind = active.kind,
            sortOptions = options,
            sort = sort,
            content = if (sort == null && !downloadedOnly) AlbumsContent.Unsupported else AlbumsContent.Loading,
            downloadedOnly = downloadedOnly,
        )
        when {
            downloadedOnly -> showDownloaded()
            sort != null -> loadFirstPage(refresh = false)
        }
    }

    /**
     * Shows the albums of the source's completed downloads, in the current order, and keeps them in step with the
     * download index: the list is derived again (off the main thread) only when a download completes or is removed,
     * not on every progress tick.
     */
    private fun showDownloaded() {
        val from = source ?: return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            downloads.downloads
                .map { all -> completedSongIds(all, from.id) }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collectLatest {
                    val sort = _state.value.sort
                    val albums = withContext(Dispatchers.Default) {
                        try {
                            sortDownloadedAlbums(downloads.completedAlbums(from.id), sort)
                        } catch (e: RuntimeException) {
                            emptyList()
                        }
                    }
                    _state.update { current ->
                        if (!current.downloadedOnly || current.sourceId != from.id) {
                            current
                        } else {
                            current.copy(
                                content = AlbumsContent.Loaded(albums = albums, nextOffset = 0, endReached = true),
                            )
                        }
                    }
                }
        }
    }

    private fun loadFirstPage(refresh: Boolean) {
        val from = source ?: return
        if (_state.value.downloadedOnly) return
        val sort = _state.value.sort ?: return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val content: AlbumsContent = try {
                val page = from.getAlbumList(sort, ALBUM_PAGE_SIZE, 0)
                AlbumsContent.Loaded(
                    albums = page.distinctBy { it.id },
                    nextOffset = page.size,
                    // A random order has no next page: "Ricarica" draws a new selection instead.
                    endReached = sort == AlbumListType.RANDOM || page.size < ALBUM_PAGE_SIZE,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val shown = _state.value.content
                if (refresh && shown is AlbumsContent.Loaded) {
                    refreshFailures.trySend(e)
                    shown.copy(refreshing = false)
                } else {
                    AlbumsContent.Failed(e)
                }
            }
            _state.update { it.copy(content = content) }
        }
    }

    /**
     * A reload the user asked for must show what is on the server now, so the source's cached lists are dropped.
     * Random lists are never cached: "Ricarica" on them keeps the cache (Android Auto shares it).
     */
    private fun dropCachedLists() {
        if (_state.value.sort != AlbumListType.RANDOM) source?.invalidateCache()
    }

    /** Applies [transform] if albums are on screen; otherwise leaves the state alone. */
    private fun updateLoaded(transform: (AlbumsContent.Loaded) -> AlbumsContent.Loaded) {
        _state.update { current ->
            val content = current.content
            if (content is AlbumsContent.Loaded) current.copy(content = transform(content)) else current
        }
    }
}

/** Alphabetical by title when supported, else newest first, else whatever the source offers. */
private fun defaultSort(options: List<AlbumListType>): AlbumListType? = when {
    AlbumListType.ALPHABETICAL_BY_NAME in options -> AlbumListType.ALPHABETICAL_BY_NAME
    AlbumListType.NEWEST in options -> AlbumListType.NEWEST
    else -> options.firstOrNull()
}

/** Appends a next [page], skipping albums already listed (grid keys must stay unique). */
private fun AlbumsContent.Loaded.appending(page: List<Album>): AlbumsContent.Loaded {
    val known = albums.mapTo(HashSet(albums.size + page.size)) { it.id }
    val fresh = page.filter { known.add(it.id) }
    return copy(
        albums = albums + fresh,
        nextOffset = nextOffset + page.size,
        // Also stop when a page brings nothing new: a server ignoring the offset must not loop forever.
        endReached = page.size < ALBUM_PAGE_SIZE || fresh.isEmpty(),
        loadingMore = false,
        loadMoreError = null,
    )
}
