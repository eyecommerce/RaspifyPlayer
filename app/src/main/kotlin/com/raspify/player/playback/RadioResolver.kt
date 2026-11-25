package com.raspify.player.playback

import android.util.Log
import androidx.media3.common.MimeTypes
import com.raspify.player.core.model.RadioStation
import com.raspify.player.data.radio.RadioPlaylists
import com.raspify.player.data.radio.RadioStreamKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * A station's stream as the player should open it.
 *
 * @property url the stream (or HLS playlist) URL to play.
 * @property mimeType `androidx.media3.common.MimeTypes.APPLICATION_M3U8` when the stream is HLS but its URL path does
 *   not end in `.m3u8` (ExoPlayer otherwise picks the source type from the URL alone and would read HLS as a
 *   progressive stream); null in every other case.
 */
data class RadioStream(val url: String, val mimeType: String? = null)

/** Outcome of [RadioResolver.check] ("Prova" in the station editor). */
sealed interface RadioCheckResult {
    /** The stream answered with audio (or an HLS playlist): it should play. [stream] is what the player would open. */
    data class Works(val stream: RadioStream) : RadioCheckResult

    /** The stream cannot be played; [reason] says why, [httpCode] is the HTTP status for [RadioCheckFailure.HTTP]. */
    data class Fails(val reason: RadioCheckFailure, val httpCode: Int? = null) : RadioCheckResult
}

/** Why a stream check failed (each maps to one Italian message in the editor). */
enum class RadioCheckFailure {
    /** The address is not a valid http(s) URL. */
    INVALID_URL,

    /** The host name does not exist (or there is no network to look it up). */
    UNKNOWN_HOST,

    /** The connection was refused or nothing answered in time. */
    UNREACHABLE,

    /** The secure (https) connection could not be set up. */
    TLS,

    /** The server answered with an HTTP error status. */
    HTTP,

    /** The address is a web page, not an audio stream. */
    NOT_AUDIO,

    /** A playlist without any playable stream in it. */
    EMPTY_PLAYLIST,

    /** Anything else. */
    OTHER,
}

/**
 * Turns a station's stream URL into something ExoPlayer can play:
 *  - a URL whose path clearly names a direct stream (`.mp3`, `.aac`, `.ogg`...) or an HLS playlist (`.m3u8`) comes
 *    back without any network access;
 *  - `.pls` / `.m3u` URLs, and URLs that say nothing (Icecast's `/stream`), are fetched once with a strict budget
 *    ([FETCH_BUDGET_MS], at most [MAX_BODY_BYTES] read): an `audio/x-scpls` or `audio/x-mpegurl` playlist is parsed to
 *    its first http(s) stream (one nested playlist is followed), an HLS playlist behind any URL is returned as is
 *    with `MimeTypes.APPLICATION_M3U8` when its path does not end in `.m3u8`, and an audio answer means the URL itself
 *    is the stream.
 *
 * Results are kept in a process-wide cache (the companion object; [SUCCESS_TTL_MS] for resolutions,
 * [FAILURE_TTL_MS] for failures, which mean "play the URL as is"), because the service builds a new resolver per
 * instance and the editor's "Prova" another one, and a radio queue resolves every station of its list before
 * playing. An expired resolution is still served for up to [STALE_MS] more (a `.pls` target or an Icecast URL almost
 * never changes within hours) while one background refresh per URL replaces it, so starting a station does not wait
 * for the network again for every station of its list.
 *
 * Main-safe (network on [Dispatchers.IO]); [resolve] never throws (cancellation is rethrown). The result is saved with
 * the queue ([SavedItem.streamUri], [SavedItem.streamMimeType]) and reused on resumption without resolving again.
 *
 * @param http the app's OkHttp client (a derived client with a call timeout is built from it; they share the pool).
 */
class RadioResolver(private val http: OkHttpClient) {

    /** Playlist fetches: the whole call (connect, headers, body) within [FETCH_BUDGET_MS]. */
    private val fetchClient: OkHttpClient by lazy {
        http.newBuilder().callTimeout(FETCH_BUDGET_MS, TimeUnit.MILLISECONDS).build()
    }

    /** "Prova": a little more time, since the user is waiting for an answer rather than for music. */
    private val checkClient: OkHttpClient by lazy {
        http.newBuilder().callTimeout(CHECK_BUDGET_MS, TimeUnit.MILLISECONDS).build()
    }

    /** The stream to hand to the player for [station]. Never throws; on any failure the URL as the station gave it. */
    suspend fun resolve(station: RadioStation): RadioStream = resolveUrl(station.streamUrl)

