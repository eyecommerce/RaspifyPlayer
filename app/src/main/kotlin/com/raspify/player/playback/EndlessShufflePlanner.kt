package com.raspify.player.playback

/**
 * The last [capacity] played songs, most recent last (an LRU of keys `"<sourceId>/<songId>"`).
 *
 * Fed by [EndlessShuffle] on every media item transition, so a top-up of endless shuffle never brings back a song
 * heard a few minutes ago. Not thread-safe: used on the main thread only.
 *
 * @param capacity how many keys are remembered; the oldest is forgotten first. At least 1.
 */
class EndlessRecentIds(val capacity: Int = EndlessShufflePlanner.RECENT_CAPACITY) {

    // Insertion order = play order: re-playing a song moves it to the end.
    private val keys = LinkedHashSet<String>()

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    /** How many keys are remembered. */
    val size: Int get() = keys.size

    /** Records that [key] was just played. */
    fun touch(key: String) {
        keys.remove(key)
        keys.add(key)
        while (keys.size > capacity) {
            val iterator = keys.iterator()
            iterator.next()
            iterator.remove()
        }
    }

    /** True when [key] is among the remembered keys. */
    operator fun contains(key: String): Boolean = key in keys

    /** The remembered keys, the least recently played first. */
    fun snapshot(): List<String> = keys.toList()

    /** Forgets everything. */
    fun clear() = keys.clear()
}

/**
 * The result of [EndlessShufflePlanner.plan]: what to append and what to trim.
 *
 * @property append the candidates to append at the end of the queue, in order.
 * @property trimEnd remove the list positions `0 until trimEnd` (`removeMediaItems(0, trimEnd)`); 0 = nothing.
 */
data class EndlessPlan<T>(val append: List<T>, val trimEnd: Int)

/**
 * The pure rules of endless shuffle, kept apart from the player so they can be
 * unit tested:
 *  - a top-up is due when fewer than [REFILL_THRESHOLD] items remain after the current one **in play order**;
 *  - a top-up asks for [BATCH_SIZE] random songs and keeps those neither queued nor among the last
 *    [RECENT_CAPACITY] played; when that leaves fewer than [REFILL_THRESHOLD] (a small library), it adds songs that
 *    are not still to come, the least recently played first, so the music never stops;
 *  - items more than [KEEP_BEHIND] list positions behind the current one are trimmed, only while shuffle is off;
 *  - failed top-ups back off exponentially ([backoffMs]).
 */
object EndlessShufflePlanner {

    /** A top-up is due when fewer items than this remain after the current one. */
    const val REFILL_THRESHOLD = 10

    /** Random songs asked for at each top-up. */
    const val BATCH_SIZE = 50

    /** List positions kept behind the current item. */
    const val KEEP_BEHIND = 50

    /** Played songs remembered to avoid repeats. */
    const val RECENT_CAPACITY = 300

    /** First wait after a failed top-up. */
    const val BACKOFF_FIRST_MS = 15_000L

    /** Longest wait between failed top-ups. */
    const val BACKOFF_MAX_MS = 10 * 60_000L

    /**
     * How many items follow [currentIndex] in play order, counting at most [limit].
     *
     * @param next the play order: the index after the given one, or a negative value (`C.INDEX_UNSET`) at the end.
     *   Called at most [limit] times; a cycle (a broken order) is cut by [limit].
     */
    fun remainingInPlayOrder(currentIndex: Int, limit: Int = REFILL_THRESHOLD, next: (Int) -> Int): Int {
        if (currentIndex < 0) return 0
        var count = 0
        var index = currentIndex
        while (count < limit) {
            index = next(index)
            if (index < 0) break
            count++
        }
        return count
    }

    /**
     * The indices after [currentIndex] in play order (the songs still to come), at most [limit] of them.
     *
     * @param next as for [remainingInPlayOrder].
     */
    fun upcomingIndices(currentIndex: Int, limit: Int, next: (Int) -> Int): List<Int> {
        if (currentIndex < 0) return emptyList()
        val out = ArrayList<Int>()
        var index = currentIndex
        while (out.size < limit) {
            index = next(index)
            if (index < 0) break
            out.add(index)
        }
        return out
    }

    /** True when a top-up is due with [remaining] items left after the current one. */
    fun needsRefill(remaining: Int): Boolean = remaining < REFILL_THRESHOLD

    /**
     * The exclusive end of the list range to trim, `removeMediaItems(0, result)`, or 0 when nothing is trimmed:
     * everything more than [keepBehind] list positions before [currentIndex], and only while [shuffleEnabled] is
     * false (with shuffle on, "behind" in the list is not "already played").
     */
    fun trimEnd(currentIndex: Int, shuffleEnabled: Boolean, keepBehind: Int = KEEP_BEHIND): Int {
        if (shuffleEnabled || currentIndex <= 0) return 0
        return (currentIndex - keepBehind.coerceAtLeast(0)).coerceAtLeast(0)
    }

