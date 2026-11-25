package com.raspify.player.data.source.local

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.SystemClock
import android.provider.BaseColumns
import android.provider.MediaStore
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.Artist
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Immutable snapshot of the library structure that MediaStore cannot answer cheaply per request: every album with
 * its stats and "date added", every artist with their albums and a cover, and all music song ids.
 *
 * Built by [LocalLibraryCache] from three queries in total, whatever the library size.
 */
internal class LibraryIndex(
    val generation: Int,
    val builtAtMs: Long,
    /** Row ids of every music track, used for random sampling. */
    val songIds: LongArray,
    /** Every album with at least one music track, in MediaStore order. */
    val albums: List<Album>,
    /** Every artist with at least one album, sorted by name (case-insensitive, locale aware). */
    val artists: List<Artist>,
    /** Album id -> newest DATE_ADDED among its tracks (seconds). */
    private val albumDateAdded: Map<String, Long>,
    /** Artist id -> ids of the albums the artist appears on. */
    private val artistAlbumIds: Map<String, List<String>>,
) {
    val albumsById: Map<String, Album> = albums.associateBy { it.id }
    val artistsById: Map<String, Artist> = artists.associateBy { it.id }

    /** Most recently added first. */
    val newestAlbums: List<Album> by lazy {
        albums.sortedByDescending { albumDateAdded[it.id] ?: 0L }
    }

    /** Album name, then artist. */
    val albumsByName: List<Album> by lazy {
        val collator = newNameCollator()
        albums.sortedWith(
            compareBy<Album, String>(collator) { it.name }
                .thenBy(nullsLast<String>(collator)) { it.artist },
        )
    }

    /** Artist (unknown last), then album name. */
    val albumsByArtist: List<Album> by lazy {
        val collator = newNameCollator()
        albums.sortedWith(
            compareBy<Album, String?>(nullsLast<String>(collator)) { it.artist }
                .thenBy(collator) { it.name },
        )
    }

    /** The artist's albums, newest first when years are known. */
    fun albumsOfArtist(artistId: String): List<Album> {
        val collator = newNameCollator()
        return artistAlbumIds[artistId].orEmpty()
            .mapNotNull { albumsById[it] }
            .sortedWith(
                compareByDescending<Album> { it.year ?: Int.MIN_VALUE }
                    .thenByDescending { albumDateAdded[it.id] ?: 0L }
                    .thenBy(collator) { it.name },
            )
    }
}

/**
 * Builds and caches the [LibraryIndex].
 *
 * The snapshot is dropped when MediaStore reports a change to the audio collection (ContentObserver) and in any
 * case after [TTL_MS], as a safety net for devices that do not deliver notifications reliably. Concurrent callers
 * share a single build. [get] does blocking I/O: call it on an IO dispatcher, with the permission already checked.
 */
