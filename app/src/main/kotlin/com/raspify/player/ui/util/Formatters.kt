package com.raspify.player.ui.util

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import com.raspify.player.R

/**
 * Track time for players and song rows: `"3:45"`, `"12:07"`, `"1:02:03"` (hours only when needed).
 * Negative values are shown as `"0:00"`.
 */
fun formatTrackTime(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    val ss = seconds.toString().padStart(2, '0')
    return if (hours > 0L) "$hours:${minutes.toString().padStart(2, '0')}:$ss" else "$minutes:$ss"
}

/**
 * Total length of an album or playlist, rounded to the minute: `"1 h 12 min"`, `"2 h"`, `"45 min"`,
 * `"< 1 min"`. Returns an empty string for zero/unknown durations, so it can go straight into [joinMeta].
 */
fun formatTotalDuration(resources: Resources, durationMs: Long): String {
    if (durationMs <= 0L) return ""
    val totalMinutes = (durationMs + 30_000L) / 60_000L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> resources.getString(R.string.ui_duration_hours_minutes, hours, minutes)
        hours > 0L -> resources.getString(R.string.ui_duration_hours, hours)
        minutes > 0L -> resources.getString(R.string.ui_duration_minutes, minutes)
        else -> resources.getString(R.string.ui_duration_less_than_minute)
    }
}

/** Composable shortcut for [formatTotalDuration] using the current resources. */
@Composable
fun formatTotalDuration(durationMs: Long): String = formatTotalDuration(LocalResources.current, durationMs)

/** `"1 brano"`, `"12 brani"`. */
fun songCountText(resources: Resources, count: Int): String =
    resources.getQuantityString(R.plurals.ui_song_count, count, count)

/** Composable shortcut for [songCountText] using the current resources. */
@Composable
fun songCountText(count: Int): String = songCountText(LocalResources.current, count)

/** `"1 album"`, `"3 album"`. */
fun albumCountText(resources: Resources, count: Int): String =
    resources.getQuantityString(R.plurals.ui_album_count, count, count)

/** Composable shortcut for [albumCountText] using the current resources. */
@Composable
fun albumCountText(count: Int): String = albumCountText(LocalResources.current, count)

/**
 * Joins the non-blank [parts] with `" • "`, for subtitle and meta lines such as
 * `joinMeta(artist, year?.toString(), songCountText(n), formatTotalDuration(ms))`.
 */
fun joinMeta(vararg parts: String?): String =
    parts.filterNot { it.isNullOrBlank() }.joinToString(separator = " • ")
