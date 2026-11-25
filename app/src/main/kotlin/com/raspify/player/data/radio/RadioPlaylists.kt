package com.raspify.player.data.radio

import java.net.URI
import java.util.Locale

/**
 * What a station URL (or the document behind it) turned out to be, as far as [RadioPlaylists] can tell.
 */
enum class RadioStreamKind {
    /** A Shoutcast/Winamp `.pls` playlist (`[playlist]`, `File1=...`). */
    PLS,

    /** A plain `.m3u` playlist: one stream URL per line, `#` comments. */
    M3U,

    /** An HLS playlist (`.m3u8`, `#EXT-X-` tags): ExoPlayer plays it natively. */
    HLS,

    /** A direct audio stream (Icecast/Shoutcast, a file): played as is. */
    DIRECT,

    /** Cannot tell without looking at what the server sends. */
    UNKNOWN,
}

/**
 * Pure helpers that recognize and parse internet radio playlists for stream URL resolution:
 * `.pls`, `.m3u` and HLS. No I/O and no Android classes, so everything here is unit-tested on the JVM.
 *
 * The parsers are lenient: a byte order mark, Windows or old Mac line ends, mixed-case keys, quotes around values,
 * comments and garbage lines are tolerated. Only absolute http(s) URLs come out; relative entries are resolved
 * against the playlist's own URL.
 */
object RadioPlaylists {

