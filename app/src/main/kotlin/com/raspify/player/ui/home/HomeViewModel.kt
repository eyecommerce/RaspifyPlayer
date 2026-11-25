package com.raspify.player.ui.home

import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.AppContainer
import com.raspify.player.core.MediaIds
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.Playlist
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.data.prefs.HomeSectionSetting
import com.raspify.player.data.downloads.backOnline
import com.raspify.player.data.prefs.ServerConfig
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.local.LocalSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Albums requested for each carousel. */
private const val SECTION_SIZE = 20

/** Playlists shown in the "Playlist" carousel. */
private const val PLAYLIST_SECTION_SIZE = 20

/** Albums shown in the "Scaricati" carousel. */
private const val DOWNLOADED_SECTION_SIZE = 20

/** Downloads complete in bursts: wait this long after a change before deriving the "Scaricati" albums again. */
private const val DOWNLOADS_SETTLE_MS = 300L

private const val TAG = "HomeViewModel"

/**
 * The source Home is showing.
 *
 * @property id source id, used to build the quick actions' media ids.
 * @property kind on-device library or Subsonic server.
 * @property name display name, e.g. "Questo dispositivo" or "Navidrome casa".
 * @property canStar the source supports favourites, so the "Preferiti" quick action is offered.
 * @property albumListTypes the album orders the source supports (one carousel each).
 * @property hasPlaylists the source has playlists (the "Playlist" section).
 */
@Immutable
data class HomeSource(
    val id: String,
    val kind: SourceKind,
    val name: String,
    val canStar: Boolean,
    val albumListTypes: Set<AlbumListType> = emptySet(),
    val hasPlaylists: Boolean = false,
) {
    /** What this source can show on Home. */
    internal val capabilities: HomeCapabilities
        get() = HomeCapabilities(
            albumListTypes = albumListTypes,
            playlists = hasPlaylists,
            downloads = kind == SourceKind.SUBSONIC,
        )
}

/**
 * A configured server, offered as a one-tap switch when the on-device library cannot be shown.
 *
 * @property id server (source) id, see [com.raspify.player.data.prefs.SettingsRepository.setActiveSource].
 * @property name display name (the server URL when the user left the name empty).
 */
@Immutable
data class ServerShortcut(val id: String, val name: String)

/** Load state of a Home section fetched from the source (an album carousel or the playlists). */
sealed interface SectionState {
    /** The list is being fetched. */
    data object Loading : SectionState

    /** The list arrived: [albums] for an album carousel, [playlists] for the playlists. Empty hides the section. */
    data class Loaded(
        val albums: List<Album> = emptyList(),
        val playlists: List<Playlist> = emptyList(),
    ) : SectionState {
        /** True when there is nothing to show. */
        val isEmpty: Boolean
            get() = albums.isEmpty() && playlists.isEmpty()
    }

    /** The list could not be fetched; the section is hidden. */
    data class Failed(val error: Throwable) : SectionState
}

/** One Home section fetched from the source: its [kind] and its load [state]. */
@Immutable
data class HomeSection(val kind: HomeSectionKind, val state: SectionState)

/** What Home is loading or showing for the active source. */
sealed interface HomeContent {
    /** The saved settings are not read yet, so the active source is still unknown (cold start). */
    data object Starting : HomeContent

    /** The active source is the on-device library and the audio permission is missing. */
    data object PermissionRequired : HomeContent

    /**
     * The sections fetched from the active source. They load in parallel and fail independently.
     *
     * @property sections one entry per section fetched (possibly also sections the user has hidden since).
     */
    @Immutable
    data class Sections(val sections: List<HomeSection>) : HomeContent {
        /** True while at least one section is still loading. */
        val isLoading: Boolean
            get() = sections.any { it.state is SectionState.Loading }

        /** True when every section failed (e.g. the server is offline): Home shows an error instead. */
        val allFailed: Boolean
            get() = sections.isNotEmpty() && sections.all { it.state is SectionState.Failed }

