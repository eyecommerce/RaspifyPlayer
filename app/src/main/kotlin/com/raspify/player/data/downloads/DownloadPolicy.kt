@file:OptIn(UnstableApi::class)

package com.raspify.player.data.downloads

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.scheduler.Requirements
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.core.model.Song

/*
 * The pure rules of the download engine (no Android, no I/O), kept apart so they can be unit tested.
 */

/**
 * The app's view of a Media3 `Download.state`: queued, stopped and restarting are all "QUEUED"; REMOVING (and any
 * state Media3 may add) is null, meaning the entry leaves the downloads map.
 */
internal fun downloadStateOf(mediaState: Int): DownloadState? = when (mediaState) {
    Download.STATE_QUEUED, Download.STATE_STOPPED, Download.STATE_RESTARTING -> DownloadState.QUEUED
    Download.STATE_DOWNLOADING -> DownloadState.DOWNLOADING
    Download.STATE_COMPLETED -> DownloadState.COMPLETED
    Download.STATE_FAILED -> DownloadState.FAILED
    else -> null
}

/**
 * Progress 0..1 for the UI: 1 when completed; otherwise Media3's percentage when known. `percentDownloaded` is
 * `C.PERCENTAGE_UNSET` (-1) while the length is unknown, the normal case for a transcode (no Content-Length): that is
 * 0, never a negative value.
 */
internal fun downloadProgressOf(state: DownloadState, percentDownloaded: Float): Float = when {
    state == DownloadState.COMPLETED -> 1f
    percentDownloaded.isNaN() || percentDownloaded < 0f -> 0f
    else -> (percentDownloaded / 100f).coerceIn(0f, 1f)
}

/** The download manager's requirements for the "Scarica solo con Wi-Fi" setting. */
internal fun downloadRequirementsFor(wifiOnly: Boolean): Int =
    if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK

/** Only server songs can be downloaded: never local files, never radio. */
internal fun isDownloadableSong(song: Song): Boolean =
    song.id.isNotEmpty() && song.sourceId.isNotEmpty() &&
        song.sourceId != LOCAL_SOURCE_ID && song.sourceId != CUSTOM_RADIO_SOURCE_ID

/** True for an http(s) URL (a download URI must be one: local `content://` URIs are never downloaded). */
internal fun isHttpUrl(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

/** What `download()` does with a song, given what the download index already holds for it. */
internal enum class DownloadSubmit {
    /** Not in the index: add a new request. */
    NEW,

    /** Already queued, running or completed: nothing to do. */
    SKIP,

    /** Failed, same raw URL as before: re-add the stored request, which resumes from the bytes already cached. */
    RESUME,

    /**
     * Failed, and either the URL changed (new quality or credentials) or the stream is a transcode: delete what was
     * cached and download from scratch, so two encodings never meet in one entry.
     */
    RESTART,
}

/**
 * Decides how to (re)submit a download: [existingState] is the index's `Download.state` (null when absent),
 * [existingUrl] its stored URI and [newUrl] the URI built now.
 */
internal fun downloadSubmitFor(existingState: Int?, existingUrl: String?, newUrl: String): DownloadSubmit = when {
    existingState == null -> DownloadSubmit.NEW
    existingState == Download.STATE_REMOVING -> DownloadSubmit.RESTART
    existingState != Download.STATE_FAILED -> DownloadSubmit.SKIP
    existingUrl == newUrl && streamQualityTag(newUrl) == QUALITY_TAG_RAW -> DownloadSubmit.RESUME
    else -> DownloadSubmit.RESTART
}

/** The completed songs of [sourceId], most recently downloaded first. */
internal fun completedSongsOf(entries: Collection<DownloadedSong>, sourceId: String): List<Song> = entries
    .asSequence()
    .filter { it.state == DownloadState.COMPLETED && it.song.sourceId == sourceId }
    .sortedByDescending { it.updatedAt }
    .map { it.song }
    .toList()

/**
 * The albums of [sourceId]'s completed songs, most recently downloaded first (an album's time is that of its latest
 * download). Songs without an album id cannot be opened as an album and are left out. Each album counts only its
 * downloaded songs; its artist is the one most of those songs share, its cover the first one found in disc/track
 * order. [unknownAlbum] names an album without a title.
 */
internal fun downloadedAlbumsOf(
    entries: Collection<DownloadedSong>,
    sourceId: String,
    unknownAlbum: String,
): List<Album> = entries
    .asSequence()
    .filter { it.state == DownloadState.COMPLETED && it.song.sourceId == sourceId && !it.song.albumId.isNullOrEmpty() }
    .groupBy { it.song.albumId!! }
    .map { (albumId, group) -> group.maxOf { it.updatedAt } to albumOf(albumId, sourceId, group, unknownAlbum) }
    .sortedByDescending { it.first }
    .map { it.second }

private fun albumOf(albumId: String, sourceId: String, group: List<DownloadedSong>, unknownAlbum: String): Album {
    val songs = group.map { it.song }.sortedWith(compareBy<Song>({ it.disc ?: 0 }, { it.track ?: 0 }, { it.title }))
    val artist = songs.mapNotNull { song -> song.artist?.takeIf { it.isNotBlank() }?.let { it to song.artistId } }
        .groupingBy { it }
        .eachCount()
        .maxByOrNull { it.value }
        ?.key
    return Album(
        id = albumId,
        sourceId = sourceId,
        name = songs.firstNotNullOfOrNull { it.album?.takeIf { s -> s.isNotBlank() } } ?: unknownAlbum,
        artist = artist?.first,
        artistId = artist?.second,
        coverArtId = songs.firstNotNullOfOrNull { it.coverArtId?.takeIf { s -> s.isNotEmpty() } },
        songCount = songs.size,
        durationMs = songs.sumOf { it.durationMs.coerceAtLeast(0L) },
        year = songs.firstNotNullOfOrNull { it.year },
        genre = songs.firstNotNullOfOrNull { it.genre?.takeIf { s -> s.isNotBlank() } },
        starred = false,
    )
}
