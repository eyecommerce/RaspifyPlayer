package com.raspify.player.playback

/**
 * What the app knows about the car, from `androidx.car.app.connection.CarConnection.type`.
 *
 * [UNKNOWN] until the first value arrives (the LiveData has no initial value: it answers after an asynchronous
 * query), [CONNECTED] for Android Auto (projection) and for a native Android Automotive head unit.
 */
enum class AppLifecycleCarState { UNKNOWN, NOT_CONNECTED, CONNECTED }

/** What `PlaybackService.onTaskRemoved` should do after the app was swiped away from Recents. */
enum class AppLifecycleTaskRemovedAction {
    /** Pause, save the queue, stop the service and remove the notification, even while playing. */
    CLOSE,

    /** A car is connected: change nothing (never stop the music in the car), and skip the default rule. */
    KEEP_PLAYING,

    /** Not decided here: the service applies its default rule (keep playing if playing, otherwise stop). */
    DEFAULT,
}

/**
 * The pure decisions of "close when done", kept apart from Android so they can be unit tested.
 */
object AppLifecycleRules {

    /** `CarConnection.CONNECTION_TYPE_NOT_CONNECTED`. */
    const val TYPE_NOT_CONNECTED = 0

    /** `CarConnection.CONNECTION_TYPE_NATIVE` (Android Automotive OS). */
    const val TYPE_NATIVE = 1

    /** `CarConnection.CONNECTION_TYPE_PROJECTION` (Android Auto). */
    const val TYPE_PROJECTION = 2

    /** True for the three connection types `CarConnection` documents; anything else is ignored. */
    fun isKnownType(type: Int?): Boolean =
        type == TYPE_NOT_CONNECTED || type == TYPE_NATIVE || type == TYPE_PROJECTION

    /** Maps the last connection type received (null: none yet, or an unknown value) to a [AppLifecycleCarState]. */
    fun carStateOf(type: Int?): AppLifecycleCarState = when (type) {
        TYPE_NOT_CONNECTED -> AppLifecycleCarState.NOT_CONNECTED
        TYPE_NATIVE, TYPE_PROJECTION -> AppLifecycleCarState.CONNECTED
        else -> AppLifecycleCarState.UNKNOWN
    }

    /**
     * The swipe-away decision.
     *
     * @param closeOnTaskRemoved the `closeOnTaskRemoved` setting, or null when the settings are not loaded yet
     *   (then nothing is decided here: the default rule is the safe answer).
     * @param car the car connection as known now.
     */
    fun onTaskRemoved(closeOnTaskRemoved: Boolean?, car: AppLifecycleCarState): AppLifecycleTaskRemovedAction =
        when {
            closeOnTaskRemoved != true -> AppLifecycleTaskRemovedAction.DEFAULT
            car == AppLifecycleCarState.CONNECTED -> AppLifecycleTaskRemovedAction.KEEP_PLAYING
            car == AppLifecycleCarState.NOT_CONNECTED -> AppLifecycleTaskRemovedAction.CLOSE
            else -> AppLifecycleTaskRemovedAction.DEFAULT
        }
}

/**
 * Turns the stream of `CarConnection.type` values into "Android Auto just disconnected" events.
 *
 * The LiveData repeats the same value on every broadcast and has no initial value, so the first value is only the
 * starting state, repeats are ignored, and only a PROJECTION -> NOT_CONNECTED change counts. Unknown values (and
 * null) are ignored and do not reset what was known. Not thread-safe: feed it from one thread (the main thread).
 */
class AppLifecycleCarTracker {

    /** The last valid connection type received, or null before the first one. */
    var lastType: Int? = null
        private set

    /** The car connection as known now. */
    val carState: AppLifecycleCarState
        get() = AppLifecycleRules.carStateOf(lastType)

    /**
     * Records [type] and returns true when it ends an Android Auto connection (PROJECTION -> NOT_CONNECTED).
     */
    fun onType(type: Int?): Boolean {
        if (!AppLifecycleRules.isKnownType(type)) return false
        val previous = lastType
        lastType = type
        return previous == AppLifecycleRules.TYPE_PROJECTION && type == AppLifecycleRules.TYPE_NOT_CONNECTED
    }

    /** Forgets what was known (the observer was removed). */
    fun reset() {
        lastType = null
    }
}
