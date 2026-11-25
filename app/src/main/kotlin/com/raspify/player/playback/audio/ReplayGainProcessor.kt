@file:OptIn(UnstableApi::class)

package com.raspify.player.playback.audio

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.core.model.ReplayGain
import com.raspify.player.data.prefs.ReplayGainMode
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.playback.MediaItemFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.nio.ByteBuffer

/**
 * ReplayGain as a PCM audio processor in the player's audio sink, installed by
 * [RaspifyRenderersFactory]. Modes and preamp come from the settings (`replayGainMode`, `replayGainPreampDb`); the
 * gains of each song travel in its media item extras (`MediaItemFactory.replayGainOf`).
 *
 * How the gain follows the queue: the sink calls [onFlush] with the [AudioProcessor.StreamMetadata] of each new item
 * when it starts feeding that item (Media3 1.11.1), before the item's first buffer. The item is
 * looked up in the metadata's timeline and its ReplayGain data, and whether it plays among songs of its own album
 * (for AUTO), are kept. The linear gain is computed from those and the latest settings (by [ReplayGainMath]), so a
 * change of mode or preamp applies live, and a new song's gain starts exactly at its first sample.
 *
 * - Modes: OFF (unity), TRACK, ALBUM, AUTO (album gain when a neighbour in the queue is of the same album and source).
 * - Preamp -6..+6 dB; anti-clipping with the peak (`gain <= 1/peak`) and hard limiting of every sample.
 * - Unity (an exact copy) for songs without data, local files (no ReplayGain for now: the local source does not read
 *   the tags) and radio stations.
 *
 * Threads: [onConfigure], [onFlush] and [queueInput] run on the playback thread. The settings are kept by a collector
 * in `scope` and read through a `@Volatile` snapshot. Nothing here throws: [onConfigure] answers
 * `AudioFormat.NOT_SET` for encodings it does not handle (anything but 16-bit and float PCM), so the sink leaves the
 * processor out for them.
 *
 * @param settings the ReplayGain mode and preamp.
 * @param scope the service scope, for observing the settings.
 */
class ReplayGainProcessor(
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) : BaseAudioProcessor() {

    /** The settings that matter here. */
    private data class Snapshot(val mode: ReplayGainMode, val preampDb: Float)

    /** What the processor knows about the item now in the sink. */
    private data class ItemGain(val gain: ReplayGain?, val albumContext: Boolean)

    @Volatile
    private var snapshot = Snapshot(ReplayGainMode.OFF, 0f)

    @Volatile
    private var item = NO_ITEM

    // Playback thread only (onFlush, queueInput).
    private val period = Timeline.Period()
    private val window = Timeline.Window()
    private var cachedSnapshot: Snapshot? = null
    private var cachedItem: ItemGain? = null
    private var cachedGain = 1f

    init {
        scope.launch {
            settings.flow
                .map { Snapshot(it.replayGainMode, it.replayGainPreampDb) }
                .distinctUntilChanged()
                .collect { snapshot = it }
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        when (inputAudioFormat.encoding) {
            // Stay active for the encodings handled, whatever the mode: a mode change then applies live.
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val resolved = try {
            resolveItem(streamMetadata)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to read the item entering the audio sink", e)
            null
        }
        // Null: a plain flush (seek, Timeline.EMPTY, no period): the same item goes on, keep its gain.
        if (resolved != null) item = resolved
    }

    override fun onReset() {
        item = NO_ITEM
        cachedSnapshot = null
        cachedItem = null
        cachedGain = 1f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val gain = currentGain()
        val output = replaceOutputBuffer(size)
        if (gain == 1f) {
            output.put(inputBuffer)
        } else {
            when (inputAudioFormat.encoding) {
                C.ENCODING_PCM_16BIT -> {
                    while (inputBuffer.remaining() >= 2) {
                        output.putShort(ReplayGainMath.scale16(inputBuffer.getShort(), gain))
                    }
                }
                C.ENCODING_PCM_FLOAT -> {
                    while (inputBuffer.remaining() >= 4) {
                        output.putFloat(ReplayGainMath.scaleFloat(inputBuffer.getFloat(), gain))
                    }
                }
                else -> Unit
            }
            // Whatever is left (never a whole sample in practice) passes as it is, so the input is always consumed.
            if (inputBuffer.hasRemaining()) output.put(inputBuffer)
        }
        output.flip()
    }

    /** The linear gain for the current item and settings, recomputed only when either changed. */
    private fun currentGain(): Float {
        val s = snapshot
        val i = item
        if (s !== cachedSnapshot || i !== cachedItem) {
            cachedGain = ReplayGainMath.linearGain(s.mode, s.preampDb, i.gain, i.albumContext)
            cachedSnapshot = s
            cachedItem = i
        }
        return cachedGain
    }

    /** The item that [meta] announces, or null when it names none (keep the previous one then). */
    private fun resolveItem(meta: AudioProcessor.StreamMetadata): ItemGain? {
        val timeline: Timeline? = meta.timeline
        val periodUid: Any? = meta.periodUid
        if (timeline == null || periodUid == null) return null
        if (timeline.isEmpty) return null
        val periodIndex = timeline.getIndexOfPeriod(periodUid)
        if (periodIndex == C.INDEX_UNSET) return null
        val windowIndex = timeline.getPeriod(periodIndex, period).windowIndex
        if (windowIndex !in 0 until timeline.windowCount) return null
        val mediaItem = mediaItemAt(timeline, windowIndex) ?: return NO_ITEM
        if (!eligible(mediaItem)) return NO_ITEM
        val gain = MediaItemFactory.replayGainOf(mediaItem.mediaMetadata.extras) ?: return NO_ITEM
        val key = albumKey(mediaItem)
        val previous = if (windowIndex > 0) mediaItemAt(timeline, windowIndex - 1)?.let(::albumKey) else null
        val next = if (windowIndex + 1 < timeline.windowCount) mediaItemAt(timeline, windowIndex + 1)?.let(::albumKey) else null
        return ItemGain(gain, ReplayGainMath.isAlbumContext(key, previous, next))
    }

    private fun mediaItemAt(timeline: Timeline, windowIndex: Int): MediaItem? =
        timeline.getWindow(windowIndex, window).mediaItem

    /** Radio stations and local files never get a gain. */
    private fun eligible(mediaItem: MediaItem): Boolean {
        if (MediaItemFactory.isRadio(mediaItem)) return false
        val sourceId = mediaItem.mediaMetadata.extras?.getString(MediaItemFactory.EXTRA_SOURCE_ID)
        return sourceId != LOCAL_SOURCE_ID
    }

    private fun albumKey(mediaItem: MediaItem): AlbumKey? {
        val extras = mediaItem.mediaMetadata.extras ?: return null
        return AlbumKey.of(extras.getString(MediaItemFactory.EXTRA_SOURCE_ID), extras.getString(MediaItemFactory.EXTRA_ALBUM_ID))
    }

    private companion object {
        const val TAG = "ReplayGain"
        val NO_ITEM = ItemGain(gain = null, albumContext = false)
    }
}