@SuppressLint("InlinedApi")
internal class LocalLibraryCache(
    context: Context,
    private val sourceId: String,
    private val labels: LocalLabels,
) {
    private val resolver: ContentResolver = context.contentResolver
    private val buildLock = Mutex()
    private val generation = AtomicInteger()
    private val observerRegistered = AtomicBoolean(false)

    @Volatile
    private var snapshot: LibraryIndex? = null

    /** Called on a binder thread (null handler): only bumps the generation, the next [get] rebuilds. */
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            invalidate()
        }
    }

    /** Forces the next [get] to rebuild the index. */
    fun invalidate() {
        generation.incrementAndGet()
    }

    /** Current index, rebuilding it when stale. Blocking I/O: call on an IO dispatcher. */
    suspend fun get(): LibraryIndex {
        fresh()?.let { return it }
        return buildLock.withLock {
            fresh() ?: build().also { snapshot = it }
        }
    }

    private fun fresh(): LibraryIndex? {
        val current = snapshot ?: return null
        if (current.generation != generation.get()) return null
        if (SystemClock.elapsedRealtime() - current.builtAtMs > TTL_MS) return null
        return current
    }

    private fun build(): LibraryIndex {
        registerObserverOnce()
        // Read before querying: a change notified while we build makes this snapshot stale immediately.
        val buildGeneration = generation.get()
        val startedAt = SystemClock.elapsedRealtime()

        val scan = scanSongs()
        val artistNames = queryArtistNames()
        val albums = queryAlbums(scan, artistNames)
        val albumsById = albums.associateBy { it.id }
        val albumDateAdded = HashMap<String, Long>(albums.size * 2)
        for (album in albums) {
            albumDateAdded[album.id] = scan.albums[album.id.toLong()]?.maxDateAdded ?: 0L
        }

        val unknownArtist = labels.unknownArtist
        val artistAlbumIds = HashMap<String, List<String>>(scan.artistAlbums.size * 2)
        val artists = ArrayList<Artist>(scan.artistAlbums.size)
        for ((artistId, albumIds) in scan.artistAlbums) {
            if (!artistNames.containsKey(artistId)) continue
            val own = albumIds.mapNotNull { albumsById[it.toString()] }
            if (own.isEmpty()) continue
            val cover = own.maxWithOrNull(
                compareBy<Album> { it.year ?: 0 }.thenBy { albumDateAdded[it.id] ?: 0L },
            )
            val id = artistId.toString()
            artistAlbumIds[id] = own.map { it.id }
            artists += Artist(
                id = id,
                sourceId = sourceId,
                name = artistNames[artistId].knownOrNull() ?: unknownArtist,
                albumCount = own.size,
                coverArtId = cover?.coverArtId,
            )
        }
        val collator = newNameCollator()
        artists.sortWith(compareBy<Artist, String>(collator) { it.name })

        return LibraryIndex(
            generation = buildGeneration,
            builtAtMs = startedAt,
            songIds = scan.songIds,
            albums = albums,
            artists = artists,
            albumDateAdded = albumDateAdded,
            artistAlbumIds = artistAlbumIds,
        )
    }

    private fun registerObserverOnce() {
        if (!observerRegistered.compareAndSet(false, true)) return
        try {
            resolver.registerContentObserver(SONGS_URI, true, observer)
        } catch (e: RuntimeException) {
            // Not fatal: the TTL still refreshes the index. Retry on the next build.
            observerRegistered.set(false)
        }
    }

    /** Per-album aggregates collected while scanning the audio table. */
    private class AlbumStats {
        var maxDateAdded = 0L
        var maxYear = 0
        var songCount = 0
        var durationMs = 0L
        val tracksByArtist = HashMap<Long, Int>(4)
    }

    private class SongScan(
        val songIds: LongArray,
        val albums: Map<Long, AlbumStats>,
        val artistAlbums: Map<Long, Set<Long>>,
    )

    /** One pass over the music rows, numeric columns only. */
    private fun scanSongs(): SongScan {
        val projection = arrayOf(
            BaseColumns._ID,
            MediaStore.Audio.AudioColumns.ALBUM_ID,
            MediaStore.Audio.AudioColumns.ARTIST_ID,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DURATION,
            MediaStore.Audio.AudioColumns.YEAR,
        )
        val albums = HashMap<Long, AlbumStats>()
        val artistAlbums = HashMap<Long, MutableSet<Long>>()
        var songIds = LongArray(0)
        var count = 0
        resolver.query(SONGS_URI, projection, MUSIC_SELECTION, null, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(BaseColumns._ID)
            val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.ALBUM_ID)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.ARTIST_ID)
            val addedCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val durationCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
            val yearCol = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.YEAR)
            songIds = LongArray(c.count.coerceAtLeast(0))
            while (c.moveToNext()) {
                if (count < songIds.size) songIds[count++] = c.getLong(idCol)
                val albumId = c.longOrNull(albumCol) ?: continue
                val stats = albums.getOrPut(albumId) { AlbumStats() }
                stats.songCount++
                stats.durationMs += c.longOrZero(durationCol).coerceAtLeast(0L)
                stats.maxDateAdded = maxOf(stats.maxDateAdded, c.longOrZero(addedCol))
                stats.maxYear = maxOf(stats.maxYear, c.intOrZero(yearCol))
                val artistId = c.longOrNull(artistCol) ?: continue
                stats.tracksByArtist[artistId] = (stats.tracksByArtist[artistId] ?: 0) + 1
                artistAlbums.getOrPut(artistId) { LinkedHashSet() }.add(albumId)
            }
        }
        return SongScan(
            songIds = if (count == songIds.size) songIds else songIds.copyOf(count),
            albums = albums,
            artistAlbums = artistAlbums,
        )
    }

    /** Artist id -> raw name (may be MediaStore's `<unknown>`). */
    private fun queryArtistNames(): Map<Long, String?> {
        val names = HashMap<Long, String?>()
        val projection = arrayOf(BaseColumns._ID, MediaStore.Audio.ArtistColumns.ARTIST)
        resolver.query(MediaStore.Audio.Artists.EXTERNAL_CONTENT_URI, projection, null, null, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(BaseColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.ArtistColumns.ARTIST)
            while (c.moveToNext()) names[c.getLong(idCol)] = c.stringOrNull(nameCol)
        }
        return names
    }

    /** Rows of the Albums table that contain music, enriched with the scan's aggregates. */
    private fun queryAlbums(scan: SongScan, artistNames: Map<Long, String?>): List<Album> {
        val unknownAlbum = labels.unknownAlbum
        val albums = ArrayList<Album>(scan.albums.size)
        val seen = HashSet<Long>(scan.albums.size * 2)
        val projection = arrayOf(
            BaseColumns._ID,
            MediaStore.Audio.AlbumColumns.ALBUM,
            MediaStore.Audio.AlbumColumns.ARTIST,
        )
        resolver.query(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, projection, null, null, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(BaseColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.AlbumColumns.ALBUM)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.AlbumColumns.ARTIST)
            while (c.moveToNext()) {
                val albumId = c.getLong(idCol)
                val stats = scan.albums[albumId] ?: continue
                if (!seen.add(albumId)) continue
                val albumArtist = c.stringOrNull(artistCol).knownOrNull()
                val artistId = pickAlbumArtist(albumArtist, stats.tracksByArtist) { artistNames[it].knownOrNull() }
                val id = albumId.toString()
                albums += Album(
                    id = id,
                    sourceId = sourceId,
                    name = c.stringOrNull(nameCol).knownOrNull() ?: unknownAlbum,
                    artist = albumArtist ?: artistId?.let { artistNames[it].knownOrNull() },
                    artistId = artistId?.toString(),
                    coverArtId = id,
                    songCount = stats.songCount,
                    durationMs = stats.durationMs,
                    year = stats.maxYear.takeIf { it > 0 },
                )
            }
        }
        return albums
    }

    private companion object {
        /** Safety net on top of the ContentObserver. */
        const val TTL_MS = 5 * 60 * 1000L
    }
}
