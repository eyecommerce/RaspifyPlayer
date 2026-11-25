package com.raspify.player.ui.search

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.AppContainer
import com.raspify.player.core.model.SearchResult
import com.raspify.player.core.model.Song
import com.raspify.player.data.downloads.backOnline
import com.raspify.player.data.source.MusicSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the search screen shows below the search field. */
sealed interface SearchContent {
    /** Nothing searched yet, or fewer than [SearchViewModel.MIN_QUERY_LENGTH] characters typed. */
    data object Idle : SearchContent

    /** Matches for [query], grouped by artists, albums and songs (at least one group is not empty). */
    data class Results(val query: String, val result: SearchResult) : SearchContent

    /** The search for [query] found nothing. */
    data class NoResults(val query: String) : SearchContent

    /** The search failed (server offline, missing permission for the on-device library...). */
    data class Error(val error: Throwable) : SearchContent
}

/**
 * State of the search screen.
 *
 * @property content the last outcome, kept on screen while a newer search runs.
 * @property isSearching a search is running for the current text.
 */
@Immutable
data class SearchUiState(
    val content: SearchContent = SearchContent.Idle,
    val isSearching: Boolean = false,
)

/**
 * Searches the active source as the user types: waits for a [DEBOUNCE_MS] pause, needs at least
 * [MIN_QUERY_LENGTH] characters, and cancels the previous search whenever the text changes, so a slow
 * answer for an old text never replaces a newer one. Searches again when the active source changes.
 */
class SearchViewModel(private val container: AppContainer) : ViewModel() {

    /**
     * The text of the search field. Compose state rather than a flow, so the text field is updated
     * synchronously while typing (an asynchronous round trip can drop or reorder fast keystrokes).
     */
    var query: String by mutableStateOf("")
        private set

    private val _state = MutableStateFlow(SearchUiState())

    /** Results and progress for the current text. */
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    /** The source searched; follows `sources.active`. */
    private var source: MusicSource = container.sources.active.value

    /** The running (or debouncing) search; replaced on every change. */
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            container.sources.active.collect { active ->
                if (active !== source) {
                    source = active
                    // Results from the previous source no longer apply.
                    _state.value = SearchUiState()
                    search(debounce = false)
                }
            }
        }
        viewModelScope.launch {
            // Back online after serving from the downloads: the results shown came from the downloads only.
            container.sources.backOnline().collect { back -> if (back === source) search(debounce = false) }
        }
    }

    /** The user edited the search field. */
    fun onQueryChange(value: String) {
        val textChanged = value.trim() != query.trim()
        query = value
        if (textChanged) search(debounce = true)
    }

    /** Empties the search field. */
    fun clear() {
        onQueryChange("")
    }

    /** Runs the search for the current text again, right away (e.g. after an error). */
    fun retry() {
        search(debounce = false)
    }

    /** Replaces the queue with [songs] and plays from [index]. */
    fun play(songs: List<Song>, index: Int) {
        container.player.playSongs(songs, startIndex = index)
    }

    private fun search(debounce: Boolean) {
        searchJob?.cancel()
        val text = query.trim()
        if (text.length < MIN_QUERY_LENGTH) {
            _state.value = SearchUiState()
            return
        }
        val target = source
        searchJob = viewModelScope.launch {
            if (debounce) delay(DEBOUNCE_MS)
            _state.update { it.copy(isSearching = true) }
            val content = try {
                val result = target.search(text, limit = SEARCH_LIMIT)
                if (result.isEmpty) SearchContent.NoResults(text) else SearchContent.Results(text, result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SearchContent.Error(e)
            }
            _state.value = SearchUiState(content = content)
        }
    }

    companion object {
        /** Minimum number of characters (spaces excluded at both ends) before a search runs. */
        const val MIN_QUERY_LENGTH = 2

        /** Typing pause after which the search runs. */
        const val DEBOUNCE_MS = 300L

        /** Maximum number of artists, albums and songs requested. */
        private const val SEARCH_LIMIT = 30
    }
}
