package com.raspify.player.data.radio

import android.content.Context
import android.util.Log
import com.raspify.player.RaspifyApp
import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import com.raspify.player.core.model.RadioStation
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceManager
import com.raspify.player.playback.RadioResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * What playing one station queues: [stations] in this order, starting at [startIndex], so next/previous change
 * station.
 */
data class RadioQueue(val stations: List<RadioStation>, val startIndex: Int)

/**
 * The station list the app shows right now (see [RadioRepository.listState]).
 *
 * @property sourceId the active source the server stations come from (null before the first value).
 * @property sourceName its name, for the Radio screen's group title.
 * @property serverStations the active server's stations (empty for the on-device library or a server without any).
 * @property customStations "Le mie radio".
 * @property loaded false until both the custom stations and the active server's first answer (or failure) are known.
 */
data class RadioListState(
    val sourceId: String? = null,
    val sourceName: String? = null,
    val serverStations: List<RadioStation> = emptyList(),
    val customStations: List<RadioStation> = emptyList(),
    val loaded: Boolean = false,
) {
    /** Every station in display order: the server's, then the custom ones. */
    val stations: List<RadioStation> get() = RadioLists.combine(serverStations, customStations)
}

/**
 * The internet radio stations, app-scoped in `AppContainer.radio`: the active server source's
 * stations (`MusicSource.getRadioStations`, when `capabilities.radio`) followed by the user's own
 * (`AppSettings.customRadios`, source id `CUSTOM_RADIO_SOURCE_ID`).
 *
 * Caching: each server's list is kept per source id, reused for [RadioServerEntry.FRESH_MS], served stale while a
 * background reload runs, and a failed load (server offline, call not implemented) is not retried for
 * [RadioServerEntry.FAILURE_BACKOFF_MS] (the last good list stays). The active source and the custom stations are
 * watched from construction: a source switch reloads, an edit of "Le mie radio" republishes at once. Whenever a list
 * is published its streams are resolved in the background ([RadioResolver], whose cache is process-wide), so starting
 * a station later does not wait for playlist downloads.
 *
 * Contract:
 *  - the constructor does no I/O (it only launches the watcher in [scope]);
 *  - every suspend function is main-safe and never throws (a server that fails or lacks the call means "no server
 *    stations"; cancellation is rethrown);
 *  - [allStations] answers from the cache, stale or not, and never waits for a server longer than about
 *    [ANSWER_WAIT_MS] (every non-empty voice query calls it first);
 *  - [find] and [queueFor] work for any source id the player may hold (also a server that is no longer active, and
 *    `CUSTOM_RADIO_SOURCE_ID`), loading what they need.
 *
 * @param context any context (the application context is kept).
 * @param sources the sources (the active one's stations).
 * @param settings the custom stations.
 * @param scope app scope for loading and the state flow.
 */
