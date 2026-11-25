package com.raspify.player.playback.audio

import kotlin.math.min

/** How the player reached a new item, for the fade rules. */
internal enum class FadeTransition {
    /** The previous song ended (or repeated): a fade-out may have run, the new one fades in over N. */
    NATURAL,

    /** A skip, a pick from the queue, a new queue or a restored one: only a short fade-in, against clicks. */
    MANUAL,
}

/** What the fade rules need to know about a queue item. */
internal data class FadeItem(val isRadio: Boolean, val album: AlbumKey?)

/**
 * The pure fade policy (option A: fade-out then fade-in, never overlapping), used by [FadeController] and unit-tested.
 *
 * Every envelope is a function of the playback position, not of the wall clock, so pausing holds the volume where
 * it is and seeking moves it to what that position calls for.
 */
internal object FadePolicy {

    /** A manual skip fades in over at most this long. */
    const val MANUAL_FADE_IN_MAX_MS = 1_000L

    /** A fade never takes more than this share of a song (1/3), so short songs keep an audible middle. */
    private const val MAX_SHARE_DIVISOR = 3L

    /** Tick while a fade is running. */
    const val TICK_FADING_MS = 50L

    /** Tick while waiting for the next fade-out. */
    const val TICK_IDLE_MS = 1_000L

    /**
     * Whether the transition from [from] to [to] fades at all: never with radio on either side, and not between songs
     * of the same album (same source and album id) when [skipSameAlbum] is on, which keeps gapless albums intact.
     */
    fun transitionFades(from: FadeItem, to: FadeItem, skipSameAlbum: Boolean): Boolean {
        if (from.isRadio || to.isRadio) return false
        if (skipSameAlbum && from.album != null && from.album == to.album) return false
        return true
    }

    /**
     * The fade-in length for the item just reached, in ms (0 = none).
     *
     * @param fadeMs the setting, 0 = off.
     * @param previous the item that played before ([FadeTransition.NATURAL] only); null when unknown.
     */
    fun fadeInMs(
        transition: FadeTransition,
        fadeMs: Int,
        skipSameAlbum: Boolean,
        previous: FadeItem?,
        current: FadeItem?,
    ): Long {
        if (fadeMs <= 0 || current == null || current.isRadio) return 0L
        return when (transition) {
            FadeTransition.NATURAL ->
                if (previous != null && transitionFades(previous, current, skipSameAlbum)) fadeMs.toLong() else 0L
            FadeTransition.MANUAL -> min(fadeMs.toLong(), MANUAL_FADE_IN_MAX_MS)
        }
    }

    /**
     * The fade-out length at the end of [current], in ms (0 = none): only when a natural transition to [next] would
     * fade and the duration is known, at most a third of the song.
     */
    fun fadeOutMs(fadeMs: Int, skipSameAlbum: Boolean, current: FadeItem?, next: FadeItem?, durationMs: Long): Long {
        if (fadeMs <= 0 || current == null || next == null || durationMs <= 0L) return 0L
        if (!transitionFades(current, next, skipSameAlbum)) return 0L
        return capToDuration(fadeMs.toLong(), durationMs)
    }

    /** [fadeMs] limited to a third of [durationMs] when the duration is known. */
    fun capToDuration(fadeMs: Long, durationMs: Long): Long =
        if (durationMs > 0L) min(fadeMs, durationMs / MAX_SHARE_DIVISOR) else fadeMs

    /** The fade-in factor [elapsedMs] after the fade-in started (1 when there is none or it is over). */
    fun fadeInGain(elapsedMs: Long, fadeInMs: Long): Float {
        if (fadeInMs <= 0L) return 1f
        return curve(elapsedMs.toFloat() / fadeInMs)
    }

    /** The fade-out factor at [positionMs] of a song of [durationMs] (1 before the last [fadeOutMs]). */
    fun fadeOutGain(positionMs: Long, durationMs: Long, fadeOutMs: Long): Float {
        if (fadeOutMs <= 0L || durationMs <= 0L) return 1f
        return curve((durationMs - positionMs).toFloat() / fadeOutMs)
    }

    /**
     * The volume curve: [t] (0..1 of the way from silence to full) squared, which sounds smoother than a straight
     * line in amplitude. Out-of-range values are clamped.
     */
    fun curve(t: Float): Float {
        if (t.isNaN()) return 1f
        val x = t.coerceIn(0f, 1f)
        return x * x
    }

    /**
     * How long to wait before the next volume update, in wall-clock ms: fast while a fade runs or is about to, else
     * until the fade-out starts (at most [TICK_IDLE_MS], so queue and duration changes are noticed).
     *
     * @param fadeInRemainingMs media time left in the running fade-in (≤ 0 = none).
     * @param speed the playback speed (media ms per wall-clock ms).
     */
    fun nextTickDelayMs(positionMs: Long, durationMs: Long, fadeOutMs: Long, fadeInRemainingMs: Long, speed: Float): Long {
        if (fadeInRemainingMs > 0L) return TICK_FADING_MS
        if (fadeOutMs <= 0L || durationMs <= 0L) return TICK_IDLE_MS
        val untilFadeOut = durationMs - fadeOutMs - positionMs
        if (untilFadeOut <= TICK_FADING_MS) return TICK_FADING_MS
        val rate = if (speed.isFinite() && speed > 0.1f) speed else 1f
        return (untilFadeOut / rate).toLong().coerceIn(TICK_FADING_MS, TICK_IDLE_MS)
    }
}
