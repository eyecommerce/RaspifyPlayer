@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.session.SessionError
import com.raspify.player.R
import com.raspify.player.data.source.SourceException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

/**
 * A play request (set/add media items, playback resumption) that cannot be satisfied.
 * [message] is user readable (Italian); [sessionErrorCode] is a [SessionError] code.
 */
class PlayRequestException(
    override val message: String,
    val sessionErrorCode: Int = SessionError.ERROR_BAD_VALUE,
    cause: Throwable? = null,
) : Exception(message, cause)

/** A failure translated for the user: a short [title], an optional [detail] line and the matching [SessionError] code. */
internal data class FailureText(val title: String, val detail: String?, val sessionErrorCode: Int) {
    /** A [SessionError] carrying [title], sent to controllers (Android Auto shows it as a message). */
    fun toSessionError(): SessionError = SessionError(sessionErrorCode, title)
}

/** Maps any failure from sources or the resolver to clear Italian text. */
internal fun describeFailure(context: Context, error: Throwable): FailureText = when (error) {
    is PlayRequestException -> FailureText(error.message, null, error.sessionErrorCode)
    is SourceException -> when (error.reason) {
        SourceException.Reason.NETWORK -> FailureText(
            context.getString(R.string.playback_error_unreachable),
            error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.playback_error_unreachable_detail),
            SessionError.ERROR_IO,
        )
        SourceException.Reason.AUTH -> FailureText(
            context.getString(R.string.playback_error_auth),
            context.getString(R.string.playback_error_auth_detail),
            SessionError.ERROR_PERMISSION_DENIED,
        )
        SourceException.Reason.PERMISSION -> FailureText(
            context.getString(R.string.playback_error_permission),
            null,
            SessionError.ERROR_PERMISSION_DENIED,
        )
        SourceException.Reason.NOT_FOUND -> FailureText(
            context.getString(R.string.playback_error_not_found),
            error.message?.takeIf { it.isNotBlank() },
            SessionError.ERROR_BAD_VALUE,
        )
        SourceException.Reason.SERVER,
        SourceException.Reason.PARSE,
        SourceException.Reason.UNKNOWN,
        -> FailureText(
            context.getString(R.string.playback_error_server),
            error.message?.takeIf { it.isNotBlank() },
            SessionError.ERROR_IO,
        )
    }
    is IOException -> FailureText(
        context.getString(R.string.playback_error_unreachable),
        context.getString(R.string.playback_error_unreachable_detail),
        SessionError.ERROR_IO,
    )
    else -> FailureText(context.getString(R.string.playback_error_generic), null, SessionError.ERROR_UNKNOWN)
}

/**
 * The Italian message for a player error ([PlaybackException.errorCode]). The phone UI shows it, and so does every
 * other controller (Android Auto, Bluetooth) through [SessionPlayer]: ExoPlayer's own messages are technical
 * English ("Source error").
 */
@StringRes
internal fun playbackErrorMessageRes(errorCode: Int): Int = when (errorCode) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
    -> R.string.connection_error_network

    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    -> R.string.connection_error_server

    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> R.string.connection_error_not_found

    in PARSING_AND_DECODING_ERROR_CODES -> R.string.connection_error_format

    else -> R.string.connection_error_playback
}

/** What a player error means for the song that was playing, and so how [PlaybackService] recovers from it. */
internal enum class PlaybackFailure {
    /**
     * The phone has no working connection, or the server does not answer: the song itself is fine, and so is every
     * other song of the same server. Wait, then load it again where it stopped.
     */
    CONNECTIVITY,

    /** The server answered with a 5xx status: usually temporary (a reverse proxy while the server restarts). */
    SERVER,

    /** This song cannot be played (refused, missing, unsupported or corrupt file): the next one may work. */
    TRACK,

    /**
     * A live stream (HLS radio) fell behind its live window, after a dropout or a long pause: restart at the live
     * edge (`seekToDefaultPosition`, then `prepare`).
     */
    LIVE_WINDOW,

    /** Anything else (audio output, unexpected failures): stop and show the error. */
    OTHER,
}

/** Classifies [error] (see [PlaybackFailure]). */
internal fun PlaybackException.failureKind(): PlaybackFailure =
    classifyPlaybackFailure(errorCode, httpStatusOf(this), hasNetworkCause(this))

/**
 * [errorCode] is the [PlaybackException] code, [httpStatus] the status of the server's answer when it was refused
 * (null otherwise), and [networkCause] tells whether the failure comes from the socket itself (no route, connection
 * reset or timed out, unknown host).
 */
internal fun classifyPlaybackFailure(errorCode: Int, httpStatus: Int?, networkCause: Boolean): PlaybackFailure =
    when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        -> PlaybackFailure.CONNECTIVITY

        // Some read failures of a stream arrive without a specific code: only a socket failure means "no network".
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
            if (networkCause) PlaybackFailure.CONNECTIVITY else PlaybackFailure.TRACK

        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            if (httpStatus != null && httpStatus in 500..599) PlaybackFailure.SERVER else PlaybackFailure.TRACK

        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> PlaybackFailure.LIVE_WINDOW

        in SOURCE_ERROR_CODES -> PlaybackFailure.TRACK

        else -> PlaybackFailure.OTHER
    }

/**
 * True when [error] comes from a read-only cache source that found a hole it cannot fill (Media3's
 * `PlaceholderDataSource`, the upstream of the download route and of a stream-cache copy at another quality): the
 * cached data disappeared during playback, e.g. the playing song's download was removed. The song is fine; loading
 * it again picks a new route (streaming).
 */
internal fun isCacheOnlyReadFailure(error: Throwable): Boolean = causes(error).any {
    it is IOException && it.message?.startsWith(PLACEHOLDER_SOURCE_MESSAGE) == true
}

/** The start of `PlaceholderDataSource.open`'s IOException message (Media3 1.11.1, checked with javap). */
private const val PLACEHOLDER_SOURCE_MESSAGE = "PlaceholderDataSource"

/** The HTTP status the server refused the stream with, if that is what happened. */
private fun httpStatusOf(error: Throwable): Int? =
    causes(error).firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }

private fun hasNetworkCause(error: Throwable): Boolean = causes(error).any {
    it is SocketException || it is SocketTimeoutException || it is UnknownHostException
}

/** [error] and its causes, outermost first (bounded, in case of a cause cycle). */
private fun causes(error: Throwable): Sequence<Throwable> =
    generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(MAX_CAUSE_DEPTH)

private const val MAX_CAUSE_DEPTH = 16

/** Source errors: I/O (2xxx), container parsing (3xxx) and decoding (4xxx). */
private val SOURCE_ERROR_CODES = PlaybackException.ERROR_CODE_IO_UNSPECIFIED..4999

/** PlaybackException codes 3xxx (container/manifest parsing) and 4xxx (decoding). */
private val PARSING_AND_DECODING_ERROR_CODES = 3000..4999

/**
 * Runs [block] and captures any failure in a [Result], except coroutine cancellation which is rethrown
 * (unlike [runCatching], which would swallow it).
 */
internal inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
