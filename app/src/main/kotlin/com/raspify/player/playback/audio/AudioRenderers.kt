@file:OptIn(UnstableApi::class)

package com.raspify.player.playback.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink

/**
 * The player's renderers: Media3's defaults, with [replayGain] (and any other audio processor the audio engine
 * adds here) installed in the audio sink. `PlaybackService.buildPlayer` uses it.
 *
 * `buildAudioSink` mirrors `DefaultRenderersFactory`'s own (verified with javap on 1.11.1: a `DefaultAudioSink.Builder`
 * with float output and audio-output playback parameters as requested) plus the processors. With ReplayGain off the
 * processor copies the audio untouched, so playback is exactly as before.
 *
 * @param context any context.
 * @param replayGain the ReplayGain processor (unity gain while ReplayGain is off).
 */
class RaspifyRenderersFactory(
    context: Context,
    private val replayGain: ReplayGainProcessor,
) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink? = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
        .setAudioProcessors(arrayOf<AudioProcessor>(replayGain))
        .build()
}