    /**
     * The candidates to append, in their order, at most [max].
     *
     * First the fresh ones: not [queued], not in [recent], no duplicates. When fewer than [REFILL_THRESHOLD] are
     * fresh (a library smaller than the recent memory), songs that are not [upcoming] (still to be played, the
     * current one included) are added, the least recently played first, up to [REFILL_THRESHOLD] in all.
     *
     * @param keyOf the song key (`"<sourceId>/<songId>"`) of a candidate.
     * @param queued keys of every song in the queue.
     * @param upcoming keys of the current song and of the songs after it in play order.
     */
    fun <T> selectToAppend(
        candidates: List<T>,
        keyOf: (T) -> String,
        queued: Set<String>,
        upcoming: Set<String>,
        recent: EndlessRecentIds,
        max: Int = BATCH_SIZE,
    ): List<T> {
        if (max <= 0 || candidates.isEmpty()) return emptyList()
        val chosenKeys = HashSet<String>()
        val chosen = ArrayList<T>()
        for (candidate in candidates) {
            if (chosen.size >= max) break
            val key = keyOf(candidate)
            if (key in queued || key in recent || key in upcoming) continue
            if (chosenKeys.add(key)) chosen.add(candidate)
        }
        val wanted = minOf(REFILL_THRESHOLD, max)
        if (chosen.size >= wanted) return chosen

        // Small library: repeat what is not about to play anyway, the songs heard longest ago first.
        val order = recent.snapshot().withIndex().associate { (index, key) -> key to index }
        val fallback = candidates
            .asSequence()
            .map { it to keyOf(it) }
            .filter { (_, key) -> key !in upcoming && key !in chosenKeys }
            .distinctBy { (_, key) -> key }
            // Not in the memory (e.g. behind in a restored queue) counts as heard longest ago.
            .sortedBy { (_, key) -> order[key] ?: -1 }
            .toList()
        for ((candidate, key) in fallback) {
            if (chosen.size >= wanted) break
            if (chosenKeys.add(key)) chosen.add(candidate)
        }
        return chosen
    }

    /**
     * One planning step over a snapshot of the queue.
     *
     * @param queueKeys the song key of every list position (null for items that are not songs, e.g. stations).
     * @param currentIndex the current list position.
     * @param shuffleEnabled whether the player plays in shuffle order.
     * @param upcomingIndices the list positions after [currentIndex] in play order ([upcomingIndices]).
     * @param recent the recently played songs.
     * @param candidates the random songs fetched for this top-up (may be empty: then only the trim is planned).
     */
    fun <T> plan(
        queueKeys: List<String?>,
        currentIndex: Int,
        shuffleEnabled: Boolean,
        upcomingIndices: List<Int>,
        recent: EndlessRecentIds,
        candidates: List<T>,
        keyOf: (T) -> String,
    ): EndlessPlan<T> {
        val queued = queueKeys.filterNotNullTo(HashSet())
        val upcoming = HashSet<String>()
        queueKeys.getOrNull(currentIndex)?.let(upcoming::add)
        upcomingIndices.forEach { index -> queueKeys.getOrNull(index)?.let(upcoming::add) }
        val append = selectToAppend(candidates, keyOf, queued, upcoming, recent)
        val trim = if (currentIndex in queueKeys.indices) trimEnd(currentIndex, shuffleEnabled) else 0
        return EndlessPlan(append, trim)
    }

    /**
     * Where a top-up goes in a list of [count] items, so that it plays after everything else: the end of the list
     * while shuffle is off; with [shuffleEnabled], right after [lastInPlayOrder] (the last list index in play order),
     * because `QueueShuffleOrder` plays inserted items after their list predecessor. An unknown or out-of-range
     * [lastInPlayOrder] (`C.INDEX_UNSET`) falls back to the end of the list.
     */
    fun insertionIndex(count: Int, shuffleEnabled: Boolean, lastInPlayOrder: Int): Int {
        val end = count.coerceAtLeast(0)
        if (!shuffleEnabled || lastInPlayOrder !in 0 until end) return end
        return lastInPlayOrder + 1
    }

    /** The wait before the next top-up after [failures] failed ones in a row (0 = no wait). */
    fun backoffMs(failures: Int): Long {
        if (failures <= 0) return 0L
        val shift = (failures - 1).coerceAtMost(20)
        return (BACKOFF_FIRST_MS shl shift).coerceAtMost(BACKOFF_MAX_MS)
    }
}