    /** Bytes of a response looked at to decide whether it is text (a playlist) or audio. */
    const val SNIFF_BYTES = 512

    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "aac", "aacp", "adts", "ogg", "oga", "opus", "flac", "m4a", "mp4", "wav", "webm", "mka", "wma",
    )

    private val PLS_TYPES = setOf("audio/x-scpls", "audio/scpls", "application/pls+xml", "application/pls")

    /** Served for both plain m3u and HLS: the body decides. */
    private val M3U_TYPES = setOf(
        "audio/x-mpegurl", "audio/mpegurl", "audio/mpeg-url", "application/x-mpegurl", "application/mpegurl",
        "application/vnd.apple.mpegurl", "application/vnd.apple.mpegurl.audio", "audio/m3u", "audio/x-m3u",
    )

    private val PLS_FILE_KEY = Regex("""^file(\d+)$""", RegexOption.IGNORE_CASE)

    /**
     * The kind suggested by [url]'s path alone (query and fragment ignored, case-insensitive): `.pls`, `.m3u`,
     * `.m3u8`, a known audio file extension, or [RadioStreamKind.UNKNOWN] (e.g. Icecast's `/stream`).
     */
    fun kindFromUrl(url: String): RadioStreamKind {
        val path = pathOf(url) ?: return RadioStreamKind.UNKNOWN
        val name = path.substringAfterLast('/')
        val ext = name.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
        return when {
            ext == "m3u8" -> RadioStreamKind.HLS
            ext == "m3u" -> RadioStreamKind.M3U
            ext == "pls" -> RadioStreamKind.PLS
            ext in AUDIO_EXTENSIONS -> RadioStreamKind.DIRECT
            else -> RadioStreamKind.UNKNOWN
        }
    }

    /** True when [url]'s path ends in `.m3u8`, so ExoPlayer recognizes it as HLS without a MIME type. */
    fun hasHlsExtension(url: String): Boolean = kindFromUrl(url) == RadioStreamKind.HLS

    /**
     * The kind suggested by an HTTP `Content-Type` ([contentType], parameters allowed). Playlist types give
     * [RadioStreamKind.PLS] or [RadioStreamKind.M3U] (an `mpegurl` may still be HLS: look at the body); audio and video
     * types give [RadioStreamKind.DIRECT]; text, `application/octet-stream`, anything else or nothing give
     * [RadioStreamKind.UNKNOWN].
     */
    fun kindFromContentType(contentType: String?): RadioStreamKind {
        val type = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (type.isNullOrEmpty()) return RadioStreamKind.UNKNOWN
        return when {
            type in PLS_TYPES -> RadioStreamKind.PLS
            type in M3U_TYPES -> RadioStreamKind.M3U
            type.startsWith("audio/") || type.startsWith("video/") || type == "application/ogg" -> RadioStreamKind.DIRECT
            else -> RadioStreamKind.UNKNOWN
        }
    }

    /**
     * True when the first bytes of a response ([bytes], the first [length] of them) look like text rather than
     * compressed audio: no NUL or other control characters besides tabs and line ends. Audio frames (MP3, AAC, Ogg)
     * contain such bytes almost at once.
     */
    fun looksLikeText(bytes: ByteArray, length: Int = bytes.size): Boolean {
        val end = minOf(length, bytes.size, SNIFF_BYTES)
        if (end <= 0) return false
        for (i in 0 until end) {
            val b = bytes[i].toInt() and 0xFF
            if (b < 0x09 || b in 0x0E..0x1F || b == 0x0B || b == 0x0C || b == 0x7F) return false
        }
        return true
    }

    /**
     * The kind of a playlist document from its [text]: [RadioStreamKind.HLS] when it carries `#EXT-X-` tags,
     * [RadioStreamKind.PLS] for `[playlist]` or `FileN=` entries, [RadioStreamKind.M3U] for `#EXTM3U` or a URL line,
     * otherwise [RadioStreamKind.UNKNOWN] (an HTML page, an error message...).
     */
    fun sniff(text: String): RadioStreamKind {
        val lines = lines(text)
        if (lines.isEmpty()) return RadioStreamKind.UNKNOWN
        if (lines.any { it.startsWith("#EXT-X-", ignoreCase = true) }) return RadioStreamKind.HLS
        val first = lines.first()
        if (first.equals("[playlist]", ignoreCase = true)) return RadioStreamKind.PLS
        if (first.startsWith("#EXTM3U", ignoreCase = true)) return RadioStreamKind.M3U
        if (lines.any { PLS_FILE_KEY.matches(it.substringBefore('=').trim()) && it.contains('=') }) {
            return RadioStreamKind.PLS
        }
        if (first.startsWith("<")) return RadioStreamKind.UNKNOWN
        if (lines.any { !it.startsWith("#") && isHttpUrl(it) }) return RadioStreamKind.M3U
        return RadioStreamKind.UNKNOWN
    }

    /** True when [text] is an HLS playlist (it has `#EXT-X-` tags), whatever its URL or MIME type said. */
    fun isHls(text: String): Boolean = lines(text).any { it.startsWith("#EXT-X-", ignoreCase = true) }

    /**
     * The stream URLs of a `.pls` document, in `FileN` order (file order for equal numbers): absolute http(s) URLs
     * only, relative entries resolved against [baseUrl]. Other keys (`TitleN`, `Length`, `NumberOfEntries`,
     * `Version`) and garbage are ignored.
     */
    fun parsePls(text: String, baseUrl: String? = null): List<String> {
        data class Entry(val number: Int, val order: Int, val url: String)
        val entries = ArrayList<Entry>()
        lines(text).forEachIndexed { order, line ->
            val eq = line.indexOf('=')
            if (eq <= 0) return@forEachIndexed
            val match = PLS_FILE_KEY.matchEntire(line.substring(0, eq).trim()) ?: return@forEachIndexed
            val number = match.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE
            val url = absoluteHttpUrl(unquote(line.substring(eq + 1).trim()), baseUrl) ?: return@forEachIndexed
            entries += Entry(number, order, url)
        }
        return entries.sortedWith(compareBy<Entry> { it.number }.thenBy { it.order }).map { it.url }.distinct()
    }

    /**
     * The stream URLs of a plain `.m3u` document, in order: every line that is not blank and not a `#` comment or
     * directive, resolved against [baseUrl], kept when it is an absolute http(s) URL.
     */
    fun parseM3u(text: String, baseUrl: String? = null): List<String> =
        lines(text)
            .asSequence()
            .filterNot { it.startsWith("#") }
            .mapNotNull { absoluteHttpUrl(unquote(it), baseUrl) }
            .distinct()
            .toList()

    /** The entries of [text] read as [kind] ([RadioStreamKind.PLS] or [RadioStreamKind.M3U]); empty for the rest. */
    fun entries(text: String, kind: RadioStreamKind, baseUrl: String? = null): List<String> = when (kind) {
        RadioStreamKind.PLS -> parsePls(text, baseUrl)
        RadioStreamKind.M3U -> parseM3u(text, baseUrl)
        else -> emptyList()
    }

    /** True when [value] is an absolute http or https URL with a host. */
    fun isHttpUrl(value: String): Boolean {
        val uri = parseUri(value.trim()) ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()
    }

    // ---------------------------------------------------------------------------------------------------------

    /** U+FEFF, built from its code point so the source holds no invisible character. */
    private val BYTE_ORDER_MARK: String = Char(0xFEFF).toString()

    /** Trimmed non-empty lines of [text], without a leading byte order mark; any line end style. */
    private fun lines(text: String): List<String> =
        text.removePrefix(BYTE_ORDER_MARK)
            .split("\r\n", "\n", "\r")
            .map { it.trim().removePrefix(BYTE_ORDER_MARK).trim() }
            .filter { it.isNotEmpty() }

    private fun unquote(value: String): String {
        if (value.length >= 2) {
            val first = value.first()
            if ((first == '"' || first == '\'') && value.last() == first) return value.substring(1, value.length - 1).trim()
        }
        return value
    }

    /** [value] as an absolute http(s) URL (resolved against [baseUrl] when relative), or null. */
    private fun absoluteHttpUrl(value: String, baseUrl: String?): String? {
        if (value.isEmpty() || value.any { it.isWhitespace() }) return null
        if (isHttpUrl(value)) return value
        val uri = parseUri(value) ?: return null
        // Another absolute scheme (rtsp, mms, file...) is not something we can play.
        if (uri.scheme != null) return null
        val base = baseUrl?.let(::parseUri)?.takeIf { isHttpUrl(baseUrl) } ?: return null
        val resolved = runCatching { base.resolve(uri).toString() }.getOrNull() ?: return null
        return resolved.takeIf(::isHttpUrl)
    }

    private fun pathOf(url: String): String? {
        val uri = parseUri(url.trim())
        if (uri != null) return uri.rawPath
        // Not a valid URI (e.g. spaces): fall back to a plain cut at the query or fragment.
        return url.trim().substringBefore('#').substringBefore('?').takeIf { it.isNotEmpty() }
    }

    private fun parseUri(value: String): URI? = try {
        URI(value)
    } catch (_: Exception) {
        null
    }
}
