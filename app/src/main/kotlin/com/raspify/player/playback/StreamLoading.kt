@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingSeekMap
import androidx.media3.extractor.SeekMap
import kotlin.math.roundToLong

/*
 * How PlaybackService's player loads songs from servers: which URL it requests (StreamQualityDataSourceFactory) and
 * how it reads transcoded streams (streamExtractorsFactory).
 */

/**
 * Data sources that request a server stream at the stream quality in force when its song starts loading, not the
 * one written into its URL when the queue was built. A queue started at home on Wi-Fi and played in the car on mobile
 * data then follows the mobile setting (and vice versa), and so does a change of the setting during playback.
 *
 * ExoPlayer creates one data source per queue entry it loads, and every request for that entry (first load, seeks,
 * retries) goes through it. The quality is chosen on the first request and then kept for the life of the data
 * source, so seeks and retries never mix two encodings of one song. The next song, or the same one played again,
 * gets the network and settings of that moment. The playlist itself is never touched: no change to the queue, its
 * shuffle order or what controllers see.
 *
 * @param upstream the http data sources (OkHttp).
 * @param requalify the URL moved to the current quality, or unchanged when it is not a server stream (see
 *   [com.raspify.player.data.source.SourceManager.withCurrentQuality]). Runs on the loader thread: no I/O.
 */
internal class StreamQualityDataSourceFactory(
    private val upstream: DataSource.Factory,
    private val requalify: (String) -> String,
) : DataSource.Factory {

    override fun createDataSource(): DataSource = ResolvingDataSource(upstream.createDataSource(), PinnedQuality())

    /** One per data source: the URL chosen on the first request, reused by every later request. */
    private inner class PinnedQuality : ResolvingDataSource.Resolver {
        @Volatile
        private var pinned: Pair<Uri, Uri>? = null

        override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
            val requested = dataSpec.uri
            val target = pinned?.takeIf { it.first == requested }?.second
                ?: Uri.parse(requalify(requested.toString())).also { pinned = requested to it }
            return if (target == requested) dataSpec else dataSpec.withUri(target)
        }
    }
}

/**
 * The player's extractors, set up for transcoded server streams.
 *
 * A server sends a transcode (e.g. MP3 at 128 kbps) while it is still encoding it: no Content-Length and no MP3 seek
 * header. By default such a stream counts as unseekable live content: seeking does nothing, playback resumption
 * starts the song from 0:00, and a network error mid-song restarts it from the beginning. So:
 *  - constant bitrate seeking is allowed without a known length: a transcode is encoded at a constant bitrate, so a
 *    time maps to a byte offset (the server answers a range request into a running transcode from the start, and
 *    the data source skips ahead);
 *  - the duration the server announces in `X-Content-Duration` (Navidrome) is used while the stream itself has
 *    none, so it is no longer taken for live content and a load that fails resumes where it stopped.
 *
 * Files with a known length (local files, original quality) are read as before, except that an MP3 whose own seek
 * header cannot seek now falls back to constant bitrate seeking instead of not seeking at all.
 */
internal fun streamExtractorsFactory(): ExtractorsFactory = DurationHintExtractorsFactory(
    DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setConstantBitrateSeekingAlwaysEnabled(true),
)

/**
 * The `X-Content-Duration` response header (seconds, e.g. `288.03`) in microseconds; null when absent or invalid.
 * Header names are compared ignoring case.
 */
internal fun contentDurationUs(responseHeaders: Map<String, List<String>>): Long? {
    val value = responseHeaders.entries
        .firstOrNull { (name, _) -> name.equals(HEADER_CONTENT_DURATION, ignoreCase = true) }
        ?.value
        ?.firstOrNull()
        ?: return null
    val seconds = value.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    return (seconds * C.MICROS_PER_SECOND).roundToLong()
}

private const val HEADER_CONTENT_DURATION = "X-Content-Duration"

/** Hands the duration announced in the response headers to extractors whose stream does not carry one. */
private class DurationHintExtractorsFactory(delegate: ExtractorsFactory) : ForwardingExtractorsFactory(delegate) {
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val extractors = super.createExtractors(uri, responseHeaders)
        val hintUs = contentDurationUs(responseHeaders) ?: return extractors
        return Array(extractors.size) { DurationHintExtractor(extractors[it], hintUs) }
    }
}

/** Reports [hintUs] as the duration of every seek map its extractor publishes without one. */
private class DurationHintExtractor(delegate: Extractor, private val hintUs: Long) : ForwardingExtractor(delegate) {
    override fun init(output: ExtractorOutput) {
        super.init(
            object : ForwardingExtractorOutput(output) {
                override fun seekMap(seekMap: SeekMap) {
                    val hasDuration = seekMap.durationUs != C.TIME_UNSET
                    super.seekMap(if (hasDuration) seekMap else HintedDurationSeekMap(seekMap, hintUs))
                }
            },
        )
    }
}

/** [seekMap] with a duration; seeking itself is still entirely [seekMap]'s. */
private class HintedDurationSeekMap(seekMap: SeekMap, private val hintUs: Long) : ForwardingSeekMap(seekMap) {
    override fun getDurationUs(): Long = hintUs
}
