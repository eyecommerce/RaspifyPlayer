package com.raspify.player.artwork

import com.raspify.player.data.source.SourceException
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Thread-safe disk cache behind [ArtworkProvider]: one file per (source, cover, size) in [dir].
 *
 * - Hits are served straight from disk; their modification time is refreshed (at most daily) so trimming
 *   evicts the least recently used covers first.
 * - Misses run the caller's fetch exactly once per key, even when Coil, the notification and Android Auto ask
 *   for the same cover at the same time: later callers wait for the first one's result.
 * - Files are written to a temp file and renamed into place, so readers never see partial images.
 * - Misses are remembered in memory, never persisted, so a grid scrolling back and forth does not ask again for
 *   every cover: a definite miss (no artwork, unknown source) for [NEGATIVE_TTL_MS]; a failure that may clear up
 *   by itself (server offline or slow, network switch, timeout, credentials) only for [TRANSIENT_MISS_TTL_MS], so
 *   covers come back soon after the connection does. A missing audio permission is not remembered: checking it
 *   costs nothing, and the covers must appear as soon as it is granted.
 * - The directory is trimmed to [maxBytes] on a background thread every [TRIM_EVERY_WRITES] writes and once per
 *   process, never on the request path.
 *
 * @param clock monotonic milliseconds, for the miss expiry (replaceable in tests).
 */
internal class ArtworkCache(
    private val dir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: () -> Long = { monotonicMillis() },
) {
    private val inFlight = ConcurrentHashMap<String, FutureTask<File>>()
    private val recentMisses = ConcurrentHashMap<String, Long>()
    private val tempCounter = AtomicLong()
    private val writesSinceTrim = AtomicInteger()
    private val trimRunning = AtomicBoolean(false)
    private val startupTrimScheduled = AtomicBoolean(false)

    /** Stable file name for a request: sha1 of `sourceId|coverArtId|size` (see [artworkCacheFileName]). */
    fun keyOf(request: CoverRequest): String = artworkCacheFileName(request)

    /**
     * Returns the cached file for [key], calling [fetch] on a miss. [fetch] runs on the calling thread and may block.
     *
     * @throws FileNotFoundException when there is no artwork, the fetch failed or failed recently.
     */
    fun getOrFetch(key: String, fetch: () -> ByteArray?): File {
        if (startupTrimScheduled.compareAndSet(false, true)) scheduleTrim()
        cachedFile(key)?.let { return it }
        throwIfRecentlyMissing(key)

        val task = FutureTask<File> { load(key, fetch) }
        val running = inFlight.putIfAbsent(key, task)
        if (running != null) return await(running)
        try {
            task.run()
        } finally {
            inFlight.remove(key, task)
        }
        return await(task)
    }

    /** MIME type sniffed from the cached file's magic bytes, or null when not cached or unrecognised. */
    fun mimeTypeOf(key: String): String? = sniffImageFile(File(dir, key))

    private fun load(key: String, fetch: () -> ByteArray?): File {
        // Another caller may have finished between our cache check and registering this task.
        cachedFile(key)?.let { return it }
        val bytes = try {
            fetch()
        } catch (e: Exception) {
            missTtlFor(e)?.let { rememberMiss(key, it) }
            throw FileNotFoundException("Artwork fetch failed: ${e.message}").apply { initCause(e) }
        }
        if (bytes == null || bytes.isEmpty()) {
            rememberMiss(key, NEGATIVE_TTL_MS)
            throw FileNotFoundException("No artwork available")
        }
        val file = write(key, bytes)
        recentMisses.remove(key)
        if (writesSinceTrim.incrementAndGet() >= TRIM_EVERY_WRITES) scheduleTrim()
        return file
    }

    private fun await(task: FutureTask<File>): File = try {
        task.get()
    } catch (e: ExecutionException) {
        val cause = e.cause
        throw cause as? FileNotFoundException
            ?: FileNotFoundException("Artwork unavailable").apply { initCause(cause) }
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw FileNotFoundException("Interrupted while waiting for artwork")
    }

    /** The cached file when present and non-empty, without fetching; refreshes its LRU timestamp at most daily. */
    fun cachedFile(key: String): File? {
        val file = File(dir, key)
        val modified = file.lastModified() // 0 when the file does not exist
        if (modified == 0L || file.length() <= 0L) return null
        val now = System.currentTimeMillis()
        if (now - modified > TOUCH_INTERVAL_MS) file.setLastModified(now)
        return file
    }

    private fun write(key: String, bytes: ByteArray): File {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create $dir")
        val target = File(dir, key)
        val temp = File(dir, "$key.${tempCounter.incrementAndGet()}$TEMP_SUFFIX")
        try {
            FileOutputStream(temp).use { it.write(bytes) }
            if (!temp.renameTo(target)) throw IOException("Cannot move artwork into place")
        } finally {
            if (temp.exists()) temp.delete() // Only left behind when something failed.
        }
        return target
    }

    private fun throwIfRecentlyMissing(key: String) {
        val expiresAt = recentMisses[key] ?: return
        if (clock() < expiresAt) throw FileNotFoundException("Artwork recently unavailable")
        recentMisses.remove(key, expiresAt)
    }

    /**
     * How long a failed fetch is remembered: long for a definite miss, short for anything that may clear up by
     * itself (network, server, credentials, timeouts, unexpected errors), not at all for a missing permission.
     */
    private fun missTtlFor(error: Exception): Long? = when ((error as? SourceException)?.reason) {
        SourceException.Reason.NOT_FOUND -> NEGATIVE_TTL_MS
        SourceException.Reason.PERMISSION -> null
        else -> TRANSIENT_MISS_TTL_MS
    }

    private fun rememberMiss(key: String, ttlMs: Long) {
        val now = clock()
        if (recentMisses.size >= MAX_REMEMBERED_MISSES) {
            recentMisses.entries.removeAll { it.value <= now }
            if (recentMisses.size >= MAX_REMEMBERED_MISSES) recentMisses.clear()
        }
        recentMisses[key] = now + ttlMs
    }

    private fun scheduleTrim() {
        if (!trimRunning.compareAndSet(false, true)) return
        writesSinceTrim.set(0)
        thread(name = "artwork-cache-trim", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            try {
                trim()
            } catch (e: Exception) {
                // Best effort: the next write schedules another attempt.
            } finally {
                trimRunning.set(false)
            }
        }
    }

    /** Deletes stale temp files, then the least recently used covers until the cache is below 80% of the limit. */
    private fun trim() {
        val files = dir.listFiles() ?: return
        val now = System.currentTimeMillis()
        val entries = ArrayList<Entry>(files.size)
        for (file in files) {
            if (!file.isFile) continue
            val modified = file.lastModified()
            if (file.name.endsWith(TEMP_SUFFIX)) {
                if (now - modified > STALE_TEMP_MS) file.delete()
                continue
            }
            entries += Entry(file, file.length(), modified)
        }
        var total = entries.sumOf { it.size }
        if (total <= maxBytes) return
        val target = maxBytes / 10 * 8
        for (entry in entries.sortedBy { it.modified }) {
            if (total <= target) break
            // Never evict something just written or served: a reader may be about to open it.
            if (now - entry.modified < MIN_AGE_TO_EVICT_MS) continue
            if (entry.file.delete()) total -= entry.size
        }
    }

    /** Snapshot of a cache file, so sorting is not affected by concurrent touches. */
    private class Entry(val file: File, val size: Long, val modified: Long)

    private companion object {
        const val DEFAULT_MAX_BYTES = 250L * 1024 * 1024
        const val NEGATIVE_TTL_MS = 2 * 60 * 1000L
        const val TRANSIENT_MISS_TTL_MS = 15 * 1000L
        const val MAX_REMEMBERED_MISSES = 4096
        const val TRIM_EVERY_WRITES = 100
        const val TOUCH_INTERVAL_MS = 24 * 60 * 60 * 1000L
        const val STALE_TEMP_MS = 10 * 60 * 1000L
        const val MIN_AGE_TO_EVICT_MS = 60 * 1000L
        const val TEMP_SUFFIX = ".tmp"

        fun monotonicMillis(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
    }
}

/** Directory (under `cacheDir`) of the trimmed artwork cache served by [ArtworkProvider]. */
internal const val ARTWORK_CACHE_DIR_NAME = "artwork"

/**
 * Directory (under `filesDir`) of the covers pinned for downloaded songs: never trimmed, served before the cache
 * (see `data/downloads/PinnedArtwork.kt`).
 */
internal const val ARTWORK_PINNED_DIR_NAME = "artwork-pinned"

/** The [ArtworkCache] file name of a request: lowercase hex sha1 of `sourceId|coverArtId|size`. */
internal fun artworkCacheFileName(request: CoverRequest): String =
    artworkSha1Hex("${request.sourceId}|${request.coverArtId}|${request.sizePx}")

/** Lowercase hex SHA-1 of [text] (UTF-8). */
internal fun artworkSha1Hex(text: String): String {
    val digest = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        for (b in digest) {
            val v = b.toInt() and 0xFF
            append(ARTWORK_HEX_DIGITS[v ushr 4])
            append(ARTWORK_HEX_DIGITS[v and 0x0F])
        }
    }
}