        /** The error of the first failed section, if any. */
        val firstError: Throwable?
            get() = sections.firstNotNullOfOrNull { (it.state as? SectionState.Failed)?.error }

        /**
         * True when nothing is loading, not every section failed, and no section has content (also when there is
         * no section at all): the library is empty.
         */
        val isEmpty: Boolean
            get() = !isLoading && !allFailed &&
                sections.none { section -> (section.state as? SectionState.Loaded)?.isEmpty == false }

        /** The state of the section [kind]; null when it was not fetched. */
        fun stateOf(kind: HomeSectionKind): SectionState? = sections.firstOrNull { it.kind == kind }?.state
    }
}

/**
 * State of the Home screen.
 *
 * @property source the source the content belongs to; null until the first load starts.
 * @property content what is loaded (or why nothing can be).
 * @property isRefreshing a pull-to-refresh is running while the current sections stay on screen.
 * @property firstServer the first configured server, if any: decides between the welcome card and the
 *   permission card when the on-device library cannot be read.
 * @property layout the user's section order and switches (`AppSettings.homeSections`); the defaults until the
 *   settings are read.
 * @property downloaded the albums of the active source's completed downloads ("Scaricati"), most recent first.
 * @property hasStations at least one radio station is available (the active server's or "Le mie radio").
 */
@Immutable
data class HomeUiState(
    val source: HomeSource? = null,
    val content: HomeContent = HomeContent.Starting,
    val isRefreshing: Boolean = false,
    val firstServer: ServerShortcut? = null,
    val layout: List<HomeSectionSetting> = HomeSectionSetting.DEFAULTS,
    val downloaded: List<Album> = emptyList(),
    val hasStations: Boolean = false,
)

/**
 * Loads the Home sections of the active source, in the order and with the switches of `AppSettings.homeSections`,
 * and reloads them whenever the user switches source.
 *
 * The album carousels (newest, recently played, most played, random, starred) and the playlists are fetched in
 * parallel and fail on their own: a failed section is simply hidden, and only when all of them fail (and nothing is
 * downloaded) does the screen show an error. Sections switched on later in "Personalizza Home" are fetched when they
 * appear. "Scaricati" follows the download index of the active source. The on-device library is not queried at all
 * while the audio permission is missing ([HomeContent.PermissionRequired]).
 */
class HomeViewModel(private val container: AppContainer) : ViewModel() {

    private val sources = container.sources

    private val _state = MutableStateFlow(HomeUiState())

    /** The Home screen state. */
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    /** The running full load; every new load cancels it. */
    private var loadJob: Job? = null

    /** Sections fetched later because the user switched them on; cancelled with every new load. */
    private val sectionJobs = mutableListOf<Job>()

    /** The source of the current content (null before the first load). */
    private var shownSource: MusicSource? = null

    /** True once the section layout came from the settings flow (it then wins over the start-up snapshot). */
    private var layoutReceived = false

