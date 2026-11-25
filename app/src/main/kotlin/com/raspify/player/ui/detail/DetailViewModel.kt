package com.raspify.player.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.R
import com.raspify.player.core.model.StarTarget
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

/**
 * What a detail page (album, artist, playlist) shows.
 *
 * @param T the loaded content, e.g. [com.raspify.player.core.model.AlbumDetail].
 */
sealed interface DetailUiState<out T> {

    /** Loading in progress: the first load, a retry, or a reload after the audio permission was granted. */
    data object Loading : DetailUiState<Nothing>

    /**
     * Loading failed. The screen shows [error] as a clear Italian message with "Riprova", or the audio
     * permission prompt when the on-device library may not be read.
     */
    data class Failed(val error: Throwable) : DetailUiState<Nothing>

    /**
     * The page content.
     *
     * @property content what the source returned.
     * @property canStar whether the source supports favourites; the heart is hidden otherwise.
     */
    data class Loaded<out T>(val content: T, val canStar: Boolean) : DetailUiState<T>
}

/** The loaded content, or null while loading or after an error. */
internal val <T> DetailUiState<T>.contentOrNull: T?
    get() = if (this is DetailUiState.Loaded) content else null

/**
 * Base of the detail page ViewModels: loads one item from the source named in the page route and exposes it
 * as [state]; also implements the optimistic favourite toggle shared by albums and artists.
 *
 * The page belongs to [sourceId], not to the active source: the source is resolved with
 * [SourceManager.require], so the page keeps working after the user switches source, and shows an error if
 * that source was removed in the meantime.
 *
 * Subclasses implement [load] and call [reload] from their `init` block, after their own properties are set.
 *
 * @param sources resolves [sourceId] into a [MusicSource].
 * @param sourceId id of the source the page belongs to (from the route).
 */
abstract class DetailViewModel<T : Any>(
    private val sources: SourceManager,
    private val sourceId: String,
) : ViewModel() {

    private val mutableState = MutableStateFlow<DetailUiState<T>>(DetailUiState.Loading)

    /** What the page shows. */
    val state: StateFlow<DetailUiState<T>> = mutableState.asStateFlow()

    private val messageChannel = Channel<Int>(Channel.BUFFERED)

    /**
     * One-off messages to show in a snackbar, as string resource ids (for example a favourite that could not
     * be saved). Each message is delivered once.
     */
    val messages: Flow<Int> = messageChannel.receiveAsFlow()

    private var loadJob: Job? = null
    private var starJob: Job? = null

    /** Loads the page content from [source]; throws (normally a SourceException) on failure. */
    protected abstract suspend fun load(source: MusicSource): T

    /** Loads the page from scratch: at start, on "Riprova" and once the audio permission is granted. */
    fun reload() {
        loadJob?.cancel()
        mutableState.value = DetailUiState.Loading
        loadJob = viewModelScope.launch {
            val result: DetailUiState<T> = try {
                val source = sources.require(sourceId)
                DetailUiState.Loaded(content = load(source), canStar = source.capabilities.starring)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DetailUiState.Failed(e)
            }
            mutableState.value = result
        }
    }

    /**
     * Flips a favourite optimistically: the content changes right away through [withStarred], then the source
     * is asked to star or unstar [itemId]; if that fails the change is reverted and a message is sent to
     * [messages]. Does nothing when the source cannot star, and ignores taps while a request is running.
     *
     * @param target what is being starred (album, artist...).
     * @param itemId id of the item in the source.
     * @param isStarred reads the current favourite state from the content.
     * @param withStarred returns the content with the favourite state set to the given value.
     */
    protected fun toggleStarOptimistically(
        target: StarTarget,
        itemId: String,
        isStarred: (T) -> Boolean,
        withStarred: (T, Boolean) -> T,
    ) {
        val current = mutableState.value
        if (current !is DetailUiState.Loaded || !current.canStar || starJob?.isActive == true) return
        val starred = !isStarred(current.content)
        updateContent { withStarred(it, starred) }
        starJob = viewModelScope.launch {
            try {
                sources.require(sourceId).setStarred(target, itemId, starred)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateContent { withStarred(it, !starred) }
                messageChannel.trySend(R.string.detail_star_error)
            }
        }
    }

    /** Applies [transform] to the loaded content; no-op while loading or after an error. */
    private fun updateContent(transform: (T) -> T) {
        mutableState.update { state ->
            if (state is DetailUiState.Loaded) state.copy(content = transform(state.content)) else state
        }
    }
}
