package com.raspify.player.widget

import androidx.media3.common.Player

/**
 * What the home screen widget shows, as stored in each widget's Glance state by [WidgetUpdater] and read back by
 * [RaspifyWidget]. Pure data: it survives process death in the Glance preferences.
 *
 * @property title the current song (or live radio title); null when nothing was ever played.
 * @property artist the artist line (for radio: the station name while a live title shows), or null.
 * @property artworkUri the cover URI as the player reports it (an `ArtworkProvider` content URI, or an
 *   `android.resource://` icon for radio); the widget loads its own small bitmap from it.
 * @property playing true when the play/pause button should show "pause" (see [showsPause]).
 * @property live true while the playback service runs with a queue: only then are previous/next offered.
 * @property pid the process that wrote [live]; a later process (the old one died without `onDestroy`) must not
 *   trust it (see [isLiveIn]).
 */
data class WidgetSnapshot(
    val title: String? = null,
    val artist: String? = null,
    val artworkUri: String? = null,
    val playing: Boolean = false,
    val live: Boolean = false,
    val pid: Int = 0,
) {
    /** True when the service that wrote this snapshot is still the one running in [currentPid]. */
    fun isLiveIn(currentPid: Int): Boolean = live && pid == currentPid

    /** The same song, shown paused and with the service gone (after `onDestroy`, or a failed skip). */
    fun stopped(): WidgetSnapshot = copy(playing = false, live = false)

    companion object {
        /** Nothing played yet. */
        val EMPTY = WidgetSnapshot()
    }
}

/**
 * Whether the play/pause button shows "pause": the same rule Media3 uses to decide what the PLAY_PAUSE key does
 * (pause when playback is wanted and the player is neither idle nor ended, otherwise play). It follows
 * `playWhenReady`, not `isPlaying`, so buffering still shows "pause".
 */
internal fun showsPause(playWhenReady: Boolean, playbackState: Int, hasItems: Boolean): Boolean =
    hasItems && playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED

/** The three responsive layouts of [RaspifyWidget]. */
internal enum class WidgetSizeBucket {
    /** A small tile: cover, title, play/pause. */
    SMALL,

    /** A 4x1 bar: cover, title/artist, previous/play/next. */
    WIDE,

    /** A 4x2 card: big cover, title/artist, previous/play/next. */
    LARGE;

    companion object {
        /** Width from which the bar (and the card) layouts fit, in dp. */
        const val WIDE_MIN_WIDTH_DP = 220f

        /** Height from which the card layout fits, in dp. */
        const val LARGE_MIN_HEIGHT_DP = 110f

        /** Height of the one-row layouts' reference size, in dp. */
        const val ROW_HEIGHT_DP = 48f

        /** Width of the small tile's reference size, in dp. */
        const val SMALL_WIDTH_DP = 100f

        /** The bucket for a widget of [widthDp] x [heightDp] (also for the reference sizes themselves). */
        fun of(widthDp: Float, heightDp: Float): WidgetSizeBucket = when {
            widthDp.isNaN() || heightDp.isNaN() -> SMALL
            widthDp >= WIDE_MIN_WIDTH_DP && heightDp >= LARGE_MIN_HEIGHT_DP -> LARGE
            widthDp >= WIDE_MIN_WIDTH_DP -> WIDE
            else -> SMALL
        }
    }
}

/** What tapping play/pause does, given the widget's state (see [playActionFor]). */
internal enum class WidgetPlayAction {
    /** Broadcast KEYCODE_MEDIA_PLAY_PAUSE to `RaspifyMediaButtonReceiver` (also resumes a stopped service). */
    MEDIA_BUTTON,

    /** The service runs but has not saved its queue yet: toggle through a `MediaController`. */
    CONTROLLER,

    /** Nothing to play: open the app. */
    OPEN_APP,
}

/**
 * The play button's route. A saved queue goes through the media button receiver, which only starts
 * the service when a queue file exists; a live service whose queue is not saved yet (it saves about a second after a
 * change) would ignore that broadcast, so it is toggled through a controller; with neither, the app opens.
 */
internal fun playActionFor(hasSavedQueue: Boolean, live: Boolean): WidgetPlayAction = when {
    hasSavedQueue -> WidgetPlayAction.MEDIA_BUTTON
    live -> WidgetPlayAction.CONTROLLER
    else -> WidgetPlayAction.OPEN_APP
}

/** The two text lines of the widget. */
internal data class WidgetLines(val title: String, val subtitle: String?)

/**
 * The text of the widget: the song and artist, or (nothing played yet) the app name over [emptyHint]. Blank values
 * count as missing.
 */
internal fun widgetLines(snapshot: WidgetSnapshot, appName: String, emptyHint: String): WidgetLines {
    val title = snapshot.title?.trim()?.takeIf { it.isNotEmpty() }
        ?: return WidgetLines(appName, emptyHint)
    return WidgetLines(title, snapshot.artist?.trim()?.takeIf { it.isNotEmpty() })
}

/** The skip commands of the widget's [WidgetControlCallback], passed by name in its action parameters. */
internal enum class WidgetCommand {
    NEXT,
    PREVIOUS,
    PLAY_PAUSE;

    companion object {
        /** The command named [name], or null for anything else (a stale or foreign intent). */
        fun parse(name: String?): WidgetCommand? = entries.firstOrNull { it.name == name }
    }
}

/**
 * Limits widget updates to one per [intervalMs] while coalescing bursts (a song change brings an item transition,
 * a metadata change and often a play state change within milliseconds). Thread-safe.
 *
 * Call [request] for every change: it answers the delay after which to push (0 = now), or null when a push is
 * already scheduled (that push will carry the latest state). Call [pushed] when the push starts reading the state.
 */
internal class WidgetThrottle(private val intervalMs: Long) {
    private val lock = Any()
    private var lastPushAt = 0L
    private var hasPushed = false
    private var scheduled = false

    /** A change happened at [nowMs]: the delay before pushing, or null when a push is already pending. */
    fun request(nowMs: Long): Long? = synchronized(lock) {
        if (scheduled) return null
        scheduled = true
        if (!hasPushed) return 0L
        val elapsed = nowMs - lastPushAt
        if (elapsed < 0 || elapsed >= intervalMs) 0L else intervalMs - elapsed
    }

    /** The scheduled push runs now, at [nowMs]: later changes need a new push. */
    fun pushed(nowMs: Long) = synchronized(lock) {
        scheduled = false
        hasPushed = true
        lastPushAt = nowMs
    }

    /** Forgets a pending push (it was cancelled). */
    fun cancel() = synchronized(lock) {
        scheduled = false
    }
}

/**
 * The `inSampleSize` (a power of two) for decoding a [width] x [height] image so its longer side stays at least
 * [maxPx]; [coverTargetSize] then scales it down the rest of the way.
 */
internal fun coverSampleSize(width: Int, height: Int, maxPx: Int): Int {
    if (width <= 0 || height <= 0 || maxPx <= 0) return 1
    val longest = maxOf(width, height)
    var sample = 1
    while (longest / (sample * 2) >= maxPx) sample *= 2
    return sample
}

/** The size a decoded [width] x [height] cover is scaled to so its longer side is at most [maxPx]. */
internal fun coverTargetSize(width: Int, height: Int, maxPx: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxPx <= 0) return width to height
    val longest = maxOf(width, height)
    if (longest <= maxPx) return width to height
    fun scaled(side: Int): Int = (side.toLong() * maxPx / longest).toInt().coerceAtLeast(1)
    return scaled(width) to scaled(height)
}