class RadioRepository(
    context: Context,
    private val sources: SourceManager,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val appContext: Context = context.applicationContext

    private val entries = ConcurrentHashMap<String, RadioServerEntry>()
    private val inFlight = HashMap<String, Deferred<Unit>>()
    private val lock = Any()

    /** The source the watcher saw last; null until it ran. */
    @Volatile
    private var activeSource: MusicSource? = null

    /** "Le mie radio" as the watcher saw them last; null until settings were read. */
    @Volatile
    private var customList: List<RadioStation>? = null

    private var preResolveJob: Job? = null

    private val listFlow = MutableStateFlow(RadioListState())
    private val stationsState = MutableStateFlow<List<RadioStation>>(emptyList())
    private val refreshingState = MutableStateFlow(false)

    /** The pre-resolver; built on first use from the app's OkHttp client (never in the constructor). */
    private val resolver: RadioResolver? by lazy {
        try {
            RadioResolver((appContext as RaspifyApp).container.okHttp)
        } catch (e: Exception) {
            Log.w(TAG, "No HTTP client for radio pre-resolution", e)
            null
        }
    }

    /** The active server source's stations, then the custom ones. Empty until loaded. */
    val stations: StateFlow<List<RadioStation>> = stationsState.asStateFlow()

    /** The same list with its parts and source (Radio screen groups, Android Auto node ids). */
    val listState: StateFlow<RadioListState> = listFlow.asStateFlow()

    /** True while a [refresh] asked for by the user is running (pull to refresh). */
    val refreshing: StateFlow<Boolean> = refreshingState.asStateFlow()

    init {
        scope.launch { watch() }
    }

    /** Reloads the stations now (pull-to-refresh, "Riprova", a source switch). Fire-and-forget. */
    fun refresh() {
        scope.launch {
            refreshingState.value = true
            try {
                val source = activeSourceNow()
                if (source != null && source.capabilities.radio) load(source).await()
                customList = safeCustomFromSettings() ?: customList
                publish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Radio refresh failed", e)
            } finally {
                refreshingState.value = false
            }
        }
    }

    /**
     * Reloads the active server's stations in the background only when the cached list is stale (a screen that
     * shows the stations calls it when it opens). Fire-and-forget, no spinner.
     */
    fun ensureFresh() {
        scope.launch { allStations() }
    }

    /**
     * Every station (active server's, then custom), from the cache when there is one (stale included, reloaded in the
     * background); otherwise the first load is awaited for at most [ANSWER_WAIT_MS].
     */
    suspend fun allStations(): List<RadioStation> = safely(emptyList()) {
        val source = activeSourceNow()
        val server = if (source != null) serverStations(source, ANSWER_WAIT_MS, acceptStale = true) else emptyList()
        RadioLists.combine(server, customStations())
    }

    /** The station [stationId] of [sourceId], or null when unknown. */
    suspend fun find(sourceId: String, stationId: String): RadioStation? = safely(null) {
        if (sourceId == CUSTOM_RADIO_SOURCE_ID) return@safely customStations().firstOrNull { it.id == stationId }
        val source = sourceFor(sourceId) ?: return@safely null
        entries[sourceId]?.stations?.firstOrNull { it.id == stationId }
            ?: serverStations(source, LOOKUP_WAIT_MS, acceptStale = false).firstOrNull { it.id == stationId }
    }

    /**
     * What to queue when the station [stationId] of [sourceId] is played alone: its list (the one the user saw it in)
     * starting from it. Null when the station is unknown.
     */
    suspend fun queueFor(sourceId: String, stationId: String): RadioQueue? = safely(null) {
        RadioLists.queueFrom(listFor(sourceId), sourceId, stationId)
            ?: find(sourceId, stationId)?.let { RadioQueue(listOf(it), 0) }
    }

    /**
     * The list a station of [sourceId] is shown in: [allStations] for the active server and the custom stations,
     * otherwise that server's stations followed by the custom ones (a queue or an Android Auto id that outlived a
     * source switch).
     */
    suspend fun listFor(sourceId: String): List<RadioStation> = safely(emptyList()) {
        if (sourceId == CUSTOM_RADIO_SOURCE_ID) return@safely allStations()
        if (activeSourceNow()?.id == sourceId) return@safely allStations()
        val source = sourceFor(sourceId) ?: return@safely emptyList()
        RadioLists.combine(serverStations(source, LOOKUP_WAIT_MS, acceptStale = true), customStations())
    }

    // ---------------------------------------------------------------------------------------------------------
    // Watching the active source and the custom stations

    private suspend fun watch() {
        val custom = settings.flow.map { it.customRadios }.distinctUntilChanged()
        combine(sources.active, custom) { source, list -> source to list }.collectLatest { (source, list) ->
            val previous = activeSource
            val switched = previous != null && previous !== source
            activeSource = source
            val customChanged = customList != list
            customList = list
            publish()
            if (source.capabilities.radio) {
                val entry = entries[source.id]
                if (switched || entry == null || entry.shouldReload(now())) load(source)
            }
            if (customChanged) schedulePreResolve()
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Loading

    /**
     * The stations of [source]: the cached list when fresh (or, with [acceptStale], whatever is cached, reloading in
     * the background), otherwise a load awaited for at most [waitMs] (then whatever is cached, possibly nothing).
     */
    private suspend fun serverStations(source: MusicSource, waitMs: Long, acceptStale: Boolean): List<RadioStation> {
        if (!source.capabilities.radio) return emptyList()
        val now = now()
        val entry = entries[source.id]
        if (entry != null && (entry.isFresh(now) || entry.inBackoff(now))) return entry.stations
        val job = load(source)
        if (entry != null && acceptStale && entry.loadedAt != null) return entry.stations
        withTimeoutOrNull(waitMs) { job.await() }
        return entries[source.id]?.stations.orEmpty()
    }

    /** Starts (or joins) a load of [source]'s stations in [scope]; it survives the caller's cancellation. */
    private fun load(source: MusicSource): Deferred<Unit> = synchronized(lock) {
        inFlight[source.id]?.takeIf { it.isActive }?.let { return it }
        val job = scope.async {
            val result = try {
                Result.success(withTimeout(LOAD_TIMEOUT_MS) { source.getRadioStations() })
            } catch (e: CancellationException) {
                // Our own timeout counts as a failure; a cancelled scope is rethrown.
                if (e is TimeoutCancellationException) Result.failure(e) else throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            val now = now()
            val previous = entries[source.id] ?: RadioServerEntry.EMPTY
            entries[source.id] = result.fold(
                onSuccess = { previous.loaded(RadioLists.cleanServerStations(source.id, it), now) },
                onFailure = { error ->
                    Log.w(TAG, "No radio stations from ${source.id}: ${error.message}")
                    previous.failed(now)
                },
            )
            publish()
            schedulePreResolve()
        }
        inFlight[source.id] = job
        job.invokeOnCompletion { synchronized(lock) { if (inFlight[source.id] === job) inFlight.remove(source.id) } }
        job
    }

    /** Publishes the current list in [stations] and [listState]. */
    private fun publish() = synchronized(lock) {
        val source = activeSource
        val custom = customList
        val radioSource = source?.takeIf { it.capabilities.radio }
        val entry = radioSource?.let { entries[it.id] }
        val state = RadioListState(
            sourceId = source?.id,
            sourceName = source?.name,
            serverStations = entry?.stations.orEmpty(),
            customStations = custom.orEmpty(),
            loaded = custom != null && source != null && (radioSource == null || entry != null),
        )
        listFlow.value = state
        stationsState.value = state.stations
    }

    /** Resolves the published stations' streams in the background, a few at a time, skipping cached ones. */
    private fun schedulePreResolve() {
        val resolver = resolver ?: return
        val todo = listFlow.value.stations
            .distinctBy { it.streamUrl }
            .filterNot { resolver.isResolved(it.streamUrl) }
        if (todo.isEmpty()) return
        synchronized(lock) {
            preResolveJob?.cancel()
            preResolveJob = scope.launch {
                todo.chunked(PRE_RESOLVE_PARALLELISM).forEach { chunk ->
                    coroutineScope { chunk.map { station -> async { resolver.resolve(station) } }.awaitAll() }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Helpers

    /** The active source, waiting briefly for the settings on a cold start; null when they never came. */
    private suspend fun activeSourceNow(): MusicSource? =
        withTimeoutOrNull(SETTINGS_WAIT_MS) { sources.activeSource() } ?: activeSource ?: sources.active.value

    /** The configured source [sourceId] (any server, not only the active one), or null. */
    private suspend fun sourceFor(sourceId: String): MusicSource? =
        withTimeoutOrNull(SETTINGS_WAIT_MS) { sources.awaitReady() }?.let { sources.get(sourceId) }

    private suspend fun customStations(): List<RadioStation> =
        customList ?: safeCustomFromSettings().orEmpty()

    private suspend fun safeCustomFromSettings(): List<RadioStation>? = try {
        withTimeoutOrNull(SETTINGS_WAIT_MS) { settings.current().customRadios }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Runs [block], turning any failure (not cancellation) into [fallback]. */
    private inline fun <T> safely(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Radio lookup failed", e)
        fallback
    }

    private fun now(): Long = System.nanoTime() / 1_000_000L

    private companion object {
        const val TAG = "RadioRepository"

        /** [allStations] never waits longer than this for a server (voice queries call it first). */
        const val ANSWER_WAIT_MS = 2_000L

        /** [find] / [queueFor] of a station not in the cache: how long a load is awaited. */
        const val LOOKUP_WAIT_MS = 6_000L

        /** A cold start waits at most this long for the settings (the active source, "Le mie radio"). */
        const val SETTINGS_WAIT_MS = 2_000L

        /** A server's station request is given up after this long (it then counts as a failure). */
        const val LOAD_TIMEOUT_MS = 20_000L

        /** Streams resolved at once in the background. */
        const val PRE_RESOLVE_PARALLELISM = 4
    }
}