    init {
        viewModelScope.launch {
            sources.active.collect { source ->
                // Until the saved settings are read, `active` reports the on-device library. Skip that provisional
                // value when another source is saved as active (its own emission follows), so a cold start never
                // flashes the wrong library or the welcome card.
                val settings = sources.awaitReady()
                val settled = sources.get(settings.activeSourceId) ?: sources.local
                if (source.id == settled.id) {
                    _state.update { current ->
                        current.copy(
                            firstServer = settings.servers.firstOrNull()?.toShortcut(),
                            layout = if (layoutReceived) current.layout else settings.homeSections,
                        )
                    }
                    load(source, refresh = false)
                }
            }
        }
        viewModelScope.launch {
            container.settings.flow
                .map { settings -> settings.servers.firstOrNull()?.toShortcut() }
                .distinctUntilChanged()
                .collect { server -> _state.update { it.copy(firstServer = server) } }
        }
        viewModelScope.launch {
            container.settings.flow
                .map { settings -> settings.homeSections }
                .distinctUntilChanged()
                .collect { layout -> onLayoutChanged(layout) }
        }
        viewModelScope.launch { followDownloads() }
        viewModelScope.launch {
            // Back online after serving from the downloads: what is on screen is only the downloaded subset (empty
            // "recent"/"frequent" lists, no playlists). Reload it, keeping the sections visible meanwhile.
            sources.backOnline().collect { source ->
                if (shownSource === source && _state.value.source?.id == source.id) load(source, refresh = true)
            }
        }
        viewModelScope.launch {
            // Stations do not come from the music source ("Le mie radio" play over the internet): with some, Home
            // keeps its feed (and the Radio section) even when every server section failed.
            container.radio.stations
                .map { it.isNotEmpty() }
                .distinctUntilChanged()
                .collect { has -> _state.update { it.copy(hasStations = has) } }
        }
    }

    /**
     * Reloads everything from scratch (placeholders first), e.g. from an error's "Riprova" or the empty library's
     * "Aggiorna". Like [refresh], it skips the source's cache: the user asked for what is on the server now.
     */
    fun retry() {
        val source = sources.active.value
        source.invalidateCache()
        load(source, refresh = false)
    }

    /** Pull-to-refresh: reloads the sections, bypassing the source's cache, while the current ones stay visible. */
    fun refresh() {
        // Before the first load the active source may still be provisional: that load is on its way anyway.
        if (_state.value.source == null) return
        val source = sources.active.value
        source.invalidateCache()
        load(source, refresh = true)
    }

    /** The audio permission was just granted: reload if Home is showing the on-device library. */
    fun onPermissionGranted() {
        if (_state.value.source?.kind == SourceKind.LOCAL) retry()
    }

    /** "Casuale: tutta la libreria": endless random songs from the whole library of the shown source. */
    fun shuffleAll() {
        playAction(MediaIds.Actions.SHUFFLE_ALL)
    }

    /** "Preferiti": the starred songs of the shown source. */
    fun playStarred() {
        playAction(MediaIds.Actions.PLAY_STARRED)
    }

    /** Makes the server [serverId] the active source; Home then reloads by itself. */
    fun useServer(serverId: String) {
        // App scope, like the source switcher: the write must complete even if this screen goes away.
        container.appScope.launch {
            try {
                container.settings.setActiveSource(serverId)
            } catch (e: IOException) {
                Log.w(TAG, "Unable to switch to server $serverId", e)
            }
        }
    }

    private fun playAction(name: String) {
        val sourceId = _state.value.source?.id ?: return
        container.player.playMediaId(MediaIds.action(sourceId, name))
    }

    /**
     * Loads the sections of [source]. With [refresh] the sections on screen stay visible (and are replaced one by
     * one) instead of going back to placeholders.
     */
    private fun load(source: MusicSource, refresh: Boolean) {
        cancelLoads()
        shownSource = source
        val homeSource = source.toHomeSource()
        if (source.kind == SourceKind.LOCAL && !LocalSource.hasPermission(container.app)) {
            _state.update { it.copy(source = homeSource, content = HomeContent.PermissionRequired, isRefreshing = false) }
            return
        }

        val kinds = sourceHomeSections(_state.value.layout, homeSource.capabilities)
        _state.update { current ->
            val previous = current.content
            val keepPrevious = refresh &&
                current.source?.id == homeSource.id &&
                previous is HomeContent.Sections &&
                !previous.allFailed &&
                previous.sections.map { it.kind }.toSet() == kinds.toSet()
            current.copy(
                source = homeSource,
                content = if (keepPrevious) {
                    previous
                } else {
                    HomeContent.Sections(kinds.map { HomeSection(it, SectionState.Loading) })
                },
                isRefreshing = keepPrevious,
            )
        }

        loadJob = viewModelScope.launch {
            coroutineScope {
                for (kind in kinds) {
                    launch {
                        val section = loadSection(source, kind)
                        _state.update { it.withSection(kind, section) }
                    }
                }
            }
            _state.update { it.copy(isRefreshing = false) }
        }
    }

