package com.raspify.player.data.source.local

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.BaseColumns
import android.provider.MediaStore
import androidx.annotation.StringRes
import com.raspify.player.R
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumDetail
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.ArtistDetail
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.core.model.Playlist
import com.raspify.player.core.model.PlaylistDetail
import com.raspify.player.core.model.SearchResult
import com.raspify.player.core.model.Song
import com.raspify.player.core.model.SourceCapabilities
import com.raspify.player.core.model.SourceKind
import com.raspify.player.core.model.StarTarget
import com.raspify.player.core.model.Starred
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

/**
 * The on-device music library, read from MediaStore.
 *
 * - Every call first checks the audio permission ([requiredPermission]) and fails with
 *   [SourceException.Reason.PERMISSION] and a clear Italian message when it is missing.
 * - All queries run on [Dispatchers.IO]. Only music is listed (`IS_MUSIC != 0`), except playlist members, which the
 *   user added explicitly.
 * - Ids are MediaStore row ids as strings. Cover art ids are album ids, for songs, albums and artists (an artist
 *   uses one of their albums), and [fetchArtwork] resolves them.
 * - Album and artist structure (newest order, artist covers, per-artist albums) comes from [LocalLibraryCache]:
 *   three queries per rebuild, no per-row queries, refreshed when MediaStore changes. This keeps paging and
 *   Android Auto browsing fast with 20k+ songs.
 * - Starring and scrobbling are not supported locally: those calls are no-ops.
 */
@SuppressLint("InlinedApi")
class LocalSource(context: Context) : MusicSource {

    private val appContext: Context = context.applicationContext ?: context
    private val resolver: ContentResolver get() = appContext.contentResolver
    private val labels = LocalLabels(appContext)
    private val library = LocalLibraryCache(appContext, LOCAL_SOURCE_ID, labels)
    private val artwork = LocalArtworkLoader(appContext)

    override val id: String = LOCAL_SOURCE_ID
    override val kind: SourceKind = SourceKind.LOCAL
    override val name: String = appContext.getString(R.string.local_source_name)

    override val capabilities: SourceCapabilities = SourceCapabilities(
        albumListTypes = setOf(
            AlbumListType.NEWEST,
            AlbumListType.RANDOM,
            AlbumListType.ALPHABETICAL_BY_NAME,
            AlbumListType.ALPHABETICAL_BY_ARTIST,
        ),
        starring = false,
        scrobbling = false,
        playlists = true,
    )

    /** Permission check plus a one-row query proving MediaStore answers. An empty library is not an error. */
    override suspend fun ping() {
        io {
            val cursor = resolver.queryCompat(
                uri = SONGS_URI,
                projection = arrayOf(BaseColumns._ID),
                selection = MUSIC_SELECTION,
                selectionArgs = null,
                sortOrder = null,
                limit = 1,
            ) ?: throw SourceException(string(R.string.local_error_unavailable), SourceException.Reason.UNKNOWN)
            cursor.use { it.count }
        }
    }

    override suspend fun getAlbumList(type: AlbumListType, size: Int, offset: Int): List<Album> {
        if (type !in capabilities.albumListTypes || size <= 0) return emptyList()
        return io {
            val index = library.get()
            when (type) {
                AlbumListType.NEWEST -> index.newestAlbums.page(offset, size)
                AlbumListType.ALPHABETICAL_BY_NAME -> index.albumsByName.page(offset, size)
                AlbumListType.ALPHABETICAL_BY_ARTIST -> index.albumsByArtist.page(offset, size)
                AlbumListType.RANDOM -> index.albums.shuffled().take(size)
                else -> emptyList()
            }
        }
    }

