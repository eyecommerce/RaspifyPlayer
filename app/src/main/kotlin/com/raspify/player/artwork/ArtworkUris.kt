package com.raspify.player.artwork

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.annotation.DrawableRes
import com.raspify.player.BuildConfig

/**
 * Cover art is always addressed through [ArtworkProvider] content URIs:
 * `content://<applicationId>.artwork/cover/<sourceId>/<coverArtId>?size=<px>`.
 *
 * One stable URI per (source, cover, size) works everywhere: Coil in the phone UI, the Media3 notification
 * bitmap loader, and Android Auto (which requires content:// or android.resource:// artwork). It never
 * contains server credentials.
 */
object ArtworkUris {
    const val AUTHORITY = BuildConfig.APPLICATION_ID + ".artwork"

    /** Grid/list thumbnails (UI lists, Android Auto browse items). */
    const val SIZE_THUMB = 300

    /** Detail headers, now playing, notification and Android Auto now playing. */
    const val SIZE_LARGE = 800

    fun cover(sourceId: String, coverArtId: String?, sizePx: Int = SIZE_THUMB): Uri? {
        if (coverArtId.isNullOrEmpty()) return null
        return Uri.Builder()
            .scheme(ContentResolver.SCHEME_CONTENT)
            .authority(AUTHORITY)
            .appendPath("cover")
            .appendPath(sourceId)
            .appendPath(coverArtId)
            .appendQueryParameter("size", sizePx.toString())
            .build()
    }

    /** Parses a URI built by [cover]. */
    fun parse(uri: Uri): CoverRequest? {
        if (uri.authority != AUTHORITY) return null
        val seg = uri.pathSegments
        if (seg.size != 3 || seg[0] != "cover") return null
        val size = uri.getQueryParameter("size")?.toIntOrNull()?.coerceIn(64, 2048) ?: SIZE_THUMB
        return CoverRequest(sourceId = seg[1], coverArtId = seg[2], sizePx = size)
    }

    /** `android.resource://` URI for a drawable, used for Android Auto tab/folder icons. */
    fun resource(context: Context, @DrawableRes res: Int): Uri {
        val r = context.resources
        return Uri.Builder()
            .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(r.getResourcePackageName(res))
            .appendPath(r.getResourceTypeName(res))
            .appendPath(r.getResourceEntryName(res))
            .build()
    }
}

data class CoverRequest(val sourceId: String, val coverArtId: String, val sizePx: Int)