    /** As [resolve], for a bare stream URL. */
    suspend fun resolveUrl(streamUrl: String): RadioStream {
        val url = streamUrl.trim()
        cache.get(url)?.let { return it }
        cache.getStale(url)?.let { stale ->
            refreshInBackground(url)
            return stale
        }
        return resolveAndCache(url)
    }

    /** Resolves [url] afresh and caches the outcome (a failure as "play it as is"). Never throws but cancellation. */
    private suspend fun resolveAndCache(url: String): RadioStream {
        val result = try {
            Result.success(resolveFresh(url, fetchClient))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        return result.fold(
            onSuccess = { stream ->
                cache.put(url, stream, SUCCESS_TTL_MS, staleForMs = STALE_MS)
                stream
            },
            onFailure = { error ->
                Log.w(TAG, "Could not resolve $url, playing it as is: ${error.message}")
                val fallback = RadioStream(url)
                cache.put(url, fallback, FAILURE_TTL_MS)
                fallback
            },
        )
    }

    /** One refresh of an expired resolution at a time per URL, in the process-wide [refreshScope]. */
    private fun refreshInBackground(url: String) {
        if (!refreshing.add(url)) return
        refreshScope.launch {
            try {
                resolveAndCache(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Background refresh of $url failed", e)
            } finally {
                refreshing.remove(url)
            }
        }
    }

    /** True when [streamUrl] has a cached resolution that is still valid (pre-resolution skips it). */
    fun isResolved(streamUrl: String): Boolean = cache.get(streamUrl.trim()) != null

    /**
     * "Prova" for the station editor: resolves [streamUrl] afresh (playlists included, ignoring the cache) and opens
     * the resulting stream briefly to see whether audio comes back. Main-safe, bounded (about [CHECK_BUDGET_MS] per
     * request), never throws except for cancellation.
     */
    suspend fun check(streamUrl: String): RadioCheckResult {
        val url = streamUrl.trim()
        if (!RadioPlaylists.isHttpUrl(url)) return RadioCheckResult.Fails(RadioCheckFailure.INVALID_URL)
        return try {
            val stream = resolveFresh(url, checkClient)
            val result = probeStream(stream)
            if (result is RadioCheckResult.Works) cache.put(url, stream, SUCCESS_TTL_MS, staleForMs = STALE_MS)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failureOf(e)
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Resolution

    /** Resolves [url] without the cache; throws on failure. */
    private suspend fun resolveFresh(url: String, client: OkHttpClient, depth: Int = 0): RadioStream {
        if (!RadioPlaylists.isHttpUrl(url)) throw ResolveException(RadioCheckFailure.INVALID_URL)
        val urlKind = RadioPlaylists.kindFromUrl(url)
        when (urlKind) {
            RadioStreamKind.HLS, RadioStreamKind.DIRECT -> return RadioStream(url)
            else -> Unit
        }
        val doc = fetch(client, url)
        // Audio came back: the URL itself is the stream.
        val text = doc.text ?: return RadioStream(url)
        if (RadioPlaylists.isHls(text)) return hlsStream(url)
        val kind = RadioPlaylists.sniff(text).takeIf { it == RadioStreamKind.PLS || it == RadioStreamKind.M3U }
            ?: doc.typeKind.takeIf { it == RadioStreamKind.PLS || it == RadioStreamKind.M3U }
            ?: urlKind.takeIf { it == RadioStreamKind.PLS || it == RadioStreamKind.M3U }
            ?: throw ResolveException(RadioCheckFailure.NOT_AUDIO)
        val entry = RadioPlaylists.entries(text, kind, doc.finalUrl).firstOrNull()
            ?: RadioPlaylists.entries(text, if (kind == RadioStreamKind.PLS) RadioStreamKind.M3U else RadioStreamKind.PLS, doc.finalUrl)
                .firstOrNull()
            ?: throw ResolveException(RadioCheckFailure.EMPTY_PLAYLIST)
        return when (RadioPlaylists.kindFromUrl(entry)) {
            // A playlist that points to another playlist (it happens with "tune in" links): follow it once.
            RadioStreamKind.PLS, RadioStreamKind.M3U ->
                if (depth < MAX_NESTING) resolveFresh(entry, client, depth + 1) else RadioStream(entry)
            else -> RadioStream(entry)
        }
    }

    private fun hlsStream(url: String): RadioStream =
        RadioStream(url, if (RadioPlaylists.hasHlsExtension(url)) null else MimeTypes.APPLICATION_M3U8)

    /**
     * What [url] answers, read on [Dispatchers.IO]: the playlist text, or null text when the answer is audio. The
     * call is cancelled with the calling coroutine.
     */
    private suspend fun fetch(client: OkHttpClient, url: String): FetchedDocument {
        val request = try {
            Request.Builder().url(url).header("Accept", "*/*").get().build()
        } catch (_: IllegalArgumentException) {
            throw ResolveException(RadioCheckFailure.INVALID_URL)
        }
        return onIo(client, request) { response ->
            if (!response.isSuccessful) throw ResolveException(RadioCheckFailure.HTTP, response.code)
            val contentType = response.header("Content-Type")
            val typeKind = RadioPlaylists.kindFromContentType(contentType)
            val finalUrl = response.request.url.toString()
            if (typeKind == RadioStreamKind.DIRECT) {
                FetchedDocument(text = null, typeKind = typeKind, finalUrl = finalUrl)
            } else {
                val text = readTextOrNull(response.body.byteStream())
                FetchedDocument(text = text, typeKind = typeKind, finalUrl = finalUrl)
            }
        }
    }

    /**
     * "Prova": opens [stream] and reads its first bytes. Audio (an audio/video type, or binary bytes) or an HLS
     * playlist means it works; an HTML page or other text does not.
     */
    private suspend fun probeStream(stream: RadioStream): RadioCheckResult {
        val request = try {
            Request.Builder().url(stream.url).header("Accept", "*/*").get().build()
        } catch (_: IllegalArgumentException) {
            return RadioCheckResult.Fails(RadioCheckFailure.INVALID_URL)
        }
        return onIo(checkClient, request) { response ->
            if (!response.isSuccessful) return@onIo RadioCheckResult.Fails(RadioCheckFailure.HTTP, response.code)
            val typeKind = RadioPlaylists.kindFromContentType(response.header("Content-Type"))
            if (typeKind == RadioStreamKind.DIRECT) return@onIo RadioCheckResult.Works(stream)
            val head = readHead(response.body.byteStream())
            when {
                head.isEmpty() -> RadioCheckResult.Fails(RadioCheckFailure.NOT_AUDIO)
                !RadioPlaylists.looksLikeText(head) -> RadioCheckResult.Works(stream)
                RadioPlaylists.isHls(head.decodeToString()) ->
                    RadioCheckResult.Works(if (stream.mimeType == null) hlsStream(stream.url) else stream)
                else -> RadioCheckResult.Fails(RadioCheckFailure.NOT_AUDIO)
            }
        }
    }

    /**
     * Executes [request] on [Dispatchers.IO] and hands the response to [handle] (closed afterwards). Cancelling the
     * caller cancels the call, which unblocks the I/O thread at once.
     */
    private suspend fun <T> onIo(client: OkHttpClient, request: Request, handle: (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        val outcome = async(Dispatchers.IO) { runCatching { call.execute().use(handle) } }
        val result = try {
            outcome.await()
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
        result.getOrThrow()
    }

    private fun failureOf(error: Throwable): RadioCheckResult.Fails {
        var e: Throwable? = error
        while (e != null) {
            when (e) {
                is ResolveException -> return RadioCheckResult.Fails(e.reason, e.httpCode)
                is UnknownHostException -> return RadioCheckResult.Fails(RadioCheckFailure.UNKNOWN_HOST)
                is SSLException -> return RadioCheckResult.Fails(RadioCheckFailure.TLS)
                is ConnectException, is InterruptedIOException ->
                    return RadioCheckResult.Fails(RadioCheckFailure.UNREACHABLE)
            }
            e = e.cause
        }
        return RadioCheckResult.Fails(if (error is IOException) RadioCheckFailure.UNREACHABLE else RadioCheckFailure.OTHER)
    }

    /** A failure with a reason, thrown inside the resolution and mapped by [failureOf]. */
    private class ResolveException(val reason: RadioCheckFailure, val httpCode: Int? = null) :
        IOException("Radio stream not resolvable: $reason${httpCode?.let { " ($it)" } ?: ""}")

    /** One fetched URL: [text] is the playlist text, or null when the answer was audio. */
    private class FetchedDocument(val text: String?, val typeKind: RadioStreamKind, val finalUrl: String)

    companion object {
        private const val TAG = "RadioResolver"

        /** Whole budget of one playlist fetch (connect, headers and body). */
        const val FETCH_BUDGET_MS = 3_000L

        /** Budget of each request of "Prova". */
        const val CHECK_BUDGET_MS = 8_000L

        /** At most this much of a playlist is read; longer answers are cut (a playlist is a few hundred bytes). */
        const val MAX_BODY_BYTES = 64 * 1024

        /** A resolved station is trusted this long. */
        const val SUCCESS_TTL_MS = 30 * 60_000L

        /**
         * A station that could not be resolved is played as is for this long before trying again: long enough that
         * an unreachable host does not cost a full fetch budget at every station start.
         */
        const val FAILURE_TTL_MS = 5 * 60_000L

        /** How long after it expired a resolution may still be served while it is refreshed in the background. */
        const val STALE_MS = 24 * 60 * 60_000L

        /** Playlists pointing to playlists: how many extra levels are followed. */
        private const val MAX_NESTING = 1

        /** Process-wide: shared by the service's resolver, the editor's and the repository's pre-resolution. */
        private val cache = RadioResolutionCache()

        /** Background refreshes of stale resolutions; process-wide like [cache], never cancelled. */
        private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** URLs being refreshed in the background. */
        private val refreshing: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /**
         * Reads the start of a response: null when it is audio (binary bytes), otherwise its text, at most
         * [MAX_BODY_BYTES] (a cut playlist still has its first entries).
         */
        internal fun readTextOrNull(input: InputStream): String? {
            val buffer = ByteArray(MAX_BODY_BYTES)
            var size = 0
            var decided = false
            while (size < buffer.size) {
                val n = try {
                    input.read(buffer, size, buffer.size - size)
                } catch (e: IOException) {
                    // A timeout after the first bytes: decide with what arrived.
                    if (size == 0) throw e else -1
                }
                if (n < 0) break
                size += n
                if (!decided && size >= RadioPlaylists.SNIFF_BYTES) {
                    if (!RadioPlaylists.looksLikeText(buffer, size)) return null
                    decided = true
                }
            }
            if (size == 0) return ""
            if (!decided && !RadioPlaylists.looksLikeText(buffer, size)) return null
            return String(buffer, 0, size, Charsets.UTF_8)
        }

        /** The first bytes of a stream (up to [RadioPlaylists.SNIFF_BYTES]), for "Prova". */
        private fun readHead(input: InputStream): ByteArray {
            val buffer = ByteArray(RadioPlaylists.SNIFF_BYTES)
            var size = 0
            while (size < buffer.size) {
                val n = input.read(buffer, size, buffer.size - size)
                if (n < 0) break
                size += n
            }
            return buffer.copyOf(size)
        }
    }
}

/**
 * A small thread-safe cache of station resolutions with a time to live per entry, bounded to [maxEntries] (expired
 * entries go first, then the oldest).
 *
 * @param maxEntries most entries kept.
 * @param clock milliseconds of a monotonic clock (tests pass their own).
 */
internal class RadioResolutionCache(
    private val maxEntries: Int = 256,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Entry(val stream: RadioStream, val expiresAt: Long, val storedAt: Long, val staleUntil: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** The cached stream for [url], or null when there is none or it expired. */
    fun get(url: String): RadioStream? {
        val entry = entries[url] ?: return null
        val now = clock()
        if (now >= entry.expiresAt) {
            if (now >= entry.staleUntil) entries.remove(url, entry)
            return null
        }
        return entry.stream
    }

    /**
     * The stream for [url] when its entry expired but may still be served stale (see [put]'s `staleForMs`), or null.
     * A fresh entry is not returned here: ask [get] first.
     */
    fun getStale(url: String): RadioStream? {
        val entry = entries[url] ?: return null
        val now = clock()
        if (now < entry.expiresAt) return null
        if (now >= entry.staleUntil) {
            entries.remove(url, entry)
            return null
        }
        return entry.stream
    }

    /** Stores [stream] for [url] for [ttlMs], then servable stale (by [getStale]) for [staleForMs] more. */
    fun put(url: String, stream: RadioStream, ttlMs: Long, staleForMs: Long = 0L) {
        val now = clock()
        val expiresAt = now + ttlMs
        entries[url] = Entry(stream, expiresAt, now, expiresAt + staleForMs.coerceAtLeast(0L))
        if (entries.size > maxEntries) trim(now)
    }

    /** Number of entries, expired ones included (tests). */
    val size: Int get() = entries.size

    @Synchronized
    private fun trim(now: Long) {
        entries.entries.removeIf { it.value.expiresAt <= now }
        while (entries.size > maxEntries) {
            val oldest = entries.entries.minByOrNull { it.value.storedAt } ?: break
            entries.remove(oldest.key, oldest.value)
        }
    }
}