    override suspend fun getAlbum(albumId: String): AlbumDetail = io {
        val numericId = albumId.toLongOrNull() ?: throw notFound(R.string.local_error_album_not_found)
        val songs = querySongs(
            selection = "${MediaStore.Audio.AudioColumns.ALBUM_ID} = ? AND $MUSIC_SELECTION",
            args = arrayOf(numericId.toString()),
        ).sortedWith(ALBUM_TRACK_ORDER)
        if (songs.isEmpty()) throw notFound(R.string.local_error_album_not_found)

        val row = try {
            queryAlbumRow(numericId)
        } catch (e: RuntimeException) {
            null // Fall back to the tags of the tracks.
        }
        val tracksByArtist = songs.mapNotNull { it.artistId }.groupingBy { it }.eachCount()
        val artistNames = songs.mapNotNull { song -> song.artistId?.let { it to song.artist } }.toMap()
        val artistId = pickAlbumArtist(row?.artist, tracksByArtist) { artistNames[it] }
        val album = Album(
            id = numericId.toString(),
            sourceId = LOCAL_SOURCE_ID,
            name = row?.name ?: songs.firstNotNullOfOrNull { it.album } ?: labels.unknownAlbum,
            artist = row?.artist ?: artistId?.let { artistNames[it] },
            artistId = artistId,
            coverArtId = numericId.toString(),
            songCount = songs.size,
            durationMs = songs.sumOf { it.durationMs },
            year = songs.mapNotNull { it.year }.maxOrNull(),
            genre = songs.firstNotNullOfOrNull { it.genre },
        )
        AlbumDetail(album, songs)
    }

    override suspend fun getArtists(): List<Artist> = io { library.get().artists }

    override suspend fun getArtist(artistId: String): ArtistDetail = io {
        var index = library.get()
        if (artistId !in index.artistsById && artistId.toLongOrNull() != null) {
            // The id may come from a fresher song query than the index (e.g. a change the observer missed).
            library.invalidate()
            index = library.get()
        }
        val artist = index.artistsById[artistId] ?: throw notFound(R.string.local_error_artist_not_found)
        ArtistDetail(artist, index.albumsOfArtist(artistId))
    }

    override suspend fun getPlaylists(): List<Playlist> = io {
        // MediaStore playlists are deprecated and patchy on some devices: never fail the screen because of them.
        try {
            val rows = queryPlaylistRows(selection = null, args = null)
            val members = rows.associate { it.id to playlistMemberIds(it.id) }
            val songs = songsByIds(members.values.flatten())
            val collator = newNameCollator()
            rows.map { row ->
                val tracks = members[row.id].orEmpty().mapNotNull { songs[it] }
                Playlist(
                    id = row.id.toString(),
                    sourceId = LOCAL_SOURCE_ID,
                    name = row.name,
                    songCount = tracks.size,
                    durationMs = tracks.sumOf { it.durationMs },
                    coverArtId = tracks.firstNotNullOfOrNull { it.coverArtId },
                )
            }.sortedWith(compareBy<Playlist, String>(collator) { it.name })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun getPlaylist(playlistId: String): PlaylistDetail = io {
        val numericId = playlistId.toLongOrNull() ?: throw notFound(R.string.local_error_playlist_not_found)
        val row = queryPlaylistRows(selection = "${BaseColumns._ID} = ?", args = arrayOf(numericId.toString()))
            .firstOrNull()
            ?: throw notFound(R.string.local_error_playlist_not_found)
        val memberIds = playlistMemberIds(numericId)
        val byId = songsByIds(memberIds)
        val songs = memberIds.mapNotNull { byId[it] }
        val playlist = Playlist(
            id = numericId.toString(),
            sourceId = LOCAL_SOURCE_ID,
            name = row.name,
            songCount = songs.size,
            durationMs = songs.sumOf { it.durationMs },
            coverArtId = songs.firstNotNullOfOrNull { it.coverArtId },
        )
        PlaylistDetail(playlist, songs)
    }

    override suspend fun getSong(songId: String): Song? {
        val numericId = songId.toLongOrNull() ?: return null
        return io { songsByIds(listOf(numericId))[numericId] }
    }

    override suspend fun getRandomSongs(size: Int): List<Song> {
        if (size <= 0) return emptyList()
        return io {
            val picked = sample(library.get().songIds, size)
            val byId = songsByIds(picked)
            picked.mapNotNull { byId[it] }
        }
    }

    /** Starring is not supported by the on-device library. */
    override suspend fun getStarred(): Starred = Starred()

    override suspend fun search(query: String, limit: Int): SearchResult {
        val q = query.trim()
        if (q.isEmpty() || limit <= 0) return SearchResult()
        return io {
            val index = library.get()
            // Base lists are alphabetical and sorting is stable, so equally relevant results stay alphabetical.
            val albums = index.albumsByName
                .filter { it.name.contains(q, ignoreCase = true) || it.artist?.contains(q, ignoreCase = true) == true }
                .sortedWith(compareBy<Album>({ matchRank(it.name, q) }, { matchRank(it.artist, q) }))
                .take(limit)
            val artists = index.artists
                .filter { it.name.contains(q, ignoreCase = true) }
                .sortedBy { matchRank(it.name, q) }
                .take(limit)
            SearchResult(artists = artists, albums = albums, songs = searchSongs(q, limit))
        }
    }

    override fun streamUrl(songId: String): String {
        val numericId = songId.toLongOrNull() ?: throw notFound(R.string.local_error_song_not_found)
        return ContentUris.withAppendedId(SONGS_URI, numericId).toString()
    }

    /** Local files have no quality: always their `content://` URI (they are never downloaded or cached). */
    override fun streamUrl(songId: String, quality: StreamQuality): String = streamUrl(songId)

    override suspend fun fetchArtwork(coverArtId: String, sizePx: Int): ByteArray? {
        val albumId = coverArtId.toLongOrNull() ?: return null
        return io { artwork.load(albumId, sizePx) }
    }

    /** No-op: [SourceCapabilities.starring] is false. */
    override suspend fun setStarred(target: StarTarget, id: String, starred: Boolean) = Unit

    /** No-op: [SourceCapabilities.scrobbling] is false. */
    override suspend fun scrobble(songId: String, submission: Boolean, timeMillis: Long) = Unit

    /**
     * Rebuilds the library index on the next call. MediaStore changes normally do this by themselves; this is the
     * fallback for devices whose change notifications are unreliable.
     */
    override fun invalidateCache() = library.invalidate()

    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Runs [block] on the IO dispatcher after the permission check, translating platform failures into
     * [SourceException] so callers only ever see clear, typed errors.
     */
    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        if (!hasPermission(appContext)) throw permissionDenied(null)
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourceException) {
            throw e
        } catch (e: SecurityException) {
            throw permissionDenied(e)
        } catch (e: Exception) {
            throw SourceException(string(R.string.local_error_read), SourceException.Reason.UNKNOWN, e)
        }
    }

