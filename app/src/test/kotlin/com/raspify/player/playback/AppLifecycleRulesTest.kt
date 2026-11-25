package com.raspify.player.playback

import androidx.car.app.connection.CarConnection
import com.raspify.player.playback.AppLifecycleRules.TYPE_NATIVE
import com.raspify.player.playback.AppLifecycleRules.TYPE_NOT_CONNECTED
import com.raspify.player.playback.AppLifecycleRules.TYPE_PROJECTION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLifecycleRulesTest {

    // ---- Car state ----

    @Test
    fun carStateMapsTheDocumentedTypes() {
        assertEquals(AppLifecycleCarState.UNKNOWN, AppLifecycleRules.carStateOf(null))
        assertEquals(AppLifecycleCarState.NOT_CONNECTED, AppLifecycleRules.carStateOf(TYPE_NOT_CONNECTED))
        assertEquals(AppLifecycleCarState.CONNECTED, AppLifecycleRules.carStateOf(TYPE_PROJECTION))
        assertEquals(AppLifecycleCarState.CONNECTED, AppLifecycleRules.carStateOf(TYPE_NATIVE))
        assertEquals(AppLifecycleCarState.UNKNOWN, AppLifecycleRules.carStateOf(7))
        assertEquals(AppLifecycleCarState.UNKNOWN, AppLifecycleRules.carStateOf(-1))
    }

    @Test
    fun typeConstantsMatchCarConnection() {
        assertEquals(CarConnection.CONNECTION_TYPE_NOT_CONNECTED, TYPE_NOT_CONNECTED)
        assertEquals(CarConnection.CONNECTION_TYPE_NATIVE, TYPE_NATIVE)
        assertEquals(CarConnection.CONNECTION_TYPE_PROJECTION, TYPE_PROJECTION)
    }

    // ---- Swipe-away decision table: setting x car state (playing or not never changes it) ----

    @Test
    fun settingOffKeepsTheV1Rule() {
        AppLifecycleCarState.entries.forEach { car ->
            assertEquals(AppLifecycleTaskRemovedAction.DEFAULT, AppLifecycleRules.onTaskRemoved(false, car))
        }
    }

    @Test
    fun settingsNotLoadedKeepTheV1Rule() {
        AppLifecycleCarState.entries.forEach { car ->
            assertEquals(AppLifecycleTaskRemovedAction.DEFAULT, AppLifecycleRules.onTaskRemoved(null, car))
        }
    }

    @Test
    fun settingOnClosesWhenNoCarIsConnected() {
        assertEquals(
            AppLifecycleTaskRemovedAction.CLOSE,
            AppLifecycleRules.onTaskRemoved(true, AppLifecycleCarState.NOT_CONNECTED),
        )
    }

    @Test
    fun settingOnNeverStopsMusicInTheCar() {
        assertEquals(
            AppLifecycleTaskRemovedAction.KEEP_PLAYING,
            AppLifecycleRules.onTaskRemoved(true, AppLifecycleCarState.CONNECTED),
        )
    }

    @Test
    fun unknownCarStateKeepsTheV1Rule() {
        assertEquals(
            AppLifecycleTaskRemovedAction.DEFAULT,
            AppLifecycleRules.onTaskRemoved(true, AppLifecycleCarState.UNKNOWN),
        )
    }

    // ---- Transition detector ----

    @Test
    fun firstValueIsTheStartingStateNotATransition() {
        val tracker = AppLifecycleCarTracker()
        assertEquals(AppLifecycleCarState.UNKNOWN, tracker.carState)
        assertFalse(tracker.onType(TYPE_NOT_CONNECTED))
        assertEquals(AppLifecycleCarState.NOT_CONNECTED, tracker.carState)

        val connectedAtStart = AppLifecycleCarTracker()
        assertFalse(connectedAtStart.onType(TYPE_PROJECTION))
        assertEquals(AppLifecycleCarState.CONNECTED, connectedAtStart.carState)
    }

    @Test
    fun projectionToNotConnectedFiresOnce() {
        val tracker = AppLifecycleCarTracker()
        assertFalse(tracker.onType(TYPE_NOT_CONNECTED))
        assertFalse(tracker.onType(TYPE_PROJECTION))
        assertFalse(tracker.onType(TYPE_PROJECTION))
        assertTrue(tracker.onType(TYPE_NOT_CONNECTED))
        // Repeated broadcasts of the same value are not new transitions.
        assertFalse(tracker.onType(TYPE_NOT_CONNECTED))
        assertFalse(tracker.onType(TYPE_NOT_CONNECTED))
        // A second connection and disconnection fires again.
        assertFalse(tracker.onType(TYPE_PROJECTION))
        assertTrue(tracker.onType(TYPE_NOT_CONNECTED))
    }

    @Test
    fun nativeDisconnectionIsNotAnAndroidAutoDisconnection() {
        val tracker = AppLifecycleCarTracker()
        assertFalse(tracker.onType(TYPE_NATIVE))
        assertFalse(tracker.onType(TYPE_NOT_CONNECTED))
        assertFalse(tracker.onType(TYPE_PROJECTION))
        assertFalse(tracker.onType(TYPE_NATIVE))
        assertFalse(tracker.onType(TYPE_NOT_CONNECTED))
    }

    @Test
    fun invalidValuesAreIgnoredAndKeepTheKnownState() {
        val tracker = AppLifecycleCarTracker()
        assertFalse(tracker.onType(null))
        assertFalse(tracker.onType(42))
        assertNull(tracker.lastType)
        assertFalse(tracker.onType(TYPE_PROJECTION))
        assertFalse(tracker.onType(null))
        assertFalse(tracker.onType(-3))
        assertEquals(AppLifecycleCarState.CONNECTED, tracker.carState)
        assertTrue(tracker.onType(TYPE_NOT_CONNECTED))
    }

    @Test
    fun resetForgetsTheState() {
        val tracker = AppLifecycleCarTracker()
        tracker.onType(TYPE_PROJECTION)
        tracker.reset()
        assertEquals(AppLifecycleCarState.UNKNOWN, tracker.carState)
        // After a reset the next value is a starting state again.
        assertFalse(tracker.onType(TYPE_NOT_CONNECTED))
    }
}
