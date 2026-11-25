@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.session.MediaSession
import com.google.common.base.Function
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlin.math.max
import kotlin.math.min

/**
 * Artwork loader for the media session, used by the notification, the lock screen, Bluetooth and Android Auto.
 *
 * It works around a crash seen on several Android 15 ROMs:
 * `IllegalArgumentException: cannot use a recycled source in createBitmap`, thrown from
 * `MediaSession.setMetadata` -> `MediaMetadata.Builder.scaleBitmap`. When the framework has to downscale an
 * oversized artwork bitmap, those ROMs recycle the source. Media3 then sends that cached, already recycled
 * instance again on the next metadata update.
 *
 * Media3 already limits artwork size, but only to the AOSP limit (`config_mediaMetadataBitmapMaxSize`, 320dp,
 * read through `Resources.getSystem()`). Seen on some custom Android 15 ROMs: their
 * MediaSession uses `integer/config_maxBitmapSizePx` (480 px) instead, and their `scaleBitmap` calls `recycle()` on
 * the caller's bitmap. The fix is to make sure the framework never has to scale:
 *  - Every bitmap is downscaled here to [limitPx]: the smallest of Media3's limit, the AOSP dimen read through
 *    the app's resources (they differ when the app density differs from the system density) and the ROM pixel
 *    limit when the device defines it, minus a small rounding margin.
 *  - The server cover ([MediaMetadata.artworkUri], already sized by us) wins over artwork embedded in the audio
 *    file ([MediaMetadata.artworkData]), which can be several megapixels.
 *  - A cached bitmap is reused only if it has not been recycled.
 *
 * App drawables addressed as `android.resource://` URIs (the `ic_auto_radio` artwork of internet radio items) are
 * vectors that no bitmap decoder reads: they are drawn on the dark brand surface instead.
 */
class SessionBitmapLoader(context: Context, dataSourceFactory: DataSource.Factory) : BitmapLoader {

    private val appContext: Context = context.applicationContext

    /** Maximum width/height of any bitmap handed to the session. */
    val limitPx: Int = computeLimit(context.applicationContext)

    private val delegate: BitmapLoader = DataSourceBitmapLoader.Builder(context.applicationContext)
        .setDataSourceFactory(dataSourceFactory)
        .setMaximumOutputDimension(limitPx)
        .build()

    private val lock = Any()
    private var cachedKey: Any? = null
    private var cachedBitmap: Bitmap? = null

    override fun supportsMimeType(mimeType: String): Boolean = delegate.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        cached(DataKey(data)) { delegate.decodeBitmap(data) }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        if (uri.scheme == ContentResolver.SCHEME_ANDROID_RESOURCE) return cached(uri.toString()) { drawResource(uri) }
        return cached(uri.toString()) { delegate.loadBitmap(uri) }
    }

    /** Draws one of the app's drawables (`android.resource://<package>/<type>/<name>`) centered on a dark square. */
    @SuppressLint("DiscouragedApi") // The URI names the resource; there is no id to look up instead.
    private fun drawResource(uri: Uri): ListenableFuture<Bitmap> = try {
        val segments = uri.pathSegments
        require(uri.authority == appContext.packageName && segments.size == 2) { "Unsupported resource $uri" }
        val id = appContext.resources.getIdentifier(segments[1], segments[0], appContext.packageName)
        require(id != 0) { "Unknown resource $uri" }
        val drawable = checkNotNull(ContextCompat.getDrawable(appContext, id)) { "No drawable $uri" }
        val size = min(limitPx, RESOURCE_ARTWORK_PX)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(RESOURCE_BACKGROUND)
        val inset = size / 4
        drawable.setBounds(inset, inset, size - inset, size - inset)
        drawable.draw(canvas)
        Futures.immediateFuture(bitmap)
    } catch (e: Exception) {
        Futures.immediateFailedFuture(e)
    }

    /** Prefers our own cover URI over artwork embedded in the stream (see class docs). */
    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? {
        metadata.artworkUri?.let { return loadBitmap(it) }
        metadata.artworkData?.let { return decodeBitmap(it) }
        return null
    }

    private fun cached(key: Any, load: () -> ListenableFuture<Bitmap>): ListenableFuture<Bitmap> {
        synchronized(lock) {
            val hit = cachedBitmap
            if (hit != null && !hit.isRecycled && cachedKey == key) return Futures.immediateFuture(hit)
        }
        return Futures.transform(
            load(),
            Function<Bitmap, Bitmap> { loaded ->
                val fitted = fit(checkNotNull(loaded) { "Bitmap loader returned null" })
                synchronized(lock) {
                    cachedKey = key
                    cachedBitmap = fitted
                }
                fitted
            },
            MoreExecutors.directExecutor(),
        )
    }

    /** Returns [bitmap] if it already fits in [limitPx], otherwise a downscaled copy (truncating, so never larger). */
    private fun fit(bitmap: Bitmap): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= limitPx && height <= limitPx) return bitmap
        val scale = min(limitPx.toFloat() / width, limitPx.toFloat() / height)
        return Bitmap.createScaledBitmap(
            bitmap,
            max(1, (width * scale).toInt()),
            max(1, (height * scale).toInt()),
            /* filter = */ true,
        )
    }

    /** Content-based key for embedded artwork bytes. */
    private class DataKey(val data: ByteArray) {
        private val hash = data.contentHashCode()

        override fun equals(other: Any?): Boolean =
            other is DataKey && other.hash == hash && other.data.contentEquals(data)

        override fun hashCode(): Int = hash
    }

    private companion object {
        /** Absorbs rounding differences between the two ways of reading the dimension. */
        const val MARGIN_PX = 4
        const val MIN_LIMIT_PX = 128

        /** Size of drawn resource artwork, and its background (the brand surface, #1E2027). */
        const val RESOURCE_ARTWORK_PX = 320
        const val RESOURCE_BACKGROUND = 0xFF1E2027.toInt()

        fun computeLimit(context: Context): Int {
            val media3Limit = MediaSession.getBitmapDimensionLimit(context)
            // AOSP: MediaSession limits artwork to this dimen (320dp), read here through the app's resources.
            val frameworkLimit = systemResource(context, "config_mediaMetadataBitmapMaxSize", "dimen") { id ->
                context.resources.getDimensionPixelSize(id)
            }
            // Some custom ROMs (seen on Android 15) replace that with a raw pixel integer (e.g. 480 px) and
            // their MediaMetadata.Builder.scaleBitmap recycles the caller's bitmap after scaling. Media3 then
            // reuses that recycled instance from its cache, so we must never exceed this limit either.
            val romLimit = systemResource(context, "config_maxBitmapSizePx", "integer") { id ->
                context.resources.getInteger(id)
            }
            return max(MIN_LIMIT_PX, minOf(media3Limit, frameworkLimit, romLimit) - MARGIN_PX)
        }

        /** Reads an `android:` resource by name if this device defines it; [Int.MAX_VALUE] otherwise. */
        private inline fun systemResource(context: Context, name: String, type: String, read: (Int) -> Int): Int =
            runCatching {
                val id = Resources.getSystem().getIdentifier(name, type, "android")
                if (id != 0) read(id).takeIf { it > 0 } ?: Int.MAX_VALUE else Int.MAX_VALUE
            }.getOrDefault(Int.MAX_VALUE)
    }
}