    private fun string(@StringRes res: Int): String = appContext.getString(res)

    private fun notFound(@StringRes res: Int): SourceException =
        SourceException(string(res), SourceException.Reason.NOT_FOUND)

    private fun permissionDenied(cause: Throwable?): SourceException =
        SourceException(string(R.string.local_error_permission), SourceException.Reason.PERMISSION, cause)

    /** Reads at most [limit] songs (all when 0). */
    private fun querySongs(
        selection: String,
        args: Array<String>?,
        sortOrder: String? = null,
        limit: Int = 0,
    ): List<Song> {
        val cursor = resolver.queryCompat(SONGS_URI, SongColumns.projection, selection, args, sortOrder, limit)
            ?: return emptyList()
        return cursor.use { c ->
            val reader = SongReader(c, LOCAL_SOURCE_ID, labels)
            val max = if (limit > 0) limit else Int.MAX_VALUE
            val songs = ArrayList<Song>(minOf(c.count.coerceAtLeast(0), max))
            while (songs.size < max && c.moveToNext()) songs += reader.read()
            songs
        }
    }

    /** Songs by row id, whatever their IS_MUSIC flag. Ids that no longer exist are simply absent from the map. */
    private fun songsByIds(ids: Collection<Long>): Map<Long, Song> {
        if (ids.isEmpty()) return emptyMap()
        val result = HashMap<Long, Song>(ids.size * 2)
        for (chunk in ids.distinct().chunked(MAX_SQL_ARGS)) {
            val args = Array(chunk.size) { chunk[it].toString() }
            resolver.query(SONGS_URI, SongColumns.projection, idInSelection(chunk.size), args, null)?.use { c ->
                val reader = SongReader(c, LOCAL_SOURCE_ID, labels)
                while (c.moveToNext()) result[reader.id()] = reader.read()
            }
        }
        return result
    }

    /**
     * SQL LIKE on title, artist and album (case-insensitive for ASCII), then ranked in memory so exact and prefix
     * title matches come first. Fetches a few extra rows so the ranking has something to choose from.
     */
    private fun searchSongs(query: String, limit: Int): List<Song> {
        val pattern = likeContainsPattern(query)
        val like = " LIKE ?$LIKE_ESCAPE_CLAUSE"
        val selection = "$MUSIC_SELECTION AND (" +
            "${MediaStore.MediaColumns.TITLE}$like OR " +
            "${MediaStore.MediaColumns.ARTIST}$like OR " +
            "${MediaStore.MediaColumns.ALBUM}$like)"
        val fetch = if (limit < SEARCH_OVERFETCH_LIMIT) limit * SEARCH_OVERFETCH_FACTOR else limit
        return querySongs(
            selection = selection,
            args = arrayOf(pattern, pattern, pattern),
            sortOrder = "${MediaStore.MediaColumns.TITLE} COLLATE NOCASE ASC",
            limit = fetch,
        ).sortedWith(
            compareBy<Song>({ matchRank(it.title, query) }, { minOf(matchRank(it.artist, query), matchRank(it.album, query)) }),
        ).take(limit)
    }

