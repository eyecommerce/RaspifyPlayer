package com.raspify.player.ui.components

import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade

/**
 * A cover image (album, song, playlist or artist picture) loaded with Coil.
 *
 * While loading, when [uri] is null, or when loading fails, a soft brand-tinted gradient with
 * [placeholderIcon] is shown; the real image crossfades in on top of it.
 *
 * @param uri artwork uri, normally from `ArtworkUris.cover(...)` (see also `ui.util.coverUri()` helpers).
 *   Null shows the placeholder only.
 * @param modifier must give the cover a size, e.g. `Modifier.size(56.dp)` or
 *   `Modifier.fillMaxWidth().aspectRatio(1f)`.
 * @param shape clip shape; defaults to the theme's medium (14dp) rounded corners. Use `CircleShape` for artists.
 * @param contentDescription accessibility label; null when the surrounding text already describes it.
 * @param placeholderIcon icon drawn in the placeholder (e.g. `Icons.Rounded.Person` for artists).
 */
@Composable
fun CoverArt(
    uri: Uri?,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
    contentDescription: String? = null,
    placeholderIcon: ImageVector = Icons.Rounded.Album,
) {
    val colors = MaterialTheme.colorScheme
    val placeholderBrush = remember(colors.primary, colors.surfaceContainerHighest, colors.surfaceContainerLow) {
        Brush.linearGradient(
            listOf(
                colors.primary.copy(alpha = 0.20f).compositeOver(colors.surfaceContainerHighest),
                colors.surfaceContainerLow,
            ),
        )
    }
    val description = contentDescription
    val semanticsModifier = if (description != null) {
        Modifier.semantics {
            this.contentDescription = description
            role = Role.Image
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(semanticsModifier)
            .clip(shape)
            .background(placeholderBrush),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = placeholderIcon,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(0.4f),
            tint = colors.onSurfaceVariant.copy(alpha = 0.6f),
        )
        if (uri != null) {
            val context = LocalContext.current
            val request = remember(uri, context) {
                ImageRequest.Builder(context)
                    .data(uri)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

/** Source size of the backdrop image when the platform can blur it (Android 12+). */
private const val BLUR_SOURCE_SIZE_PX = 256

/** Source size of the fallback backdrop: a tiny image scaled up looks blurred enough under a scrim. */
private const val FALLBACK_SOURCE_SIZE_PX = 20

/**
 * A full-bleed, heavily blurred version of the artwork, for immersive backdrops (detail headers, Now
 * Playing). It draws only the image: put your own scrim/gradient on top so content stays readable.
 *
 * On Android 12+ the image is blurred with `Modifier.blur`; on older versions a tiny downsampled copy is
 * scaled up, which gives a similar soft look without RenderEffect.
 *
 * @param artworkUri the artwork; null draws nothing (the background shows through).
 * @param modifier usually `Modifier.matchParentSize()` / `fillMaxSize()` inside the area to cover.
 * @param blurRadius blur strength on Android 12+.
 */
@Composable
fun ArtworkBackdrop(
    artworkUri: Uri?,
    modifier: Modifier = Modifier,
    blurRadius: Dp = 48.dp,
) {
    if (artworkUri == null) return
    val context = LocalContext.current
    val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val request = remember(artworkUri, canBlur, context) {
        ImageRequest.Builder(context)
            .data(artworkUri)
            .size(if (canBlur) BLUR_SOURCE_SIZE_PX else FALLBACK_SOURCE_SIZE_PX)
            .crossfade(true)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = if (canBlur) modifier.blur(blurRadius, BlurredEdgeTreatment.Rectangle) else modifier,
    )
}