    /** The user changed the sections: show the new order at once and fetch the sections that were not loaded yet. */
    private fun onLayoutChanged(layout: List<HomeSectionSetting>) {
        layoutReceived = true
        _state.update { it.copy(layout = layout) }
        val source = shownSource ?: return
        val current = _state.value
        val homeSource = current.source ?: return
        val content = current.content as? HomeContent.Sections ?: return
        val missing = sourceHomeSections(layout, homeSource.capabilities)
            .filter { kind -> content.stateOf(kind) == null }
        if (missing.isEmpty()) return
        _state.update { state ->
            val sections = (state.content as? HomeContent.Sections)?.sections ?: return@update state
            state.copy(content = HomeContent.Sections(sections + missing.map { HomeSection(it, SectionState.Loading) }))
        }
        for (kind in missing) {
            sectionJobs += viewModelScope.launch {
                val section = loadSection(source, kind)
                _state.update { it.withSection(kind, section) }
            }
        }
    }

    private fun cancelLoads() {
        loadJob?.cancel()
        sectionJobs.forEach { it.cancel() }
        sectionJobs.clear()
    }

    private suspend fun loadSection(source: MusicSource, kind: HomeSectionKind): SectionState = try {
        val type = kind.albumListType()
        when {
            type != null -> SectionState.Loaded(albums = source.getAlbumList(type, size = SECTION_SIZE))
            kind == HomeSectionKind.PLAYLISTS -> SectionState.Loaded(
                playlists = source.getPlaylists().distinctBy { it.id }.take(PLAYLIST_SECTION_SIZE),
            )
            else -> SectionState.Loaded()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Home section $kind of ${source.id} failed", e)
        SectionState.Failed(e)
    }

    /**
     * Keeps [HomeUiState.downloaded] in step with the download index of the active source. The index can hold
     * thousands of songs, so the albums are derived off the main thread, once a burst of changes has settled.
     */
    private suspend fun followDownloads() {
        val downloads = container.downloads
        var lastSourceId: String? = null
        combine(sources.active, downloads.downloads) { source, _ -> source }
            .collectLatest { source ->
                if (source.id != lastSourceId) {
                    // Another library: never show the previous one's downloads, not even for a moment.
                    lastSourceId = source.id
                    _state.update { it.copy(downloaded = emptyList()) }
                }
                if (source.kind == SourceKind.LOCAL) return@collectLatest
                delay(DOWNLOADS_SETTLE_MS)
                val albums = withContext(Dispatchers.Default) {
                    try {
                        downloads.completedAlbums(source.id).distinctBy { it.id }.take(DOWNLOADED_SECTION_SIZE)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Unable to list the downloaded albums of ${source.id}", e)
                        emptyList()
                    }
                }
                _state.update { it.copy(downloaded = albums) }
            }
    }
}

/** Replaces the state of the section [kind], if the sections are what Home is showing. */
private fun HomeUiState.withSection(kind: HomeSectionKind, sectionState: SectionState): HomeUiState {
    val current = content as? HomeContent.Sections ?: return this
    val sections = current.sections.map { if (it.kind == kind) it.copy(state = sectionState) else it }
    return copy(content = HomeContent.Sections(sections))
}

private fun MusicSource.toHomeSource(): HomeSource = HomeSource(
    id = id,
    kind = kind,
    name = name,
    canStar = capabilities.starring,
    albumListTypes = capabilities.albumListTypes,
    hasPlaylists = capabilities.playlists,
)

private fun ServerConfig.toShortcut(): ServerShortcut = ServerShortcut(id = id, name = name.ifBlank { url })
