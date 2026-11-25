package com.raspify.player.data.radio

import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import com.raspify.player.core.model.RadioStation

/**
 * Pure list logic of [RadioRepository]: cleaning a server's stations, the order stations are shown in (the server's
 * first, then "Le mie radio") and what playing one of them queues. Unit-tested on the JVM.
 */
internal object RadioLists {

    /**
     * [raw] (a server's answer) as stations of [sourceId]: names and URLs trimmed, entries without an id, a name or an
     * http(s) stream dropped, and only the first of several stations with the same id kept.
     */
    fun cleanServerStations(sourceId: String, raw: List<RadioStation>): List<RadioStation> {
        val seen = HashSet<String>()
        return raw.mapNotNull { station ->
            val id = station.id.trim()
            val name = station.name.trim()
            val url = station.streamUrl.trim()
            if (id.isEmpty() || name.isEmpty() || !RadioPlaylists.isHttpUrl(url) || !seen.add(id)) {
                null
            } else {
                RadioStation(
                    id = id,
                    sourceId = sourceId,
                    name = name,
                    streamUrl = url,
                    homePageUrl = station.homePageUrl?.trim()?.takeIf(RadioPlaylists::isHttpUrl),
                )
            }
        }
    }

    /** The list shown to the user: [server] stations first, then [custom] ones; a repeated station is kept once. */
    fun combine(server: List<RadioStation>, custom: List<RadioStation>): List<RadioStation> {
        val seen = HashSet<Pair<String, String>>()
        return (server + custom).filter { seen.add(it.sourceId to it.id) }
    }

    /** What playing [stationId] of [sourceId] from [list] queues: the whole list, starting at it; null when absent. */
    fun queueFrom(list: List<RadioStation>, sourceId: String, stationId: String): RadioQueue? {
        val index = list.indexOfFirst { it.sourceId == sourceId && it.id == stationId }
        return if (index < 0) null else RadioQueue(list, index)
    }

    /** True for the user's own stations ("Le mie radio"). */
    fun isCustom(station: RadioStation): Boolean = station.sourceId == CUSTOM_RADIO_SOURCE_ID
}

/**
 * What [RadioRepository] remembers of one server's stations.
 *
 * @property stations the last list that loaded (kept when a later load fails: a station's stream rarely lives on the
 *   music server, so it may still play).
 * @property loadedAt when [stations] loaded (monotonic ms), null when no load ever succeeded.
 * @property failedAt when the last load failed, null when it succeeded.
 */
internal data class RadioServerEntry(
    val stations: List<RadioStation>,
    val loadedAt: Long?,
    val failedAt: Long?,
) {
    /** True while [stations] are recent enough to be used without asking the server again. */
    fun isFresh(now: Long): Boolean = failedAt == null && loadedAt != null && now - loadedAt < FRESH_MS

    /** True shortly after a failed load: do not ask the server again yet. */
    fun inBackoff(now: Long): Boolean = failedAt != null && now - failedAt < FAILURE_BACKOFF_MS

    /** True when a (background) reload is due. */
    fun shouldReload(now: Long): Boolean = !isFresh(now) && !inBackoff(now)

    /** The entry after a successful load of [list] at [now]. */
    fun loaded(list: List<RadioStation>, now: Long): RadioServerEntry = RadioServerEntry(list, now, null)

    /** The entry after a failed load at [now]: the previous stations stay. */
    fun failed(now: Long): RadioServerEntry = copy(failedAt = now)

    companion object {
        /** A server's station list is reused this long. */
        const val FRESH_MS = 5 * 60_000L

        /** After a failure (server offline, call not implemented) the server is not asked again for this long. */
        const val FAILURE_BACKOFF_MS = 3 * 60_000L

        /** Nothing loaded yet. */
        val EMPTY = RadioServerEntry(emptyList(), loadedAt = null, failedAt = null)
    }
}
