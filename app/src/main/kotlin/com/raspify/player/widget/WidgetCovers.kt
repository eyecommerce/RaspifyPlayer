package com.raspify.player.widget

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.util.LruCache
import com.raspify.player.artwork.ArtworkUris
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * The widget's own small cover bitmaps (never a session bitmap). A cover URI from the player is moved
 * to the `ArtworkProvider` thumbnail size, read in this process through the content resolver, and decoded to at most
 * [MAX_PX] on its longer side (RGB_565: covers are opaque, and the bitmap travels in `RemoteViews`). A few recent
 * covers stay in memory, so recompositions and widget sessions do not decode them again.
 */
internal object WidgetCovers {
    private const val TAG = "WidgetCovers"

    /** Longest side of a widget cover, in pixels. */
    const val MAX_PX = 256

    /** Larger artwork files are not read at all. */
    private const val MAX_BYTES = 8 * 1024 * 1024

    private val memory = LruCache<String, Bitmap>(4)

    /** The cover of [uri] when it is already decoded, else null. Never blocks. */
    fun cached(uri: String?): Bitmap? = uri?.let { memory.get(it) }

    /**
     * The cover of [uri] (a content URI), decoded off the main thread; null when there is none, it cannot be read
     * (server offline and not cached) or it is not a content URI.
     */
    suspend fun load(context: Context, uri: String): Bitmap? {
        memory.get(uri)?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val parsed = Uri.parse(uri)
                if (parsed.scheme != ContentResolver.SCHEME_CONTENT) return@withContext null
                val bytes = readBytes(context.applicationContext, thumbnailOf(parsed)) ?: return@withContext null
                decode(bytes)?.also { memory.put(uri, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not load the widget cover", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Out of memory decoding the widget cover", e)
                null
            }
        }
    }

    /**
     * The drawable an own `android.resource://<package>/<type>/<name>` URI points to (radio stations use one), or 0
     * when [uri] is anything else.
     */
    @SuppressLint("DiscouragedApi")
    fun resourceIdOf(context: Context, uri: String?): Int {
        if (uri == null) return 0
        return try {
            val parsed = Uri.parse(uri)
            if (parsed.scheme != ContentResolver.SCHEME_ANDROID_RESOURCE) return 0
            if (parsed.authority != context.packageName) return 0
            val segments = parsed.pathSegments
            if (segments.size != 2 || segments[0] != "drawable") return 0
            context.resources.getIdentifier(segments[1], segments[0], context.packageName)
        } catch (e: Exception) {
            0
        }
    }

    /** An `ArtworkProvider` cover URI moved to the thumbnail size; any other URI unchanged. */
    private fun thumbnailOf(uri: Uri): Uri {
        val request = ArtworkUris.parse(uri) ?: return uri
        return ArtworkUris.cover(request.sourceId, request.coverArtId, ArtworkUris.SIZE_THUMB) ?: uri
    }

    private fun readBytes(context: Context, uri: Uri): ByteArray? {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_BYTES) return null
            }
            return out.toByteArray().takeIf { it.isNotEmpty() }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = coverSampleSize(bounds.outWidth, bounds.outHeight, MAX_PX)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val (width, height) = coverTargetSize(decoded.width, decoded.height, MAX_PX)
        if (width == decoded.width && height == decoded.height) return decoded
        val scaled = Bitmap.createScaledBitmap(decoded, width, height, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }
}
