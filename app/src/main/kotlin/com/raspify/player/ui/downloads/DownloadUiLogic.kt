package com.raspify.player.ui.downloads

import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.core.model.Song
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.data.downloads.DownloadedSong
import com.raspify.player.data.downloads.DownloadsRepository
import kotlin.math.roundToInt

/*
 * Pure logic of the downloads UI (no Android or Compose types), so it can be unit tested on the JVM:
 * the per-song badge, the aggregate state of an album or playlist, the Downloads screen sections and the
 * Italian byte sizes.
 */

/** What a song's [DownloadIndicator] shows. */
sealed interface SongDownloadBadge {
    /** Not downloaded, failed or a local song: nothing is shown. */
    data object None : SongDownloadBadge

    /** Completely downloaded: a check. */
    data object Done : SongDownloadBadge

    /**
     * Queued or downloading: a progress ring.
     *
     * @property progress 0..1, or null when unknown (queued, or a transcoded download without a length): the ring
     *   is then indeterminate.
     */
    data class Active(val progress: Float?) : SongDownloadBadge
}

/** True when [song] can be downloaded at all: server songs only, never the on-device library. */
fun isDownloadable(song: Song): Boolean = song.sourceId != LOCAL_SOURCE_ID && song.sourceId.isNotBlank()

/**
 * The badge of one song from its download entry (null = not in the index). The progress is rounded to whole percents,
 * so a row recomposes at most once per percent.
 */
fun songDownloadBadge(entry: DownloadedSong?): SongDownloadBadge = when (entry?.state) {
    null, DownloadState.FAILED -> SongDownloadBadge.None
    DownloadState.COMPLETED -> SongDownloadBadge.Done
    DownloadState.QUEUED -> SongDownloadBadge.Active(progress = null)
    DownloadState.DOWNLOADING -> SongDownloadBadge.Active(progress = quantizedProgress(entry.progress))
}

/** [progress] clamped to 0..1 and rounded to 1 %, or null when nothing is known yet (0, negative or NaN). */
internal fun quantizedProgress(progress: Float): Float? {
    if (progress.isNaN() || progress <= 0f) return null
    val percent = (progress.coerceAtMost(1f) * 100f).roundToInt()
    return if (percent <= 0) null else percent / 100f
}

/** The aggregate download state of a list of songs (an album or a playlist). */
enum class ListDownloadStatus {
    /** Nothing downloaded or downloading (failed downloads count as not downloaded). */
    NONE,

    /** Some songs are downloaded, nothing is in progress. */
    PARTIAL,

    /** At least one song is queued or downloading. */
    DOWNLOADING,

    /** Every downloadable song is downloaded. */
    COMPLETE,
}

/**
 * Summary of a list's downloads, behind the "Scarica" action of album and playlist pages.
 *
 * @property status the aggregate state.
 * @property total downloadable songs in the list (server songs, each counted once); 0 hides the action.
 * @property completed songs completely downloaded.
 * @property active songs queued or downloading.
 * @property failed songs whose download failed.
 * @property progress overall progress 0..1 (completed songs plus the running ones' progress), rounded to 1 %; null
 *   when nothing is known yet (the ring is then indeterminate).
 */
data class ListDownloadSummary(
    val status: ListDownloadStatus,
    val total: Int,
    val completed: Int,
    val active: Int,
    val failed: Int,
    val progress: Float?,
)

/**
 * Summarizes the downloads of [songs] from the repository's [downloads] map (keyed by [DownloadsRepository.keyOf]).
 * Local songs are ignored and a song listed twice (playlists allow it) is counted once.
 */
fun summarizeListDownloads(songs: List<Song>, downloads: Map<String, DownloadedSong>): ListDownloadSummary {
    var total = 0
    var completed = 0
    var active = 0
    var failed = 0
    var running = 0f
    val seen = HashSet<String>(songs.size * 2)
    for (song in songs) {
        if (!isDownloadable(song)) continue
        val key = DownloadsRepository.keyOf(song.sourceId, song.id)
        if (!seen.add(key)) continue
        total++
        val entry = downloads[key] ?: continue
        when (entry.state) {
            DownloadState.COMPLETED -> completed++
            DownloadState.FAILED -> failed++
            DownloadState.QUEUED -> active++
            DownloadState.DOWNLOADING -> {
                active++
                val p = entry.progress
                if (!p.isNaN() && p > 0f) running += p.coerceAtMost(1f)
            }
        }
    }
    val status = when {
        total == 0 -> ListDownloadStatus.NONE
        active > 0 -> ListDownloadStatus.DOWNLOADING
        completed == total -> ListDownloadStatus.COMPLETE
        completed > 0 -> ListDownloadStatus.PARTIAL
        else -> ListDownloadStatus.NONE
    }
    val progress = if (total == 0) null else quantizedProgress((completed + running) / total)
    return ListDownloadSummary(status, total, completed, active, failed, progress)
}

