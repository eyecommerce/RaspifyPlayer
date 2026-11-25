package com.raspify.player.playback

/**
 * Pure rules for moving past a queue item that cannot play while the server is out of reach (no network, or the
 * server unreachable) to the next one that can (a completed download or an on-device song), used by
 * [PlaybackService] after a connectivity failure. Kept apart from the player so it can be unit tested.
 */
internal object PlaybackOfflineSkip {

    /** Returned by [nextPlayableIndex] when nothing playable follows (the value of `C.INDEX_UNSET`). */
    const val NONE = -1

    /**
     * The first list index after [current] in play order whose item is [playable], or [NONE].
     *
     * @param count the number of items in the queue: at most that many steps are taken, so a cyclic order (repeat
     *   all, or a broken order) never loops forever.
     * @param next the play order: the index after the given one, or a negative value at the end. With repeat all it
     *   wraps around; the walk stops when it comes back to [current].
     * @param playable whether the item at a list index can play without the server.
     */
    fun nextPlayableIndex(current: Int, count: Int, next: (Int) -> Int, playable: (Int) -> Boolean): Int {
        if (current < 0 || count <= 1) return NONE
        var index = current
        repeat(count) {
            index = next(index)
            if (index < 0 || index >= count || index == current) return NONE
            if (playable(index)) return index
        }
        return NONE
    }
}
