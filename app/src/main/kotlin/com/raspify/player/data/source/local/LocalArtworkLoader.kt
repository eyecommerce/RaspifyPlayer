package com.raspify.player.data.source.local

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.MediaStore
import android.util.Size
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Loads album cover art for the on-device library as JPEG/PNG/WebP bytes of roughly the requested size.
 *
 * Order of attempts:
 * 1. MediaStore: `ContentResolver.loadThumbnail` on the album URI (API 29+), or the legacy
 *    `content://media/external/audio/albumart/<id>` file below API 29.
 * 2. The picture embedded in the album's first track (MediaMetadataRetriever).
 *
 * Blocking: call on an IO thread, after the audio permission has been checked.
 */
internal class LocalArtworkLoader(private val context: Context) {

    /** Cover for [albumId] at about [sizePx] square, or null when the album has no artwork. */
    fun load(albumId: Long, sizePx: Int): ByteArray? {
        val size = sizePx.coerceIn(MIN_SIZE_PX, MAX_SIZE_PX)
        val stored = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            loadThumbnail(albumId, size)
        } else {
            loadLegacyAlbumArt(albumId, size)
        }
        return stored ?: loadEmbeddedPicture(albumId, size)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun loadThumbnail(albumId: Long, size: Int): ByteArray? {
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId)
        val bitmap = try {
            context.contentResolver.loadThumbnail(uri, Size(size, size), null)
        } catch (e: IOException) {
            return null // No artwork for this album.
        } catch (e: RuntimeException) {
            return null
        }
        return try {
            encodeJpeg(bitmap, size)
        } finally {
            bitmap.recycle()
        }
    }

    private fun loadLegacyAlbumArt(albumId: Long, size: Int): ByteArray? {
        val uri = ContentUris.withAppendedId(LEGACY_ALBUM_ART_URI, albumId)
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: IOException) {
            null // FileNotFoundException: no artwork for this album.
        } catch (e: RuntimeException) {
            null
        }
        return bytes?.let { downscale(it, size) }
    }

    private fun loadEmbeddedPicture(albumId: Long, size: Int): ByteArray? {
        val trackUri = try {
            firstTrackUri(albumId)
        } catch (e: RuntimeException) {
            null
        } ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, trackUri)
            retriever.embeddedPicture?.let { downscale(it, size) }
        } catch (e: RuntimeException) {
            null
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // Nothing useful to do if releasing fails.
            }
        }
    }

    private fun firstTrackUri(albumId: Long): Uri? {
        val cursor = context.contentResolver.queryCompat(
            uri = SONGS_URI,
            projection = arrayOf(BaseColumns._ID),
            selection = "${MediaStore.Audio.AudioColumns.ALBUM_ID} = ? AND $MUSIC_SELECTION",
            selectionArgs = arrayOf(albumId.toString()),
            sortOrder = MediaStore.Audio.AudioColumns.TRACK,
            limit = 1,
        ) ?: return null
        return cursor.use { c ->
            if (c.moveToFirst()) ContentUris.withAppendedId(SONGS_URI, c.getLong(0)) else null
        }
    }

    /**
     * Returns [bytes] unchanged when they already are a small enough JPEG/PNG/WebP; otherwise decodes with
     * subsampling and re-encodes as JPEG at most [size] px on the longest side. Null when undecodable.
     */
    private fun downscale(bytes: ByteArray, size: Int): ByteArray? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        val mimeType: String? = bounds.outMimeType
        if (longest <= size * 5 / 4 && mimeType != null && mimeType in PASSTHROUGH_MIME_TYPES) return bytes

        var sample = 1
        while (longest / (sample * 2) >= size) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (e: OutOfMemoryError) {
            null
        } ?: return null
        return try {
            encodeJpeg(decoded, size)
        } finally {
            decoded.recycle()
        }
    }

    /** Scales [bitmap] down to at most [size] px on the longest side and encodes it as JPEG. Does not recycle it. */
    private fun encodeJpeg(bitmap: Bitmap, size: Int): ByteArray? {
        val source = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            bitmap
        }
        val longest = maxOf(source.width, source.height)
        val scaled = if (longest > size) {
            val factor = size.toFloat() / longest
            Bitmap.createScaledBitmap(
                source,
                (source.width * factor).roundToInt().coerceAtLeast(1),
                (source.height * factor).roundToInt().coerceAtLeast(1),
                true,
            )
        } else {
            source
        }
        return try {
            val out = ByteArrayOutputStream()
            if (scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                out.toByteArray().takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } finally {
            if (scaled !== source) scaled.recycle()
            if (source !== bitmap) source.recycle()
        }
    }

    private companion object {
        const val MIN_SIZE_PX = 64
        const val MAX_SIZE_PX = 2048
        const val JPEG_QUALITY = 90
        val LEGACY_ALBUM_ART_URI: Uri = Uri.parse("content://media/external/audio/albumart")
        val PASSTHROUGH_MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp")
    }
}
