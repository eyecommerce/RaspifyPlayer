package com.raspify.player.ui.radio

import com.raspify.player.data.radio.RadioPlaylists
import java.net.URI
import java.util.Locale

/*
 * Pure helpers of the radio screens (no Android classes): the station editor's validation and small labels. Unit-tested
 * on the JVM.
 */

/** What is wrong with the station name typed in the editor. */
enum class RadioNameError {
    /** Empty (or only spaces). */
    MISSING,

    /** Longer than [RadioEditValidation.MAX_NAME_LENGTH]. */
    TOO_LONG,
}

/** What is wrong with the stream address typed in the editor. */
enum class RadioUrlError {
    /** Empty (or only spaces). */
    MISSING,

    /** It does not start with `http://` or `https://`. */
    NOT_HTTP,

    /** It starts like a web address but is not one (no host, spaces...). */
    INVALID,
}

/**
 * The validation errors of the station editor; null fields are valid.
 *
 * @property name problem with the name.
 * @property url problem with the stream address.
 */
data class RadioFormErrors(val name: RadioNameError? = null, val url: RadioUrlError? = null) {
    /** True when the station can be saved. */
    val isValid: Boolean get() = name == null && url == null
}

/** Validation of the station editor ("Le mie radio"). */
object RadioEditValidation {
    /** Longest station name accepted. */
    const val MAX_NAME_LENGTH = 80

    /** The errors of [name] and [url] as typed (spaces around them are ignored). */
    fun validate(name: String, url: String): RadioFormErrors = RadioFormErrors(name = nameError(name), url = urlError(url))

    /** The problem with [name], or null when it is fine. */
    fun nameError(name: String): RadioNameError? {
        val clean = name.trim()
        return when {
            clean.isEmpty() -> RadioNameError.MISSING
            clean.length > MAX_NAME_LENGTH -> RadioNameError.TOO_LONG
            else -> null
        }
    }

    /** The problem with [url], or null when it is a valid http(s) address. */
    fun urlError(url: String): RadioUrlError? {
        val clean = url.trim()
        if (clean.isEmpty()) return RadioUrlError.MISSING
        val lower = clean.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return RadioUrlError.NOT_HTTP
        return if (RadioPlaylists.isHttpUrl(clean)) null else RadioUrlError.INVALID
    }
}

/**
 * A short label for a stream address: its host (`stream.example.com`), or the address itself when it has none.
 */
fun radioHostLabel(url: String): String {
    val clean = url.trim()
    val host = try {
        URI(clean).host
    } catch (_: Exception) {
        null
    }
    return host?.removePrefix("www.")?.takeIf { it.isNotEmpty() } ?: clean
}

/** A stable hue (0 until 360) for a station tile, derived from [name] (case and spaces ignored). */
fun radioTileHue(name: String): Float {
    val key = name.trim().lowercase(Locale.ROOT)
    var hash = 0
    for (c in key) hash = hash * 31 + c.code
    return Math.floorMod(hash, 360).toFloat()
}