private const val ARTWORK_HEX_DIGITS = "0123456789abcdef"
private const val ARTWORK_SNIFF_BYTES = 12

/** The image type of [file] sniffed from its first bytes; null when it is missing, unreadable or not an image. */
internal fun sniffImageFile(file: File): String? {
    if (!file.isFile) return null
    val header = ByteArray(ARTWORK_SNIFF_BYTES)
    val read = try {
        FileInputStream(file).use { readUpTo(it, header) }
    } catch (e: IOException) {
        return null
    }
    return sniffImageMimeType(header, read)
}

/** Fills [buffer] as far as the stream allows; returns the number of bytes read. */
private fun readUpTo(input: InputStream, buffer: ByteArray): Int {
    var total = 0
    while (total < buffer.size) {
        val n = input.read(buffer, total, buffer.size - total)
        if (n < 0) break
        total += n
    }
    return total
}

/** Recognises JPEG, PNG, WebP and GIF from their first bytes; null for anything else. */
internal fun sniffImageMimeType(header: ByteArray, length: Int): String? {
    fun byteAt(i: Int): Int = header[i].toInt() and 0xFF
    fun asciiAt(offset: Int, text: String): Boolean =
        length >= offset + text.length && text.indices.all { byteAt(offset + it) == text[it].code }
    return when {
        length >= 3 && byteAt(0) == 0xFF && byteAt(1) == 0xD8 && byteAt(2) == 0xFF -> "image/jpeg"
        length >= 8 && byteAt(0) == 0x89 && asciiAt(1, "PNG") -> "image/png"
        asciiAt(0, "RIFF") && asciiAt(8, "WEBP") -> "image/webp"
        asciiAt(0, "GIF8") -> "image/gif"
        else -> null
    }
}
