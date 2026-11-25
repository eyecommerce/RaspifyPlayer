package com.raspify.player.data.downloads

import com.raspify.player.artwork.CoverRequest
import com.raspify.player.artwork.artworkSha1Hex
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * The covers pinned for downloaded songs: `filesDir/artwork-pinned`, one file per
 * (source, cover, size), never trimmed. `ArtworkProvider` serves them before its trimmed cache, so a downloaded album
 * keeps its cover in the car without network; `DownloadsRepository` pins a cover when a song finishes downloading
 * and unpins it with the last download that uses it.
 *
 * File names: `<sha1(sourceId|coverArtId)>_<sizePx>` (see [pinnedArtworkFileName]), so every size of one cover shares
 * a prefix and can be found or removed without knowing which sizes exist. Files are written to a temp file and
 * renamed into place, so readers never see a partial image. Every method does disk I/O: call them off the main
 * thread. Nothing here throws on I/O problems (pins are best effort); stateless, so several instances on the same
 * directory (the provider's and the repository's) are fine.
 */
internal class PinnedArtworkStore(private val dir: File) {

    private val tempCounter = AtomicLong()

    /** The pinned file of [request] at exactly its size, or null when it is not pinned. */
    fun exact(request: CoverRequest): File? =
        File(dir, pinnedArtworkFileName(request.sourceId, request.coverArtId, request.sizePx)).takeIf(::isUsable)

    /**
     * A pinned file of [request]'s cover at any size: the smallest one at least as large as requested, otherwise the
     * largest. Used when the exact size is neither pinned nor obtainable (offline). Null when nothing is pinned.
     */
    fun anySize(request: CoverRequest): File? {
        val prefix = pinnedCoverPrefix(request.sourceId, request.coverArtId)
        val names = dir.list() ?: return null
        val sizes = names.mapNotNull { pinnedSizeOf(it, prefix) }
        val size = choosePinnedSize(sizes, request.sizePx) ?: return null
        return File(dir, pinnedArtworkFileName(request.sourceId, request.coverArtId, size)).takeIf(::isUsable)
    }

    /** True when the cover is pinned at [sizePx]. */
    fun isPinned(sourceId: String, coverArtId: String, sizePx: Int): Boolean =
        isUsable(File(dir, pinnedArtworkFileName(sourceId, coverArtId, sizePx)))

    /** Stores [bytes] as the pinned cover; returns false when it could not be written (full storage...). */
    fun pin(sourceId: String, coverArtId: String, sizePx: Int, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
        val name = pinnedArtworkFileName(sourceId, coverArtId, sizePx)
        val temp = File(dir, "$name.${tempCounter.incrementAndGet()}$PINNED_TEMP_SUFFIX")
        return try {
            FileOutputStream(temp).use { it.write(bytes) }
            temp.renameTo(File(dir, name))
        } catch (e: IOException) {
            false
        } catch (e: SecurityException) {
            false
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /** Removes every pinned size of a cover. */
    fun unpin(sourceId: String, coverArtId: String) {
        val prefix = pinnedCoverPrefix(sourceId, coverArtId)
        dir.listFiles()?.forEach { file -> if (pinnedSizeOf(file.name, prefix) != null) file.delete() }
    }

    /**
     * Keeps only the covers whose prefix ([pinnedCoverPrefix]) is in [keepPrefixes]; also deletes temp files left
     * behind by an interrupted write.
     */
    fun retainOnly(keepPrefixes: Set<String>) {
        dir.listFiles()?.forEach { file ->
            val prefix = pinnedPrefixOf(file.name)
            if (prefix == null || prefix !in keepPrefixes) file.delete()
        }
    }

    /** Removes every pinned cover ("Rimuovi tutti i download"). */
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun isUsable(file: File): Boolean = file.isFile && file.length() > 0L
}

private const val PINNED_TEMP_SUFFIX = ".tmp"
private const val PINNED_SIZE_SEPARATOR = '_'

/** The shared name prefix of every pinned size of one cover: lowercase hex sha1 of `sourceId|coverArtId`. */
internal fun pinnedCoverPrefix(sourceId: String, coverArtId: String): String = artworkSha1Hex("$sourceId|$coverArtId")

/** The pinned file name of a cover at [sizePx]: `<pinnedCoverPrefix>_<sizePx>`. */
internal fun pinnedArtworkFileName(sourceId: String, coverArtId: String, sizePx: Int): String =
    "${pinnedCoverPrefix(sourceId, coverArtId)}$PINNED_SIZE_SEPARATOR$sizePx"

/** The size of a pinned file name of the cover with [prefix]; null for other covers, temp files and garbage. */
internal fun pinnedSizeOf(fileName: String, prefix: String): Int? {
    if (!fileName.startsWith(prefix) || fileName.length <= prefix.length + 1) return null
    if (fileName[prefix.length] != PINNED_SIZE_SEPARATOR) return null
    return fileName.substring(prefix.length + 1).toIntOrNull()?.takeIf { it > 0 }
}

/** The cover prefix of a pinned file name; null for temp files and anything that is not a pinned file. */
internal fun pinnedPrefixOf(fileName: String): String? {
    val separator = fileName.lastIndexOf(PINNED_SIZE_SEPARATOR)
    if (separator <= 0) return null
    val prefix = fileName.substring(0, separator)
    return prefix.takeIf { pinnedSizeOf(fileName, it) != null }
}

/** The pinned size to serve for [requested]: the smallest at least as large, otherwise the largest; null if none. */
internal fun choosePinnedSize(available: Collection<Int>, requested: Int): Int? =
    available.filter { it >= requested }.minOrNull() ?: available.maxOrNull()
