package com.raspify.player.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.downloads.backOnline
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What a library tab shows below its header. */
internal sealed interface ListContent<out T> {
    /** First load in progress: nothing to show yet. */
    data object Loading : ListContent<Nothing>

    /** The load failed. Show it with `toUserMessage()`; `isPermissionError` asks for the audio permission. */
    data class Failed(val error: Throwable) : ListContent<Nothing>

    /**
     * The loaded [data].
     *
     * @property refreshing true while a pull-to-refresh reload runs with this data still on screen.
     */
    data class Ready<out T>(val data: T, val refreshing: Boolean = false) : ListContent<T>
}

/**
 * UI state of a [LibraryListViewModel].
 *
 * @property sourceId id of the source the content comes from; null until the settings are loaded.
 * @property sourceKind kind of that source (on-device library or server), used to tailor empty states.
 * @property content what to show.
 */
internal data class LibraryListState<T>(
    val sourceId: String? = null,
    val sourceKind: SourceKind = SourceKind.LOCAL,
    val content: ListContent<T> = ListContent.Loading,
)

/**
 * Base ViewModel of the library tabs that show one complete list of the active source (artists, playlists).
 *
 * It loads the list with [fetch] and loads it again whenever [SourceManager.active] changes, including when
 * the active server was edited (a new source instance). [retry] starts over from the loading state, while
 * [refresh] (pull-to-refresh) keeps the current list on screen: if that reload fails the list stays and the
 * error is reported through [refreshErrors].
 *
 * @param sources the app's sources; the tab always shows the active one.
 * @param fetch loads the data from a source. Runs on the main thread: [MusicSource] calls are main-safe, and
 *   any heavy post-processing must switch to a background dispatcher itself.
 */
internal abstract class LibraryListViewModel<T>(
    private val sources: SourceManager,
    private val fetch: suspend (MusicSource) -> T,
) : ViewModel() {

    private val _state = MutableStateFlow(LibraryListState<T>())

    /** The state to render. */
    val state: StateFlow<LibraryListState<T>> = _state.asStateFlow()

    private val refreshFailures = Channel<Throwable>(Channel.CONFLATED)

    /** Failures of pull-to-refresh reloads; the previous content stayed on screen. Shown as snackbars. */
    val refreshErrors: Flow<Throwable> = refreshFailures.receiveAsFlow()

    /** The source being shown; null until the settings are loaded. */
    private var source: MusicSource? = null

    /** The load in flight, if any. A new load cancels it, so a stale result never replaces a newer one. */
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            // Wait for the real active source, so a server user never sees the local library flash first.
            sources.awaitReady()
            sources.active.collect { active ->
                source = active
                _state.value = LibraryListState(sourceId = active.id, sourceKind = active.kind)
                load(active, refresh = false)
            }
        }
        viewModelScope.launch {
            // Back online after serving from the downloads (same source instance, so `active` stays silent): the
            // list on screen is the downloaded subset (no playlists at all). Load it again, keeping it visible.
            sources.backOnline().collect { back ->
                if (back !== source) return@collect
                val content = _state.value.content
                if (content is ListContent.Ready) {
                    _state.update { it.copy(content = content.copy(refreshing = true)) }
                } else {
                    _state.update { it.copy(content = ListContent.Loading) }
                }
                load(back, refresh = true)
            }
        }
    }

    /**
     * Loads again from scratch, e.g. from "Riprova", the empty list's "Aggiorna" or after the audio permission was
     * granted. Like [refresh], it skips the source's cache: the user asked for what is on the server now.
     */
    fun retry() {
        val current = source ?: return
        current.invalidateCache()
        _state.update { it.copy(content = ListContent.Loading) }
        load(current, refresh = false)
    }

    /**
     * Pull-to-refresh: reloads, bypassing the source's cache, while the current content stays visible. Without
     * content it acts as [retry].
     */
    fun refresh() {
        val current = source ?: return
        val content = _state.value.content
        if (content !is ListContent.Ready) {
            retry()
            return
        }
        if (content.refreshing) return
        current.invalidateCache()
        _state.update { it.copy(content = content.copy(refreshing = true)) }
        load(current, refresh = true)
    }

    private fun load(from: MusicSource, refresh: Boolean) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val content: ListContent<T> = try {
                ListContent.Ready(fetch(from))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val shown = _state.value.content
                if (refresh && shown is ListContent.Ready) {
                    refreshFailures.trySend(e)
                    shown.copy(refreshing = false)
                } else {
                    ListContent.Failed(e)
                }
            }
            _state.update { it.copy(content = content) }
        }
    }
}
