package com.raspify.player.ui.util

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import com.raspify.player.R
import com.raspify.player.data.source.SourceException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * A clear Italian message for showing this error to the user.
 *
 * A [SourceException] (also when it is the cause) already carries an Italian message, which is used as is;
 * without a message its [SourceException.Reason] picks a standard text. Common network exceptions map to a
 * connectivity message, anything else to a generic "unexpected error" text. Never exposes stack traces or
 * English exception messages.
 */
fun Throwable.toUserMessage(resources: Resources): String {
    val sourceError = this as? SourceException ?: cause as? SourceException
    if (sourceError != null) {
        val message = sourceError.message
        return if (!message.isNullOrBlank()) message else resources.getString(sourceError.reason.messageRes())
    }
    val res = when (this) {
        is UnknownHostException, is ConnectException, is NoRouteToHostException, is SocketTimeoutException ->
            R.string.ui_error_network
        is SecurityException -> R.string.ui_error_permission
        else -> R.string.ui_error_generic
    }
    return resources.getString(res)
}

/** Composable shortcut for [toUserMessage] using the current resources. */
@Composable
fun Throwable.toUserMessage(): String = toUserMessage(LocalResources.current)

/**
 * True when the error means "the app may not read the on-device music": a [SourceException] with reason
 * [SourceException.Reason.PERMISSION] (the local source without READ_MEDIA_AUDIO) or a [SecurityException].
 * Screens use it to show `AudioPermissionPrompt` instead of a plain error.
 */
val Throwable.isPermissionError: Boolean
    get() = (this as? SourceException)?.reason == SourceException.Reason.PERMISSION || this is SecurityException

/**
 * True when the load failed only because the audio permission was missing when it started: the local source checks
 * the permission first and then fails with a PERMISSION [SourceException] without a cause. Once the permission is
 * granted, such a load can simply be retried. A permission error with a cause (a [SecurityException] thrown while
 * reading, with the permission granted) is not included: retrying it automatically could fail the same way forever.
 */
val Throwable.isMissingPermission: Boolean
    get() = (this as? SourceException)?.let { it.reason == SourceException.Reason.PERMISSION && it.cause == null } == true

@StringRes
private fun SourceException.Reason.messageRes(): Int = when (this) {
    SourceException.Reason.NETWORK -> R.string.ui_error_network
    SourceException.Reason.AUTH -> R.string.ui_error_auth
    SourceException.Reason.NOT_FOUND -> R.string.ui_error_not_found
    SourceException.Reason.PERMISSION -> R.string.ui_error_permission
    SourceException.Reason.SERVER -> R.string.ui_error_server
    SourceException.Reason.PARSE -> R.string.ui_error_parse
    SourceException.Reason.UNKNOWN -> R.string.ui_error_generic
}
