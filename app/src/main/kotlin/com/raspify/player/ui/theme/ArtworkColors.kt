package com.raspify.player.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Colors extracted from a cover with [Palette]. Theme independent: use [accentOn] and [backdrop] to get
 * colors adjusted for the current background, or wrap content in [ArtworkTheme] to tint Material
 * components automatically.
 *
 * @property dominant the most represented color of the artwork.
 * @property vibrant the most saturated mid-tone color, null for greyish artwork.
 * @property lightVibrant a bright saturated color, if any.
 * @property darkVibrant a deep saturated color, if any.
 * @property muted a low-saturation mid-tone color, if any.
 * @property lightMuted a pale low-saturation color, if any.
 * @property darkMuted a dark low-saturation color, if any (ideal for dark backdrops).
 */
@Immutable
data class ArtworkColors(
    val dominant: Color,
    val vibrant: Color?,
    val lightVibrant: Color?,
    val darkVibrant: Color?,
    val muted: Color?,
    val lightMuted: Color?,
    val darkMuted: Color?,
) {
    /**
     * An accent color derived from the artwork that reaches at least [minContrast] against [background]:
     * the lightness is pushed away from the background until the contrast is good enough.
     */
    fun accentOn(background: Color, minContrast: Double = 4.5): Color {
        val dark = background.luminance() < 0.5f
        val seed = if (dark) {
            vibrant ?: lightVibrant ?: muted ?: lightMuted ?: dominant
        } else {
            darkVibrant ?: vibrant ?: muted ?: darkMuted ?: dominant
        }
        return seed.withMinContrast(background, minContrast)
    }

    /**
     * A calm, desaturated color for gradients and backdrops behind content: deep in a dark theme
     * (white text stays readable on it), pale in a light theme (dark text stays readable).
     */
    fun backdrop(darkTheme: Boolean): Color {
        val seed = if (darkTheme) {
            darkMuted ?: darkVibrant ?: muted ?: dominant
        } else {
            lightMuted ?: lightVibrant ?: muted ?: dominant
        }
        val hsl = seed.toHsl()
        val saturation = hsl[1].coerceAtMost(if (darkTheme) 0.55f else 0.5f)
        val lightness = if (darkTheme) hsl[2].coerceIn(0.14f, 0.24f) else hsl[2].coerceIn(0.82f, 0.90f)
        return hslColor(hsl[0], saturation, lightness)
    }
}

/**
 * Returns the [ArtworkColors] of the image at [uri], or null while unknown (no artwork, still loading the
 * first time, or the image could not be decoded).
 *
 * The bitmap is loaded with Coil at a small size in software memory (`allowHardware(false)`) and the
 * palette is computed on [Dispatchers.Default]; results are cached per uri for the whole process, so
 * revisiting an album or track is instant. While a *new* uri loads, the colors of the previous one are
 * kept to avoid flashing back to the brand colors between tracks.
 */
@Composable
fun rememberArtworkColors(uri: Uri?): ArtworkColors? {
    val context = LocalContext.current.applicationContext
    val key = uri?.toString()
    val cached = remember(key) { key?.let(ArtworkColorCache::get) }
    var loaded by remember { mutableStateOf<ArtworkColors?>(null) }
    LaunchedEffect(key) {
        loaded = when {
            uri == null -> null
            cached != null -> cached
            else -> loadArtworkColors(context, uri)
        }
    }
    return if (key == null) null else cached ?: loaded
}

/** Process-wide cache of extracted colors, keyed by artwork uri. */
private object ArtworkColorCache {
    private val cache = LruCache<String, ArtworkColors>(128)

    fun get(key: String): ArtworkColors? = cache.get(key)

    fun put(key: String, colors: ArtworkColors) {
        cache.put(key, colors)
    }
}

/** Side of the square bitmap used for palette extraction: plenty for a good palette, cheap to decode. */
private const val PALETTE_BITMAP_SIZE_PX = 128

private suspend fun loadArtworkColors(context: Context, uri: Uri): ArtworkColors? {
    return try {
        val request = ImageRequest.Builder(context)
            .data(uri)
            .size(PALETTE_BITMAP_SIZE_PX)
            .allowHardware(false)
            .build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return null
        val colors = withContext(Dispatchers.Default) {
            val image = result.image.toBitmap()
            // Palette needs to read pixels: never hand it a hardware bitmap.
            val bitmap = if (image.config == Bitmap.Config.HARDWARE) image.copy(Bitmap.Config.ARGB_8888, false) else image
            Palette.from(bitmap).maximumColorCount(16).generate().toArtworkColors()
        }
        colors?.also { ArtworkColorCache.put(uri.toString(), it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

private fun Palette.toArtworkColors(): ArtworkColors? {
    val dominant = dominantSwatch?.rgb ?: return null
    return ArtworkColors(
        dominant = Color(dominant),
        vibrant = vibrantSwatch?.let { Color(it.rgb) },
        lightVibrant = lightVibrantSwatch?.let { Color(it.rgb) },
        darkVibrant = darkVibrantSwatch?.let { Color(it.rgb) },
        muted = mutedSwatch?.let { Color(it.rgb) },
        lightMuted = lightMutedSwatch?.let { Color(it.rgb) },
        darkMuted = darkMutedSwatch?.let { Color(it.rgb) },
    )
}

// ---- Color math helpers (HSL + WCAG contrast), shared with ArtworkTheme. ----

internal fun Color.toHsl(): FloatArray = FloatArray(3).also { ColorUtils.colorToHSL(toArgb(), it) }

internal fun hslColor(hue: Float, saturation: Float, lightness: Float): Color =
    Color(ColorUtils.HSLToColor(floatArrayOf(hue, saturation.coerceIn(0f, 1f), lightness.coerceIn(0f, 1f))))

/** WCAG contrast ratio between two colors; [background] is treated as opaque. */
internal fun contrastRatio(foreground: Color, background: Color): Double =
    ColorUtils.calculateContrast(foreground.copy(alpha = 1f).toArgb(), background.copy(alpha = 1f).toArgb())

/** Moves the lightness of this color away from [background] until the contrast reaches [minContrast]. */
internal fun Color.withMinContrast(background: Color, minContrast: Double): Color {
    if (contrastRatio(this, background) >= minContrast) return this
    val hsl = toHsl()
    val step = if (background.luminance() < 0.5f) 0.03f else -0.03f
    var candidate = this
    repeat(34) {
        hsl[2] = (hsl[2] + step).coerceIn(0f, 1f)
        candidate = hslColor(hsl[0], hsl[1], hsl[2])
        if (contrastRatio(candidate, background) >= minContrast) return candidate
    }
    return candidate
}

/** Black-ish or white content color, whichever reads better on this color. */
internal fun Color.bestContentColor(): Color {
    val light = Color.White
    val dark = Color(0xFF111216)
    return if (contrastRatio(light, this) >= contrastRatio(dark, this)) light else dark
}
