package com.raspify.player.data.source.subsonic

import com.raspify.player.data.prefs.ServerConfig
import com.raspify.player.data.source.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Low-level Subsonic HTTP client: performs a REST call and returns its validated `subsonic-response`.
 *
 * - Every call runs on [Dispatchers.IO] and is cancelled at the OkHttp level when the calling coroutine is
 *   cancelled (e.g. the user leaves a screen, or Android Auto abandons a browse request).
 * - Every failure surfaces as a [SourceException] with an Italian message (see SubsonicErrors.kt).
 * - If a server answers error 30 ("server must upgrade"), the client adopts the protocol version the
 *   server reports and retries once, so older servers (Airsonic speaks 1.15.0) keep working.
 */
internal class SubsonicClient(
    private val config: ServerConfig,
    private val http: OkHttpClient,
) {
    /** URL builder shared with [SubsonicSource.streamUrl], so stream URLs use the negotiated version. */
    val urls = SubsonicUrls(config)

    /**
     * Calls the REST [method] with [params] and returns the `subsonic-response` object.
     * Throws [SourceException] unless the server reports `status="ok"`.
     */
    suspend fun request(method: String, params: List<Pair<String, String>> = emptyList()): JSONObject {
        var response = fetchResponse(method, params)
        if (!response.isOk() && adoptServerVersion(response)) response = fetchResponse(method, params)
        if (!response.isOk()) throw subsonicError(response, config.legacyAuth)
        return response
    }

    /**
     * Downloads cover art. Returns null when the server has no image for [coverArtId] (HTTP 404 or a
     * Subsonic error document instead of an image); throws [SourceException] for connectivity, credential
     * and other transient problems, so callers do not remember a missing cover that may exist later.
     */
    suspend fun coverArt(coverArtId: String, sizePx: Int): ByteArray? {
        val params = buildList {
            add("id" to coverArtId)
            if (sizePx > 0) add("size" to sizePx.toString())
        }
        return execute(urls.endpoint("getCoverArt", params)) { readImage(it) }
    }

    /** Performs one call and returns the `subsonic-response`, failed or not (failures are mapped later). */
    private suspend fun fetchResponse(method: String, params: List<Pair<String, String>>): JSONObject =
        execute(urls.endpoint(method, params)) { response ->
            val body = response.body.string()
            if (response.isSuccessful) {
                parseSubsonicResponse(body)
            } else {
                // Some servers pair an HTTP error status with a regular Subsonic error document: prefer it.
                subsonicErrorDocumentOrNull(body) ?: throw httpError(response.code)
            }
        }

    private fun readImage(response: Response): ByteArray? {
        val body = response.body
        if (!response.isSuccessful) {
            if (response.code == 404) return null
            val document = subsonicErrorDocumentOrNull(runCatching { body.string() }.getOrNull())
            return if (document != null) coverArtError(document) else throw httpError(response.code)
        }
        val bytes = body.bytes()
        if (bytes.isEmpty()) return null
        if (body.contentType()?.type == "image" || !looksLikeTextDocument(bytes)) return bytes

        // A text document instead of an image: a Subsonic error reply, or something that is not the server
        // at all (e.g. a captive portal page), which must not be remembered as "no cover".
        val text = bytes.decodeToString()
        val document = subsonicErrorDocumentOrNull(text)
        return when {
            document != null -> coverArtError(document)
            text.contains("subsonic-response") -> null // XML/OK document without an image
            else -> throw notSubsonicError()
        }
    }

    /** Not-found and other content errors mean "no cover" (null); credential and version errors are thrown. */
    private fun coverArtError(document: JSONObject): ByteArray? {
        val error = subsonicError(document, config.legacyAuth)
        if (document.errorCode() == SubsonicErrorCode.SERVER_TOO_OLD) {
            adoptServerVersion(document)
            throw error
        }
        if (error.reason == SourceException.Reason.AUTH) throw error
        return null
    }

    /**
     * Error 30 means our protocol version is newer than the server's. Adopts the version the server
     * reports (every Subsonic response carries it) and returns true when a retry makes sense.
     */
    private fun adoptServerVersion(response: JSONObject): Boolean {
        if (response.errorCode() != SubsonicErrorCode.SERVER_TOO_OLD) return false
        val serverVersion = response.str("version")?.takeIf { VERSION_PATTERN.matches(it) } ?: return false
        if (serverVersion == urls.apiVersion) return false
        urls.apiVersion = serverVersion
        return true
    }

    /**
     * Executes a GET of [url] on [Dispatchers.IO] and hands the response to [handle] (which may block to
     * read the body). Cancelling the calling coroutine cancels the OkHttp call, which unblocks the I/O
     * thread immediately. Any failure is rethrown as a [SourceException].
     */
    private suspend fun <T> execute(url: HttpUrl, handle: (Response) -> T): T = coroutineScope {
        val call = http.newCall(Request.Builder().url(url).get().build())
        val outcome = async(Dispatchers.IO) { runCatching { call.execute().use(handle) } }
        val result = try {
            outcome.await()
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
        result.getOrElse { throw it.toSourceException() }
    }

    private companion object {
        val VERSION_PATTERN = Regex("""\d+\.\d+(\.\d+)?""")

        /** True when [bytes] start (after whitespace) like a JSON or XML/HTML document rather than an image. */
        fun looksLikeTextDocument(bytes: ByteArray): Boolean {
            for (i in 0 until minOf(bytes.size, 64)) {
                when (bytes[i].toInt().toChar()) {
                    ' ', '\t', '\r', '\n' -> continue
                    '{', '<' -> return true
                    else -> return false
                }
            }
            return false
        }
    }
}
