package com.raspify.player.data.source.local

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.BaseColumns
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.raspify.player.R
import com.raspify.player.core.model.Song
import java.text.Collator
import java.util.Locale

/*
 * MediaStore plumbing shared by LocalSource, LocalLibraryCache and LocalArtworkLoader.
 *
 * Column constants are referenced through the interface that declares them in the current SDK. Several of them
 * (ARTIST, ALBUM, DURATION) moved from AudioColumns to MediaColumns in API 29/30, so lint reports them as
 * "InlinedApi", but the column names are unchanged and exist in the audio table on every supported API level.
 * Columns that really are new (GENRE, BITRATE) are only projected on API 30+.
 */

/** Collection of every audio file on every external volume; also the base of local stream URIs. */
internal val SONGS_URI: Uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

/** MediaStore volume name that spans every external storage volume. */
internal const val VOLUME_EXTERNAL = "external"

/** Keeps real music only: no ringtones, notifications, alarms or voice recordings. */
internal val MUSIC_SELECTION: String = "${MediaStore.Audio.AudioColumns.IS_MUSIC} != 0"

/** Old SQLite builds cap bound arguments at 999 per statement; `IN (...)` lookups are chunked below that. */
internal const val MAX_SQL_ARGS = 500

/** Appended after `LIKE ?` so that `%`, `_` and `\` typed by the user match literally (see [likeContainsPattern]). */
internal const val LIKE_ESCAPE_CLAUSE = " ESCAPE '\\'"

/** Projection used for every [Song] query, read back by [SongReader]. */
@SuppressLint("InlinedApi")
internal object SongColumns {
    val projection: Array<String> = buildList {
        add(BaseColumns._ID)
        add(MediaStore.MediaColumns.TITLE)
        add(MediaStore.MediaColumns.DISPLAY_NAME)
        add(MediaStore.MediaColumns.MIME_TYPE)
        add(MediaStore.MediaColumns.ARTIST)
        add(MediaStore.MediaColumns.ALBUM)
        add(MediaStore.MediaColumns.DURATION)
        add(MediaStore.Audio.AudioColumns.ARTIST_ID)
        add(MediaStore.Audio.AudioColumns.ALBUM_ID)
        add(MediaStore.Audio.AudioColumns.TRACK)
        add(MediaStore.Audio.AudioColumns.YEAR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            add(MediaStore.Audio.AudioColumns.GENRE)
            add(MediaStore.MediaColumns.BITRATE)
        }
    }.toTypedArray()
}

/** Localised fallbacks for missing tags. Resolved on access so a locale change is picked up by the next query. */
internal class LocalLabels(private val context: Context) {
    val unknownAlbum: String get() = context.getString(R.string.local_unknown_album)
    val unknownArtist: String get() = context.getString(R.string.local_unknown_artist)
    val untitled: String get() = context.getString(R.string.local_untitled)
}

/**
 * Maps rows of a cursor queried with [SongColumns.projection] to [Song]s. Column indexes are resolved once.
 *
 * MediaStore stores `disc * 1000 + track` in TRACK when the file has a disc number, so values >= 1000 are split.
 * Cover art ids are album ids: [LocalSource.fetchArtwork] understands them.
 */
@SuppressLint("InlinedApi")
internal class SongReader(private val cursor: Cursor, private val sourceId: String, labels: LocalLabels) {
    private val untitled = labels.untitled
    private val idCol = cursor.getColumnIndexOrThrow(BaseColumns._ID)
    private val titleCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.TITLE)
    private val displayNameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
    private val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
    private val artistCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.ARTIST)
    private val albumCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.ALBUM)
    private val durationCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
    private val artistIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.ARTIST_ID)
    private val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.ALBUM_ID)
    private val trackCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.TRACK)
    private val yearCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.YEAR)

    /** -1 below API 30, where these columns are not projected. */
    private val genreCol = cursor.getColumnIndex(MediaStore.Audio.AudioColumns.GENRE)
    private val bitrateCol = cursor.getColumnIndex(MediaStore.MediaColumns.BITRATE)

    /** Row id of the current row. */
    fun id(): Long = cursor.getLong(idCol)

    /** Maps the current row. */
    fun read(): Song {
        val displayName = cursor.stringOrNull(displayNameCol)
        val rawTrack = cursor.intOrZero(trackCol)
        val albumId = cursor.longOrNull(albumIdCol)?.toString()
        val title = cursor.stringOrNull(titleCol).knownOrNull()
            ?: displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
            ?: untitled
        return Song(
            id = cursor.getLong(idCol).toString(),
            sourceId = sourceId,
            title = title,
            artist = cursor.stringOrNull(artistCol).knownOrNull(),
            artistId = cursor.longOrNull(artistIdCol)?.toString(),
            album = cursor.stringOrNull(albumCol).knownOrNull(),
            albumId = albumId,
            coverArtId = albumId,
            durationMs = cursor.longOrZero(durationCol).coerceAtLeast(0L),
            track = (if (rawTrack >= 1000) rawTrack % 1000 else rawTrack).takeIf { it > 0 },
            disc = if (rawTrack >= 1000) rawTrack / 1000 else null,
            year = cursor.intOrZero(yearCol).takeIf { it > 0 },
            genre = cursor.stringOrNull(genreCol).knownOrNull(),
            bitRateKbps = cursor.longOrNull(bitrateCol)?.let { (it / 1000L).toInt() }?.takeIf { it > 0 },
            suffix = audioSuffix(displayName, cursor.stringOrNull(mimeCol)),
        )
    }
}

