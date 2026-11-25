package com.raspify.player.widget

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetModelTest {

    // ---- Size buckets ----

    @Test
    fun referenceSizesMapToTheirOwnBucket() {
        assertEquals(
            WidgetSizeBucket.SMALL,
            WidgetSizeBucket.of(WidgetSizeBucket.SMALL_WIDTH_DP, WidgetSizeBucket.ROW_HEIGHT_DP),
        )
        assertEquals(
            WidgetSizeBucket.WIDE,
            WidgetSizeBucket.of(WidgetSizeBucket.WIDE_MIN_WIDTH_DP, WidgetSizeBucket.ROW_HEIGHT_DP),
        )
        assertEquals(
            WidgetSizeBucket.LARGE,
            WidgetSizeBucket.of(WidgetSizeBucket.WIDE_MIN_WIDTH_DP, WidgetSizeBucket.LARGE_MIN_HEIGHT_DP),
        )
    }

    @Test
    fun narrowWidgetsAreSmallWhateverTheirHeight() {
        assertEquals(WidgetSizeBucket.SMALL, WidgetSizeBucket.of(150f, 40f))
        assertEquals(WidgetSizeBucket.SMALL, WidgetSizeBucket.of(150f, 300f))
        assertEquals(WidgetSizeBucket.SMALL, WidgetSizeBucket.of(0f, 0f))
    }

    @Test
    fun wideWidgetsAreBarsUntilTallEnoughForTheCard() {
        assertEquals(WidgetSizeBucket.WIDE, WidgetSizeBucket.of(320f, 80f))
        assertEquals(WidgetSizeBucket.WIDE, WidgetSizeBucket.of(320f, 109.9f))
        assertEquals(WidgetSizeBucket.LARGE, WidgetSizeBucket.of(320f, 180f))
    }

    @Test
    fun invalidSizesFallBackToSmall() {
        assertEquals(WidgetSizeBucket.SMALL, WidgetSizeBucket.of(Float.NaN, 100f))
        assertEquals(WidgetSizeBucket.SMALL, WidgetSizeBucket.of(300f, Float.NaN))
    }

    // ---- Throttle ----

    @Test
    fun firstChangePushesAtOnce() {
        val throttle = WidgetThrottle(1_000)
        assertEquals(0L, throttle.request(5_000))
    }

    @Test
    fun burstIsCoalescedIntoThePendingPush() {
        val throttle = WidgetThrottle(1_000)
        assertEquals(0L, throttle.request(5_000))
        assertNull(throttle.request(5_001))
        assertNull(throttle.request(5_002))
    }

    @Test
    fun changeSoonAfterAPushWaitsForTheRestOfTheInterval() {
        val throttle = WidgetThrottle(1_000)
        throttle.request(5_000)
        throttle.pushed(5_000)
        assertEquals(700L, throttle.request(5_300))
        assertNull(throttle.request(5_400))
        throttle.pushed(6_000)
        assertEquals(1_000L, throttle.request(6_000))
    }

    @Test
    fun changeLongAfterAPushGoesAtOnce() {
        val throttle = WidgetThrottle(1_000)
        throttle.request(5_000)
        throttle.pushed(5_000)
        assertEquals(0L, throttle.request(6_000))
        throttle.pushed(6_000)
        assertEquals(0L, throttle.request(60_000))
    }

    @Test
    fun clockGoingBackwardsDoesNotBlockPushes() {
        val throttle = WidgetThrottle(1_000)
        throttle.request(5_000)
        throttle.pushed(5_000)
        assertEquals(0L, throttle.request(1_000))
    }

    @Test
    fun cancelledPushAllowsANewOne() {
        val throttle = WidgetThrottle(1_000)
        throttle.request(5_000)
        throttle.cancel()
        assertEquals(0L, throttle.request(5_010))
    }

    // ---- Play/pause and liveness ----

    @Test
    fun pauseShowsOnlyWhenPlaybackIsWantedAndPossible() {
        assertTrue(showsPause(playWhenReady = true, playbackState = Player.STATE_READY, hasItems = true))
        assertTrue(showsPause(playWhenReady = true, playbackState = Player.STATE_BUFFERING, hasItems = true))
        assertFalse(showsPause(playWhenReady = false, playbackState = Player.STATE_READY, hasItems = true))
        assertFalse(showsPause(playWhenReady = true, playbackState = Player.STATE_IDLE, hasItems = true))
        assertFalse(showsPause(playWhenReady = true, playbackState = Player.STATE_ENDED, hasItems = true))
        assertFalse(showsPause(playWhenReady = true, playbackState = Player.STATE_READY, hasItems = false))
    }

    @Test
    fun liveOnlyInTheProcessThatWroteIt() {
        val snapshot = WidgetSnapshot(title = "Song", live = true, pid = 42)
        assertTrue(snapshot.isLiveIn(42))
        assertFalse(snapshot.isLiveIn(43))
        assertFalse(snapshot.copy(live = false).isLiveIn(42))
    }

    @Test
    fun stoppedKeepsTheSongButNotPlayingOrLive() {
        val snapshot = WidgetSnapshot("Song", "Artist", "content://x", playing = true, live = true, pid = 7)
        val stopped = snapshot.stopped()
        assertEquals("Song", stopped.title)
        assertEquals("Artist", stopped.artist)
        assertEquals("content://x", stopped.artworkUri)
        assertFalse(stopped.playing)
        assertFalse(stopped.live)
    }

    @Test
    fun playActionPrefersTheMediaButtonThenTheControllerThenTheApp() {
        assertEquals(WidgetPlayAction.MEDIA_BUTTON, playActionFor(hasSavedQueue = true, live = false))
        assertEquals(WidgetPlayAction.MEDIA_BUTTON, playActionFor(hasSavedQueue = true, live = true))
        assertEquals(WidgetPlayAction.CONTROLLER, playActionFor(hasSavedQueue = false, live = true))
        assertEquals(WidgetPlayAction.OPEN_APP, playActionFor(hasSavedQueue = false, live = false))
    }

    // ---- Text lines ----

    @Test
    fun linesShowSongAndArtist() {
        val lines = widgetLines(WidgetSnapshot(title = " Song ", artist = "Artist"), "Raspify", "hint")
        assertEquals(WidgetLines("Song", "Artist"), lines)
    }

    @Test
    fun blankArtistIsDropped() {
        assertEquals(WidgetLines("Song", null), widgetLines(WidgetSnapshot(title = "Song", artist = "  "), "R", "h"))
        assertEquals(WidgetLines("Song", null), widgetLines(WidgetSnapshot(title = "Song"), "R", "h"))
    }

    @Test
    fun nothingPlayedShowsTheAppNameAndHint() {
        assertEquals(WidgetLines("Raspify", "hint"), widgetLines(WidgetSnapshot.EMPTY, "Raspify", "hint"))
        assertEquals(
            WidgetLines("Raspify", "hint"),
            widgetLines(WidgetSnapshot(title = "   ", artist = "Artist"), "Raspify", "hint"),
        )
    }

    // ---- Commands ----

    @Test
    fun commandsParseByNameOnly() {
        assertEquals(WidgetCommand.NEXT, WidgetCommand.parse("NEXT"))
        assertEquals(WidgetCommand.PREVIOUS, WidgetCommand.parse("PREVIOUS"))
        assertEquals(WidgetCommand.PLAY_PAUSE, WidgetCommand.parse("PLAY_PAUSE"))
        assertNull(WidgetCommand.parse("next"))
        assertNull(WidgetCommand.parse(""))
        assertNull(WidgetCommand.parse(null))
    }

    // ---- Cover sizing ----

    @Test
    fun sampleSizeKeepsTheLongerSideAtLeastTheTarget() {
        assertEquals(1, coverSampleSize(300, 300, 256))
        assertEquals(2, coverSampleSize(800, 800, 256))
        assertEquals(4, coverSampleSize(1200, 600, 256))
        assertEquals(1, coverSampleSize(100, 100, 256))
        assertEquals(1, coverSampleSize(0, 100, 256))
        assertEquals(1, coverSampleSize(100, 100, 0))
    }

    @Test
    fun targetSizeFitsTheLongerSideKeepingTheAspect() {
        assertEquals(256 to 256, coverTargetSize(300, 300, 256))
        assertEquals(256 to 128, coverTargetSize(600, 300, 256))
        assertEquals(200 to 100, coverTargetSize(200, 100, 256))
        assertEquals(1 to 256, coverTargetSize(1, 2048, 256))
        assertEquals(256 to 255, coverTargetSize(1000, 999, 256))
        assertEquals(0 to 0, coverTargetSize(0, 0, 256))
    }
}
