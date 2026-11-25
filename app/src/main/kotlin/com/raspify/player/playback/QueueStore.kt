package com.raspify.player.playback

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.raspify.player.core.MediaIds
import com.raspify.player.core.MediaRef
import com.raspify.player.core.model.ReplayGain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** One persisted queue entry: enough metadata to show it (and play it) without asking the source again. */
data class SavedItem(
    /** A plain `song/<src>/<id>` media id, or a `radio/<src>/<id>` station. */
    val mediaId: String,
    val sourceId: String,
    /** The song title, or the station name. */
    val title: String,
    val artist: String?,
    val album: String?,
    /** Artwork content URI as a string (see [com.raspify.player.artwork.ArtworkUris]); null for stations. */
    val artworkUri: String?,
    val durationMs: Long,
    val starred: Boolean,
    val albumId: String?,
    val artistId: String?,
    /** The song's ReplayGain data, so a resumed queue keeps its loudness correction. */
    val replayGain: ReplayGain? = null,
    /**
     * Stations only: the stream URL that was playing (already resolved, no credentials), so a resumed station plays
     * without looking it up again. Never set for songs: their URLs carry credentials and are rebuilt on resume.
     */
    val streamUri: String? = null,
    /** Stations only: the MIME type the resolver gave [streamUri] (HLS without a `.m3u8` path), or null. */
    val streamMimeType: String? = null,
)

/** The persisted play queue in playlist order, with the playback state needed to resume it. */
data class SavedQueue(
    val items: List<SavedItem>,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    /** One of the `Player.REPEAT_MODE_*` constants. */
    val repeatMode: Int,
    /** The source endless shuffle draws from ([EndlessShuffle.activeSourceId]); null when it was off. */
    val endlessSourceId: String? = null,
)

/**
 * Persists the play queue as JSON in `filesDir` (atomic writes) so playback can resume after the process dies,
 * including from Android Auto or a Bluetooth play button (playback resumption).
 *
 * [attach] registers a player listener that saves about a second after the queue, current item, shuffle or
 * repeat mode change, and immediately when playback pauses. [saveNow] is also called from `onDestroy`.
 * At most [MAX_ITEMS] items around the current one are kept.
 *
 * While playing, the position in the current song is also saved every [PROGRESS_SAVE_MS], in a tiny file of its own
 * (rewriting a queue of up to [MAX_ITEMS] songs that often would be wasteful): if the process dies mid-song (a crash,
 * an update, the system), playback resumes close to where it was instead of at the start of the song.
 *
 * The queue file also keeps the endless shuffle state ([SavedQueue.endlessSourceId], read from the provider given to
 * [attach]), so resumption continues endlessly; [discard] deletes it with the queue. Radio stations are saved with
 * their resolved stream URL ([SavedItem.streamUri]).
 *
 * All methods except [load] and [discard] must be called on the player's application (main) thread. File I/O always
 * runs on [Dispatchers.IO] inside [writeScope], which should outlive the service so the final save completes.
 */
class QueueStore(context: Context, private val writeScope: CoroutineScope) {
    private val file = AtomicFile(File(context.applicationContext.filesDir, FILE_NAME))

    /** The position in the current song while playing, newer than the one in [file] when present. */
    private val progressFile = AtomicFile(File(context.applicationContext.filesDir, PROGRESS_FILE_NAME))

    private val writeMutex = Mutex()

    private var player: Player? = null
    private var debounceScope: CoroutineScope? = null
    private var pendingSave: Job? = null
    private var progressSaves: Job? = null

    /** The source endless shuffle draws from right now (null = off); saved with every snapshot. */
    private var endlessSource: () -> String? = { null }

    /** False until a non-empty queue was seen: an empty player at startup must not wipe the saved queue. */
    private var hadItems = false