/** Album track order: disc, then track number (untagged tracks last), then title. */
internal val ALBUM_TRACK_ORDER: Comparator<Song> =
    compareBy<Song>({ it.disc ?: 1 }, { it.track ?: Int.MAX_VALUE })
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }

/**
 * Queries [uri]. When [limit] > 0 the limit is passed as [ContentResolver.QUERY_ARG_LIMIT]; providers older than
 * Android 11 ignore it, so callers must still stop reading after [limit] rows. Never put `LIMIT` in [sortOrder]:
 * MediaStore rejects it from Android 11 on.
 */
internal fun ContentResolver.queryCompat(
    uri: Uri,
    projection: Array<String>,
    selection: String?,
    selectionArgs: Array<String>?,
    sortOrder: String?,
    limit: Int = 0,
): Cursor? {
    if (limit <= 0) return query(uri, projection, selection, selectionArgs, sortOrder)
    val args = Bundle().apply {
        if (selection != null) putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
        if (selectionArgs != null) putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
        if (sortOrder != null) putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
        putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
    }
    return query(uri, projection, args, null)
}

/** `_id IN (?,?,...)` for [count] arguments. */
internal fun idInSelection(count: Int): String =
    "${BaseColumns._ID} IN (${List(count) { "?" }.joinToString(",")})"

internal fun Cursor.stringOrNull(index: Int): String? =
    if (index < 0 || isNull(index)) null else getString(index)

internal fun Cursor.longOrNull(index: Int): Long? =
    if (index < 0 || isNull(index)) null else getLong(index)

internal fun Cursor.longOrZero(index: Int): Long = longOrNull(index) ?: 0L

internal fun Cursor.intOrZero(index: Int): Int =
    if (index < 0 || isNull(index)) 0 else getInt(index)

/** Trimmed tag value, or null when it is blank or MediaStore's `<unknown>` placeholder. */
internal fun String?.knownOrNull(): String? =
    this?.trim()?.takeIf { it.isNotEmpty() && it != MediaStore.UNKNOWN_STRING }

/** `%text%` with LIKE wildcards escaped; use with [LIKE_ESCAPE_CLAUSE]. */
internal fun likeContainsPattern(text: String): String = buildString(text.length + 8) {
    append('%')
    for (c in text) {
        if (c == '\\' || c == '%' || c == '_') append('\\')
        append(c)
    }
    append('%')
}

/** File extension from the display name (e.g. "flac"), falling back to the MIME type. */
internal fun audioSuffix(displayName: String?, mimeType: String?): String? {
    val ext = displayName?.substringAfterLast('.', missingDelimiterValue = "")?.lowercase(Locale.ROOT)
    if (!ext.isNullOrEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() }) return ext
    return mimeType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
}

/** Search relevance of [text] for [query]: 0 exact, 1 prefix, 2 word prefix, 3 substring, 4 no match. */
internal fun matchRank(text: String?, query: String): Int = when {
    text == null -> 4
    text.equals(query, ignoreCase = true) -> 0
    text.startsWith(query, ignoreCase = true) -> 1
    text.contains(" $query", ignoreCase = true) -> 2
    text.contains(query, ignoreCase = true) -> 3
    else -> 4
}

/**
 * Picks the artist that represents an album: the track artist whose name matches the album's artist tag, otherwise
 * the artist with the most tracks on it. Shared by the index (artist ids) and album details (string ids) so both
 * agree.
 */
internal fun <K : Any> pickAlbumArtist(albumArtist: String?, tracksByArtist: Map<K, Int>, nameOf: (K) -> String?): K? {
    if (albumArtist != null) {
        tracksByArtist.keys.firstOrNull { nameOf(it)?.equals(albumArtist, ignoreCase = true) == true }
            ?.let { return it }
    }
    return tracksByArtist.maxByOrNull { it.value }?.key
}

/**
 * Locale-aware, case-insensitive name ordering. Collators are not thread-safe: create one per sort.
 */
internal fun newNameCollator(): Collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