    private data class AlbumRow(val name: String?, val artist: String?)

    private fun queryAlbumRow(albumId: Long): AlbumRow? {
        val projection = arrayOf(MediaStore.Audio.AlbumColumns.ALBUM, MediaStore.Audio.AlbumColumns.ARTIST)
        val cursor = resolver.query(
            MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI,
            projection,
            "${BaseColumns._ID} = ?",
            arrayOf(albumId.toString()),
            null,
        ) ?: return null
        return cursor.use { c ->
            if (!c.moveToFirst()) {
                null
            } else {
                AlbumRow(
                    name = c.stringOrNull(c.getColumnIndexOrThrow(MediaStore.Audio.AlbumColumns.ALBUM)).knownOrNull(),
                    artist = c.stringOrNull(c.getColumnIndexOrThrow(MediaStore.Audio.AlbumColumns.ARTIST)).knownOrNull(),
                )
            }
        }
    }

    private data class PlaylistRow(val id: Long, val name: String)

    @Suppress("DEPRECATION") // MediaStore playlists are deprecated (API 31) but still the only on-device source.
    private fun queryPlaylistRows(selection: String?, args: Array<String>?): List<PlaylistRow> {
        val projection = arrayOf(BaseColumns._ID, MediaStore.Audio.PlaylistsColumns.NAME)
        val cursor = resolver.query(MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI, projection, selection, args, null)
            ?: return emptyList()
        return cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(BaseColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.PlaylistsColumns.NAME)
            val untitled = labels.untitled
            val rows = ArrayList<PlaylistRow>(c.count.coerceAtLeast(0))
            while (c.moveToNext()) rows += PlaylistRow(c.getLong(idCol), c.stringOrNull(nameCol).knownOrNull() ?: untitled)
            rows
        }
    }

    /** Audio ids of a playlist in play order (duplicates kept). Empty when the members cannot be read. */
    @Suppress("DEPRECATION")
    private fun playlistMemberIds(playlistId: Long): List<Long> = try {
        val uri = MediaStore.Audio.Playlists.Members.getContentUri(VOLUME_EXTERNAL, playlistId)
        val projection = arrayOf(MediaStore.Audio.Playlists.Members.AUDIO_ID)
        resolver.query(uri, projection, null, null, MediaStore.Audio.Playlists.Members.PLAY_ORDER)?.use { c ->
            val audioIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Playlists.Members.AUDIO_ID)
            val ids = ArrayList<Long>(c.count.coerceAtLeast(0))
            while (c.moveToNext()) ids += c.getLong(audioIdCol)
            ids
        }.orEmpty()
    } catch (e: RuntimeException) {
        emptyList()
    }

    /** Pages a list without overflowing on large sizes. */
    private fun <T> List<T>.page(offset: Int, size: Int): List<T> {
        val from = offset.coerceIn(0, this.size)
        val to = (from.toLong() + size).coerceAtMost(this.size.toLong()).toInt()
        return subList(from, to).toList()
    }

    /** Uniform random sample of up to [count] ids, in random order (partial Fisher-Yates). */
    private fun sample(ids: LongArray, count: Int): List<Long> {
        val pool = ids.copyOf()
        val n = minOf(count, pool.size)
        for (i in 0 until n) {
            val j = Random.nextInt(i, pool.size)
            val tmp = pool[i]
            pool[i] = pool[j]
            pool[j] = tmp
        }
        return List(n) { pool[it] }
    }

    companion object {
        private const val SEARCH_OVERFETCH_LIMIT = 50
        private const val SEARCH_OVERFETCH_FACTOR = 4

        /** The runtime permission needed to read the on-device library on this API level. */
        val requiredPermission: String
            get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }

        /** True when the app may read the on-device library. */
        fun hasPermission(context: Context): Boolean =
            context.checkSelfPermission(requiredPermission) == PackageManager.PERMISSION_GRANTED
    }
}