/**
 * The songs of [songs] whose download state is one of [states] (null in [states] = not in the index), server songs
 * only, each once, in list order. For example the songs still to download are
 * `songsInStates(songs, map, setOf(null, DownloadState.FAILED))`.
 */
fun songsInStates(
    songs: List<Song>,
    downloads: Map<String, DownloadedSong>,
    states: Set<DownloadState?>,
): List<Song> {
    val seen = HashSet<String>()
    return songs.filter { song ->
        if (!isDownloadable(song)) return@filter false
        val key = DownloadsRepository.keyOf(song.sourceId, song.id)
        seen.add(key) && downloads[key]?.state in states
    }
}

/** States of songs that a "Scarica" tap downloads: not in the index, or failed (the repository re-queues those). */
val STATES_TO_DOWNLOAD: Set<DownloadState?> = setOf(null, DownloadState.FAILED)

/** States of songs that "Interrompi" removes: still waiting or downloading (completed ones are kept). */
val STATES_IN_PROGRESS: Set<DownloadState?> = setOf(DownloadState.QUEUED, DownloadState.DOWNLOADING)

/**
 * The Downloads screen content.
 *
 * @property active downloading first, then queued, oldest first (roughly the queue order).
 * @property failed most recent first.
 * @property completed most recently downloaded first.
 * @property completedBytes the size of the completed downloads.
 */
data class DownloadsOverview(
    val active: List<DownloadedSong>,
    val failed: List<DownloadedSong>,
    val completed: List<DownloadedSong>,
    val completedBytes: Long,
) {
    /** True when there is nothing at all. */
    val isEmpty: Boolean get() = active.isEmpty() && failed.isEmpty() && completed.isEmpty()
}

/** Splits and orders the repository's downloads for the Downloads screen. */
fun downloadsOverview(downloads: Map<String, DownloadedSong>): DownloadsOverview {
    val active = ArrayList<DownloadedSong>()
    val failed = ArrayList<DownloadedSong>()
    val completed = ArrayList<DownloadedSong>()
    var bytes = 0L
    for (entry in downloads.values) {
        when (entry.state) {
            DownloadState.QUEUED, DownloadState.DOWNLOADING -> active += entry
            DownloadState.FAILED -> failed += entry
            DownloadState.COMPLETED -> {
                completed += entry
                if (entry.bytes > 0L) bytes += entry.bytes
            }
        }
    }
    active.sortWith(
        compareBy<DownloadedSong> { if (it.state == DownloadState.DOWNLOADING) 0 else 1 }
            .thenBy { it.updatedAt }
            .thenBy { it.song.title.lowercase() },
    )
    failed.sortWith(compareByDescending<DownloadedSong> { it.updatedAt }.thenBy { it.song.title.lowercase() })
    completed.sortWith(compareByDescending<DownloadedSong> { it.updatedAt }.thenBy { it.song.title.lowercase() })
    return DownloadsOverview(active, failed, completed, bytes)
}

/** The number of completed downloads in [downloads]. */
fun completedCount(downloads: Map<String, DownloadedSong>): Int =
    downloads.values.count { it.state == DownloadState.COMPLETED }

private val BYTE_UNITS = arrayOf("B", "KB", "MB", "GB", "TB")

/**
 * A size the Italian way, in binary units: `"512 B"`, `"12 KB"`, `"1,2 GB"`, `"350 MB"`, `"1 GB"`. One decimal (with a
 * comma) below 10 units, none above; a trailing ",0" is dropped. Negative sizes read as `"0 B"`.
 */
fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    if (bytes < 1024L) return "$bytes B"
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < BYTE_UNITS.lastIndex) {
        value /= 1024.0
        unit++
    }
    // Rounding may reach the next unit ("1023,96 KB" -> "1024 KB"): move up instead.
    if (value >= 10.0 && Math.round(value) >= 1024L && unit < BYTE_UNITS.lastIndex) {
        value /= 1024.0
        unit++
    }
    val text = if (value < 10.0) {
        val tenths = Math.round(value * 10.0)
        if (tenths >= 100L) {
            "10"
        } else {
            val whole = tenths / 10L
            val decimal = tenths % 10L
            if (decimal == 0L) "$whole" else "$whole,$decimal"
        }
    } else {
        Math.round(value).toString()
    }
    return "$text ${BYTE_UNITS[unit]}"
}

/** A stream cache size from Settings in MB: `"500 MB"`, `"1 GB"`, `"5 GB"`. */
fun formatCacheSizeMb(megabytes: Int): String = formatBytes(megabytes.coerceAtLeast(0).toLong() * 1024L * 1024L)
