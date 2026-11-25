package com.raspify.player.data.source.subsonic

import com.raspify.player.data.prefs.ServerConfig
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.source.SourceException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/**
 * Builds Subsonic REST URLs (`<base>/rest/<method>.view?...`) with authentication parameters.
 *
 * Pure: no I/O and no Android dependencies, so it is safe to call from [SubsonicSource.streamUrl] on any
 * thread and easy to unit test. Token auth uses the stable per-server salt from [ServerConfig.salt], so the
 * same song or cover always yields the same URL (good for HTTP caches and for ExoPlayer cache keys).
 */
internal class SubsonicUrls(private val config: ServerConfig) {

    /**
     * Protocol version sent as `v`. Starts at [API_VERSION]; [SubsonicClient] lowers it to the version a
     * server reports when that server rejects ours as too new (error 30, e.g. Airsonic at 1.15.0).
     */
    @Volatile
    var apiVersion: String = API_VERSION

    private val baseUrl: HttpUrl? by lazy { normalizeBaseUrl(config.url).toHttpUrlOrNull() }

    /** Credentials never change for a given [ServerConfig], so the auth parameters are computed once. */
    private val credentials: List<Pair<String, String>> by lazy {
        if (config.legacyAuth) {
            listOf("p" to "enc:" + hex(config.password.toByteArray(Charsets.UTF_8)))
        } else {
            val salt = config.salt.ifBlank { FALLBACK_SALT }
            listOf("t" to subsonicToken(config.password, salt), "s" to salt)
        }
    }

    /** URL of the REST [method] with [params] followed by the authentication parameters. */
    fun endpoint(method: String, params: List<Pair<String, String>> = emptyList()): HttpUrl {
        val builder = requireBaseUrl().newBuilder()
            .addPathSegment("rest")
            .addPathSegment("$method.view")
        params.forEach { (name, value) -> builder.addQueryParameter(name, value) }
        builder.addQueryParameter("u", config.username)
        builder.addQueryParameter("v", apiVersion)
        builder.addQueryParameter("c", CLIENT_NAME)
        builder.addQueryParameter("f", "json")
        credentials.forEach { (name, value) -> builder.addQueryParameter(name, value) }
        return builder.build()
    }

    /**
     * Streaming URL for [songId]. `maxBitRate` is only sent when a limit is set and `format` only when a
     * transcoding format is requested, so "original quality" streams the untouched file.
     * See [withStreamQuality] to move an existing URL to another quality.
     */
    fun stream(songId: String, quality: StreamQuality): String =
        endpoint(STREAM_METHOD, listOf("id" to songId) + qualityParams(quality)).toString()

    private fun requireBaseUrl(): HttpUrl = baseUrl ?: throw SourceException(
        "Indirizzo del server non valido: \"${config.url}\"",
        SourceException.Reason.UNKNOWN,
    )

    companion object {
        /** Highest protocol version we speak; servers that are older answer error 30 and we adapt. */
        const val API_VERSION = "1.16.1"

        /** Value of the `c` (client name) parameter. */
        const val CLIENT_NAME = "Raspify"

        /** Only used if a stored config somehow lacks a salt; keeps URLs stable within the process. */
        private const val FALLBACK_SALT = "r4sp1fy"
    }
}

private const val STREAM_METHOD = "stream"
private const val PARAM_MAX_BIT_RATE = "maxBitRate"
private const val PARAM_FORMAT = "format"
private val QUALITY_PARAMS = listOf(PARAM_MAX_BIT_RATE, PARAM_FORMAT)

/** The quality parameters of a stream URL: none for the original file. */
private fun qualityParams(quality: StreamQuality): List<Pair<String, String>> = buildList {
    if (quality.maxBitRateKbps > 0) add(PARAM_MAX_BIT_RATE to quality.maxBitRateKbps.toString())
    quality.format?.trim()?.takeIf { it.isNotEmpty() }?.let { add(PARAM_FORMAT to it) }
}

/**
 * [url], a stream URL built by [SubsonicUrls.stream], with its quality parameters replaced by those of [quality]
 * (exactly as [SubsonicUrls.stream] would write them). Everything else, the authentication parameters included, is
 * kept: the token does not depend on the other parameters.
 *
 * Returns [url] itself when it already asks for [quality], or when it is not a Subsonic stream URL at all (a local
 * `content://` URI, anything unparseable). Pure, so it is safe on any thread.
 */
internal fun withStreamQuality(url: String, quality: StreamQuality): String {
    val parsed = url.toHttpUrlOrNull() ?: return url
    if (parsed.pathSegments.lastOrNull() != "$STREAM_METHOD.view") return url
    val wanted = qualityParams(quality).toMap()
    if (QUALITY_PARAMS.all { name -> parsed.queryParameterValues(name) == listOfNotNull(wanted[name]) }) return url
    val builder = parsed.newBuilder()
    QUALITY_PARAMS.forEach { builder.removeAllQueryParameters(it) }
    wanted.forEach { (name, value) -> builder.addQueryParameter(name, value) }
    return builder.build().toString()
}

/**
 * Normalizes a user-typed server address into a base URL: trims it, adds a scheme when none is given (`http://` for a
 * host of the local network, `https://` otherwise: see [defaultSchemeFor]), and strips trailing slashes and a trailing
 * `/rest` (people often paste the API endpoint itself).
 *
 * Examples: `"192.168.1.10:4533/"` -> `"http://192.168.1.10:4533"`,
 * `"music.example.com"` -> `"https://music.example.com"`,
 * `"https://music.example.com/navidrome/rest/"` -> `"https://music.example.com/navidrome"`.
 */
internal fun normalizeBaseUrl(raw: String): String {
    var url = raw.trim()
    if (url.isEmpty()) return url
    if (!url.contains("://")) url = "${defaultSchemeFor(url)}://$url"
    url = url.trimEnd('/')
    // Only strip "/rest" when it is a path segment, never the host itself (e.g. "http://rest").
    val hostStart = url.indexOf("://") + 3
    if (url.endsWith("/rest", ignoreCase = true) && url.length - "/rest".length > hostStart) {
        url = url.dropLast("/rest".length).trimEnd('/')
    }
    return url
}

/** Subsonic token: lowercase hex MD5 of `password + salt` (API 1.13.0+). */
internal fun subsonicToken(password: String, salt: String): String =
    hex(MessageDigest.getInstance("MD5").digest((password + salt).toByteArray(Charsets.UTF_8)))

private fun hex(bytes: ByteArray): String {
    val digits = "0123456789abcdef"
    val out = StringBuilder(bytes.size * 2)
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        out.append(digits[v ushr 4]).append(digits[v and 0x0F])
    }
    return out.toString()
}
