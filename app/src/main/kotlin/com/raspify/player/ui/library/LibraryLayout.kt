package com.raspify.player.ui.library

import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.data.downloads.DownloadedSong
import com.raspify.player.data.prefs.AlbumGridSize
import java.text.Collator
import java.util.Locale
import kotlin.random.Random

/*
 * Pure layout and list logic of the library screens (unit tested): grid cell sizes, the detail line of the compact
 * album rows, and the "solo scaricati" album list.
 */

/** Horizontal gap between grid cells, in dp (see [CoverGridHorizontalSpacing]). */
internal const val COVER_GRID_SPACING_DP = 16

/**
 * Minimum width of a cover grid cell for [size], in dp: on a phone in portrait (360-430dp wide) three, two and one
 * column; more on tablets and in landscape. MEDIUM is the standard grid.
 */
internal fun coverGridMinCellWidthDp(size: AlbumGridSize): Int = when (size) {
    AlbumGridSize.SMALL -> 96
    AlbumGridSize.MEDIUM -> 150
    AlbumGridSize.LARGE -> 240
}

/**
 * Columns of an adaptive grid (`GridCells.Adaptive`) for an available width: as many cells of at least [minCellDp]
 * as fit with [spacingDp] between them, at least one.
 */
internal fun adaptiveGridColumns(availableWidthDp: Int, minCellDp: Int, spacingDp: Int = COVER_GRID_SPACING_DP): Int {
    if (minCellDp <= 0) return 1
    val columns = (availableWidthDp.coerceAtLeast(0) + spacingDp) / (minCellDp + spacingDp)
    return columns.coerceAtLeast(1)
}

/** What the second line of a compact album row shows after the artist. */
internal sealed interface AlbumRowDetail {
    /** The release year. */
    data class Year(val year: Int) : AlbumRowDetail

    /** The number of songs, when the year is unknown. */
    data class Songs(val count: Int) : AlbumRowDetail

    /** Nothing known. */
    data object None : AlbumRowDetail
}

/** The year when it is plausible, otherwise the song count when known, otherwise nothing. */
internal fun albumRowDetail(year: Int?, songCount: Int): AlbumRowDetail = when {
    year != null && year in 1..9999 -> AlbumRowDetail.Year(year)
    songCount > 0 -> AlbumRowDetail.Songs(songCount)
    else -> AlbumRowDetail.None
}

/** Only server libraries can download, so only they offer the "Solo scaricati" filter. */
internal fun sourceCanDownload(kind: SourceKind): Boolean = kind == SourceKind.SUBSONIC

/**
 * The ids of the songs of [sourceId] whose download is complete. It changes only when a download completes or is
 * removed (not on progress ticks), so a `distinctUntilChanged` on it limits the work to real changes.
 */
internal fun completedSongIds(downloads: Map<String, DownloadedSong>, sourceId: String): Set<String> {
    val ids = HashSet<String>()
    for (entry in downloads.values) {
        if (entry.state == DownloadState.COMPLETED && entry.song.sourceId == sourceId) ids += entry.song.id
    }
    return ids
}

/**
 * The downloaded albums (most recently downloaded first, as `DownloadsRepository.completedAlbums` gives them) in the
 * order [sort]: alphabetical by title or by artist (Italian collation, case and accents ignored), favourites only,
 * shuffled with [random], or as given for the orders the download index cannot know (recent, frequent, newest).
 */
internal fun sortDownloadedAlbums(albums: List<Album>, sort: AlbumListType?, random: Random = Random.Default): List<Album> {
    val unique = albums.distinctBy { it.id }
    return when (sort) {
        AlbumListType.ALPHABETICAL_BY_NAME -> {
            val collator = italianCollator()
            unique.sortedWith { a, b -> collator.compare(a.name, b.name) }
        }
        AlbumListType.ALPHABETICAL_BY_ARTIST -> {
            val collator = italianCollator()
            unique.sortedWith { a, b ->
                val byArtist = collator.compare(a.artist.orEmpty(), b.artist.orEmpty())
                if (byArtist != 0) byArtist else collator.compare(a.name, b.name)
            }
        }
        AlbumListType.STARRED -> unique.filter { it.starred }
        AlbumListType.RANDOM -> unique.shuffled(random)
        AlbumListType.NEWEST, AlbumListType.RECENT, AlbumListType.FREQUENT, null -> unique
    }
}

/** A collator for titles: Italian rules, differences of case and accents ignored. A new one per use (not thread safe). */
private fun italianCollator(): Collator = Collator.getInstance(Locale.ITALIAN).apply { strength = Collator.PRIMARY }
