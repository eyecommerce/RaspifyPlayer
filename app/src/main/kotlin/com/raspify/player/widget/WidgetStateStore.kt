package com.raspify.player.widget

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Where the widget's [WidgetSnapshot] lives:
 * - in each widget's Glance state (`PreferencesGlanceStateDefinition`, per instance), which [RaspifyWidget] renders,
 *   also after process death;
 * - in a small private preferences file holding the last snapshot, so a widget added later (or one whose Glance
 *   state was lost) starts with the last song instead of an empty card.
 *
 * Every write runs off the main thread and never throws (a failed widget is logged and skipped).
 */
internal object WidgetStateStore {
    private const val TAG = "WidgetState"
    private const val LAST_FILE = "raspify_widget_last"

    private const val NAME_WRITTEN = "widget.written"
    private const val NAME_TITLE = "widget.title"
    private const val NAME_ARTIST = "widget.artist"
    private const val NAME_ARTWORK = "widget.artwork"
    private const val NAME_PLAYING = "widget.playing"
    private const val NAME_LIVE = "widget.live"
    private const val NAME_PID = "widget.pid"

    private val KEY_WRITTEN = booleanPreferencesKey(NAME_WRITTEN)
    private val KEY_TITLE = stringPreferencesKey(NAME_TITLE)
    private val KEY_ARTIST = stringPreferencesKey(NAME_ARTIST)
    private val KEY_ARTWORK = stringPreferencesKey(NAME_ARTWORK)
    private val KEY_PLAYING = booleanPreferencesKey(NAME_PLAYING)
    private val KEY_LIVE = booleanPreferencesKey(NAME_LIVE)
    private val KEY_PID = intPreferencesKey(NAME_PID)

    /** Serializes pushes, so the last snapshot read is also the last one written. */
    private val mutex = Mutex()

    /** The snapshot in a widget's Glance state, or null when nothing was ever written there. */
    fun read(prefs: Preferences): WidgetSnapshot? {
        if (prefs[KEY_WRITTEN] != true) return null
        return WidgetSnapshot(
            title = prefs[KEY_TITLE],
            artist = prefs[KEY_ARTIST],
            artworkUri = prefs[KEY_ARTWORK],
            playing = prefs[KEY_PLAYING] ?: false,
            live = prefs[KEY_LIVE] ?: false,
            pid = prefs[KEY_PID] ?: 0,
        )
    }

    private fun write(prefs: MutablePreferences, snapshot: WidgetSnapshot) {
        prefs[KEY_WRITTEN] = true
        putOrRemove(prefs, KEY_TITLE, snapshot.title)
        putOrRemove(prefs, KEY_ARTIST, snapshot.artist)
        putOrRemove(prefs, KEY_ARTWORK, snapshot.artworkUri)
        prefs[KEY_PLAYING] = snapshot.playing
        prefs[KEY_LIVE] = snapshot.live
        prefs[KEY_PID] = snapshot.pid
    }

    private fun putOrRemove(prefs: MutablePreferences, key: Preferences.Key<String>, value: String?) {
        if (value == null) prefs.remove(key) else prefs[key] = value
    }

    /**
     * Writes the snapshot [current] returns (read under the push lock, on an IO thread) into every widget's state
     * and the last-snapshot file, then redraws each widget. Without widgets on the home screen only the file is
     * written.
     */
    suspend fun pushAll(context: Context, current: () -> WidgetSnapshot) {
        val app = context.applicationContext
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val snapshot = current()
                saveLast(app, snapshot)
                val ids = try {
                    GlanceAppWidgetManager(app).getGlanceIds(RaspifyWidget::class.java)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not list the widgets", e)
                    emptyList()
                }
                if (ids.isEmpty()) return@withLock
                val widget = RaspifyWidget()
                ids.forEach { id ->
                    try {
                        updateAppWidgetState(app, id) { prefs -> write(prefs, snapshot) }
                        widget.update(app, id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not update a widget", e)
                    }
                }
            }
        }
    }

    /** Shows the last song as paused and without the service (no previous/next) on every widget. */
    suspend fun pushStopped(context: Context) {
        val app = context.applicationContext
        pushAll(app) { (loadLast(app) ?: WidgetSnapshot.EMPTY).stopped() }
    }

    /** The last snapshot pushed, or null when none was (or the file is unreadable). Blocking: call off main. */
    fun loadLast(context: Context): WidgetSnapshot? = try {
        val prefs = context.applicationContext.getSharedPreferences(LAST_FILE, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(NAME_WRITTEN, false)) {
            null
        } else {
            WidgetSnapshot(
                title = prefs.getString(NAME_TITLE, null),
                artist = prefs.getString(NAME_ARTIST, null),
                artworkUri = prefs.getString(NAME_ARTWORK, null),
                playing = prefs.getBoolean(NAME_PLAYING, false),
                live = prefs.getBoolean(NAME_LIVE, false),
                pid = prefs.getInt(NAME_PID, 0),
            )
        }
    } catch (e: Exception) {
        // A value of the wrong type (a corrupt file) reads as "nothing saved".
        Log.w(TAG, "Could not read the last widget state", e)
        null
    }

    private fun saveLast(context: Context, snapshot: WidgetSnapshot) {
        try {
            context.getSharedPreferences(LAST_FILE, Context.MODE_PRIVATE).edit()
                .putBoolean(NAME_WRITTEN, true)
                .putString(NAME_TITLE, snapshot.title)
                .putString(NAME_ARTIST, snapshot.artist)
                .putString(NAME_ARTWORK, snapshot.artworkUri)
                .putBoolean(NAME_PLAYING, snapshot.playing)
                .putBoolean(NAME_LIVE, snapshot.live)
                .putInt(NAME_PID, snapshot.pid)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "Could not save the last widget state", e)
        }
    }
}