    /** Orders every write (queue and progress) by when it was requested; see [write]. */
    private var nextSequence = 0L
    private var writtenSequence = -1L // Guarded by writeMutex.
    private var writtenProgressSequence = -1L // Guarded by writeMutex.

    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) scheduleSave()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = scheduleSave()

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = scheduleSave()

        override fun onRepeatModeChanged(repeatMode: Int) = scheduleSave()

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) scheduleSave()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                startProgressSaves()
            } else {
                stopProgressSaves()
                saveNow()
            }
        }
    }

    /**
     * Starts saving automatically on player changes. [scope] runs the debounce timer (main thread). [endlessSource]
     * tells, at each save, which source endless shuffle draws from (null = off); call [requestSave] when it changes.
     */
    fun attach(player: Player, scope: CoroutineScope, endlessSource: () -> String? = { null }) {
        detach()
        this.player = player
        this.endlessSource = endlessSource
        debounceScope = scope
        player.addListener(listener)
        if (player.playWhenReady) startProgressSaves()
    }

    /** Saves about a second from now (coalescing bursts), e.g. after endless shuffle was turned on or off. */
    fun requestSave() = scheduleSave()

    /** Stops automatic saving. Call [saveNow] first to persist the final state. */
    fun detach() {
        pendingSave?.cancel()
        pendingSave = null
        stopProgressSaves()
        player?.removeListener(listener)
        player = null
        endlessSource = { null }
        debounceScope = null
    }

    /** Snapshots the attached player now and writes it in the background. An emptied queue deletes the file. */
    fun saveNow() {
        pendingSave?.cancel()
        pendingSave = null
        val p = player ?: return
        val snapshot = snapshot(p)
        if (snapshot == null && !hadItems) return
        if (snapshot != null) hadItems = true
        val sequence = nextSequence++
        writeScope.launch { write(sequence, snapshot) }
    }

    /**
     * Reads the saved queue, or null when there is none or it cannot be parsed (an unreadable file is deleted).
     * The position is the latest one saved while playing, when it belongs to the saved current song. Main-safe.
     */
    suspend fun load(): SavedQueue? = withContext(Dispatchers.IO) {
        val queue = try {
            decode(String(file.readFully(), Charsets.UTF_8))
        } catch (e: IOException) {
            return@withContext null // No saved queue yet.
        } catch (e: Exception) {
            Log.w(TAG, "Discarding unreadable saved queue", e)
            null
        }
        if (queue == null) {
            discardIfUnchanged()
            return@withContext null
        }
        val progress = readProgress() ?: return@withContext queue
        // The progress is newer than the queue file only for the song that was current when it was written.
        if (queue.items.getOrNull(queue.currentIndex)?.mediaId != progress.mediaId) return@withContext queue
        queue.copy(positionMs = progress.positionMs)
    }

    /**
     * Deletes the saved queue because it cannot be resumed (e.g. every song belongs to a server that was removed), so
     * a media button no longer starts the service for it (see [hasSavedQueue]). Does nothing when this process has
     * saved a queue since: that one is newer. Main-safe.
     */
    suspend fun discard() {
        withContext(Dispatchers.IO) { discardIfUnchanged() }
    }

    private suspend fun discardIfUnchanged() {
        writeMutex.withLock {
            if (writtenSequence < 0) {
                file.delete()
                progressFile.delete()
            }
        }
    }

    private fun scheduleSave() {
        val scope = debounceScope ?: return
        pendingSave?.cancel()
        pendingSave = scope.launch {
            delay(SAVE_DEBOUNCE_MS)
            pendingSave = null
            saveNow()
        }
    }

    private fun startProgressSaves() {
        val scope = debounceScope ?: return
        if (progressSaves?.isActive == true) return
        progressSaves = scope.launch {
            while (true) {
                delay(PROGRESS_SAVE_MS)
                if (player?.isPlaying == true) saveProgress()
            }
        }
    }

    private fun stopProgressSaves() {
        progressSaves?.cancel()
        progressSaves = null
    }

    /** Writes the current song's position to the small progress file (main thread). */
    private fun saveProgress() {
        val p = player ?: return
        val ref = p.currentMediaItem?.let(MediaItemFactory::songRef) ?: return
        val progress = SavedProgress(MediaIds.song(ref.sourceId, ref.songId), p.currentPosition.coerceAtLeast(0L))
        val sequence = nextSequence++
        writeScope.launch { writeProgress(sequence, progress) }
    }

    private suspend fun write(sequence: Long, queue: SavedQueue?) {
        withContext(Dispatchers.IO) {
            writeMutex.withLock {
                // Writes may complete out of order; never replace a newer snapshot with an older one.
                if (sequence > writtenSequence) {
                    writtenSequence = sequence
                    if (queue == null) file.delete() else writeAtomically(file, encode(queue))
                }
                // This snapshot's position is newer than an earlier progress record, which would otherwise win in load().
                if (sequence > writtenProgressSequence) {
                    writtenProgressSequence = sequence
                    progressFile.delete()
                }
            }
        }
    }

    private suspend fun writeProgress(sequence: Long, progress: SavedProgress) {
        withContext(Dispatchers.IO) {
            writeMutex.withLock {
                // Only a record newer than both the queue file and the previous record is worth keeping.
                if (sequence > writtenSequence && sequence > writtenProgressSequence) {
                    writtenProgressSequence = sequence
                    writeAtomically(progressFile, encodeProgress(progress))
                }
            }
        }
    }

    private fun readProgress(): SavedProgress? = try {
        decodeProgress(String(progressFile.readFully(), Charsets.UTF_8))
    } catch (e: IOException) {
        null // None saved since the queue.
    } catch (e: Exception) {
        Log.w(TAG, "Ignoring unreadable playback progress", e)
        null
    }

    private fun writeAtomically(target: AtomicFile, content: String) {
        var out: FileOutputStream? = null
        try {
            val bytes = content.toByteArray(Charsets.UTF_8)
            out = target.startWrite()
            out.write(bytes)
            target.finishWrite(out)
        } catch (e: Exception) {
            out?.let(target::failWrite)
            Log.w(TAG, "Could not save ${target.baseFile.name}", e)
        }
    }

    /** Captures the player's queue (main thread). Null when the queue is empty. */
    private fun snapshot(p: Player): SavedQueue? {
        val count = p.mediaItemCount
        if (count == 0) return null
        val current = p.currentMediaItemIndex.coerceIn(0, count - 1)
        val from = if (count <= MAX_ITEMS) 0 else (current - MAX_ITEMS / 4).coerceIn(0, count - MAX_ITEMS)
        val to = minOf(count, from + MAX_ITEMS)

        val items = ArrayList<SavedItem>(to - from)
        var savedCurrent = 0
        var currentKept = false
        for (i in from until to) {
            if (i == current) savedCurrent = items.size
            val saved = toSavedItem(p.getMediaItemAt(i)) ?: continue
            if (i == current) currentKept = true
            items += saved
        }
        if (items.isEmpty()) return null
        return SavedQueue(
            items = items,
            currentIndex = savedCurrent.coerceAtMost(items.lastIndex),
            positionMs = if (currentKept) p.currentPosition.coerceAtLeast(0L) else 0L,
            shuffle = p.shuffleModeEnabled,
            repeatMode = p.repeatMode,
            endlessSourceId = endlessSource(),
        )
    }

    private fun toSavedItem(item: MediaItem): SavedItem? {
        MediaItemFactory.radioRef(item)?.let { ref -> return toSavedStation(item, ref) }
        val ref = MediaItemFactory.songRef(item) ?: return null
        val metadata = item.mediaMetadata
        val extras = metadata.extras
        return SavedItem(
            mediaId = MediaIds.song(ref.sourceId, ref.songId),
            sourceId = ref.sourceId,
            title = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString(),
            album = metadata.albumTitle?.toString(),
            artworkUri = metadata.artworkUri?.toString(),
            durationMs = metadata.durationMs ?: 0L,
            starred = extras?.getBoolean(MediaItemFactory.EXTRA_STARRED) ?: false,
            albumId = extras?.getString(MediaItemFactory.EXTRA_ALBUM_ID),
            artistId = extras?.getString(MediaItemFactory.EXTRA_ARTIST_ID),
            replayGain = MediaItemFactory.replayGainOf(extras),
        )
    }

    /** A station: its name (not the live title it may show) and the stream it was playing. */
    private fun toSavedStation(item: MediaItem, ref: MediaRef.RadioRef): SavedItem? {
        val name = MediaItemFactory.stationName(item) ?: return null
        val configuration = item.localConfiguration ?: return null
        val stream = configuration.uri.toString()
        return SavedItem(
            mediaId = MediaIds.radio(ref.sourceId, ref.stationId),
            sourceId = ref.sourceId,
            title = name,
            artist = null,
            album = null,
            artworkUri = null,
            durationMs = 0L,
            starred = false,
            albumId = null,
            artistId = null,
            streamUri = stream,
            streamMimeType = configuration.mimeType,
        )
    }

    private fun encode(queue: SavedQueue): String = encodeQueue(queue)

    private fun decode(json: String): SavedQueue? = decodeQueue(json)

    companion object {
        private const val TAG = "QueueStore"
        private const val FILE_NAME = "queue.json"
        private const val PROGRESS_FILE_NAME = "queue_progress.json"
        private const val VERSION = 1
        private const val SAVE_DEBOUNCE_MS = 1_000L

        /** How often the position is saved while playing. */
        private const val PROGRESS_SAVE_MS = 15_000L

        /** Upper bound of persisted items, kept around the current one. */
        private const val MAX_ITEMS = 2_000

        private const val K_VERSION = "v"
        private const val K_INDEX = "index"
        private const val K_POSITION = "position"
        private const val K_SHUFFLE = "shuffle"
        private const val K_REPEAT = "repeat"
        private const val K_ITEMS = "items"
        private const val K_MEDIA_ID = "id"
        private const val K_SOURCE_ID = "src"
        private const val K_TITLE = "title"
        private const val K_ARTIST = "artist"
        private const val K_ALBUM = "album"
        private const val K_ARTWORK = "art"
        private const val K_DURATION = "dur"
        private const val K_STARRED = "star"
        private const val K_ALBUM_ID = "albumId"
        private const val K_ARTIST_ID = "artistId"
        private const val K_RG_TRACK_GAIN = "rgTg"
        private const val K_RG_ALBUM_GAIN = "rgAg"
        private const val K_RG_TRACK_PEAK = "rgTp"
        private const val K_RG_ALBUM_PEAK = "rgAp"
        private const val K_STREAM = "stream"
        private const val K_STREAM_MIME = "streamMime"
        private const val K_ENDLESS = "endless"

        /**
         * True when a queue is saved, so playback resumption has something to play. A single file check, cheap enough
         * for a broadcast receiver (see [RaspifyMediaButtonReceiver]).
         */
        fun hasSavedQueue(context: Context): Boolean =
            File(context.applicationContext.filesDir, FILE_NAME).exists()

        /** The queue file's JSON. The newer fields (ReplayGain, stations' streams, endless shuffle) are optional keys. */
        internal fun encodeQueue(queue: SavedQueue): String {
            val items = JSONArray()
            queue.items.forEach { item ->
                val gain = item.replayGain
                items.put(
                    JSONObject()
                        .put(K_MEDIA_ID, item.mediaId)
                        .put(K_SOURCE_ID, item.sourceId)
                        .put(K_TITLE, item.title)
                        .putOpt(K_ARTIST, item.artist)
                        .putOpt(K_ALBUM, item.album)
                        .putOpt(K_ARTWORK, item.artworkUri)
                        .put(K_DURATION, item.durationMs)
                        .put(K_STARRED, item.starred)
                        .putOpt(K_ALBUM_ID, item.albumId)
                        .putOpt(K_ARTIST_ID, item.artistId)
                        .putOpt(K_RG_TRACK_GAIN, gain?.trackGainDb?.toDouble())
                        .putOpt(K_RG_ALBUM_GAIN, gain?.albumGainDb?.toDouble())
                        .putOpt(K_RG_TRACK_PEAK, gain?.trackPeak?.toDouble())
                        .putOpt(K_RG_ALBUM_PEAK, gain?.albumPeak?.toDouble())
                        .putOpt(K_STREAM, item.streamUri)
                        .putOpt(K_STREAM_MIME, item.streamMimeType),
                )
            }
            return JSONObject()
                .put(K_VERSION, VERSION)
                .put(K_INDEX, queue.currentIndex)
                .put(K_POSITION, queue.positionMs)
                .put(K_SHUFFLE, queue.shuffle)
                .put(K_REPEAT, queue.repeatMode)
                .putOpt(K_ENDLESS, queue.endlessSourceId)
                .put(K_ITEMS, items)
                .toString()
        }

        /**
         * Null when [json] is not a queue of this version or holds no usable item. Throws on malformed JSON (the
         * caller deletes such a file). Older files simply lack the optional keys.
         */
        internal fun decodeQueue(json: String): SavedQueue? {
            val root = JSONObject(json)
            if (root.optInt(K_VERSION) != VERSION) return null
            val array = root.optJSONArray(K_ITEMS) ?: return null
            val items = (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val mediaId = o.optString(K_MEDIA_ID)
                val sourceId = o.optString(K_SOURCE_ID)
                if (mediaId.isEmpty() || sourceId.isEmpty()) return@mapNotNull null
                SavedItem(
                    mediaId = mediaId,
                    sourceId = sourceId,
                    title = o.optString(K_TITLE),
                    artist = o.optStringOrNull(K_ARTIST),
                    album = o.optStringOrNull(K_ALBUM),
                    artworkUri = o.optStringOrNull(K_ARTWORK),
                    durationMs = o.optLong(K_DURATION, 0L),
                    starred = o.optBoolean(K_STARRED, false),
                    albumId = o.optStringOrNull(K_ALBUM_ID),
                    artistId = o.optStringOrNull(K_ARTIST_ID),
                    replayGain = o.replayGainOrNull(),
                    streamUri = o.optStringOrNull(K_STREAM),
                    streamMimeType = o.optStringOrNull(K_STREAM_MIME),
                )
            }
            if (items.isEmpty()) return null
            val repeat = root.optInt(K_REPEAT, Player.REPEAT_MODE_OFF)
            return SavedQueue(
                items = items,
                currentIndex = root.optInt(K_INDEX, 0).coerceIn(0, items.lastIndex),
                positionMs = root.optLong(K_POSITION, 0L).coerceAtLeast(0L),
                shuffle = root.optBoolean(K_SHUFFLE, false),
                repeatMode = if (repeat in Player.REPEAT_MODE_OFF..Player.REPEAT_MODE_ALL) repeat else Player.REPEAT_MODE_OFF,
                endlessSourceId = root.optStringOrNull(K_ENDLESS),
            )
        }

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

        /** A finite float stored under [key], or null. */
        private fun JSONObject.optFloatOrNull(key: String): Float? =
            optDouble(key, Double.NaN).takeIf { it.isFinite() }?.toFloat()

        private fun JSONObject.replayGainOrNull(): ReplayGain? {
            val gain = ReplayGain(
                trackGainDb = optFloatOrNull(K_RG_TRACK_GAIN),
                albumGainDb = optFloatOrNull(K_RG_ALBUM_GAIN),
                trackPeak = optFloatOrNull(K_RG_TRACK_PEAK),
                albumPeak = optFloatOrNull(K_RG_ALBUM_PEAK),
            )
            return gain.takeIf { it.trackGainDb != null || it.albumGainDb != null }
        }

        internal fun encodeProgress(progress: SavedProgress): String =
            JSONObject()
                .put(K_VERSION, VERSION)
                .put(K_MEDIA_ID, progress.mediaId)
                .put(K_POSITION, progress.positionMs)
                .toString()

        /** Null when [json] is not a progress record of this version. */
        internal fun decodeProgress(json: String): SavedProgress? {
            val root = JSONObject(json)
            if (root.optInt(K_VERSION) != VERSION) return null
            val mediaId = root.optString(K_MEDIA_ID).takeIf { it.isNotEmpty() } ?: return null
            val position = root.optLong(K_POSITION, -1L).takeIf { it >= 0L } ?: return null
            return SavedProgress(mediaId, position)
        }
    }
}

/** Where playback had got to in a song, saved while playing: [mediaId] is a plain `song/<src>/<id>` id. */
internal data class SavedProgress(val mediaId: String, val positionMs: Long)
