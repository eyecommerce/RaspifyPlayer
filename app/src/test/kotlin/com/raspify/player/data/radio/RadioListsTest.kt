package com.raspify.player.data.radio

import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import com.raspify.player.core.model.RadioStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioListsTest {

    private fun server(id: String, name: String = "S$id") =
        RadioStation(id = id, sourceId = "srv-1", name = name, streamUrl = "http://radio.example/$id")

    private fun custom(id: String, name: String = "C$id") =
        RadioStation(id = id, sourceId = CUSTOM_RADIO_SOURCE_ID, name = name, streamUrl = "https://mine.example/$id")

    @Test
    fun cleanServerStations_dropsInvalidAndDuplicateEntries() {
        val raw = listOf(
            RadioStation(id = " 1 ", sourceId = "whatever", name = "  Uno ", streamUrl = " http://a.example/s "),
            RadioStation(id = "", sourceId = "srv-1", name = "No id", streamUrl = "http://b.example/s"),
            RadioStation(id = "3", sourceId = "srv-1", name = " ", streamUrl = "http://c.example/s"),
            RadioStation(id = "4", sourceId = "srv-1", name = "Bad url", streamUrl = "mms://d.example/s"),
            RadioStation(id = "1", sourceId = "srv-1", name = "Duplicate", streamUrl = "http://e.example/s"),
            RadioStation(id = "5", sourceId = "srv-1", name = "Cinque", streamUrl = "https://f.example/s", homePageUrl = "nope"),
        )
        val clean = RadioLists.cleanServerStations("srv-1", raw)
        assertEquals(
            listOf(
                RadioStation(id = "1", sourceId = "srv-1", name = "Uno", streamUrl = "http://a.example/s"),
                RadioStation(id = "5", sourceId = "srv-1", name = "Cinque", streamUrl = "https://f.example/s"),
            ),
            clean,
        )
    }

    @Test
    fun combine_putsServerStationsFirstAndKeepsEachOnce() {
        val list = RadioLists.combine(listOf(server("1"), server("2"), server("1")), listOf(custom("1"), custom("a")))
        assertEquals(listOf(server("1"), server("2"), custom("1"), custom("a")), list)
    }

    @Test
    fun queueFrom_startsAtTheStationInTheWholeList() {
        val list = listOf(server("1"), server("2"), custom("a"), custom("b"))
        assertEquals(RadioQueue(list, 2), RadioLists.queueFrom(list, CUSTOM_RADIO_SOURCE_ID, "a"))
        assertEquals(RadioQueue(list, 1), RadioLists.queueFrom(list, "srv-1", "2"))
    }

    @Test
    fun queueFrom_matchesSourceAndIdTogether() {
        val list = listOf(server("1"), custom("1"))
        assertEquals(1, RadioLists.queueFrom(list, CUSTOM_RADIO_SOURCE_ID, "1")?.startIndex)
        assertEquals(0, RadioLists.queueFrom(list, "srv-1", "1")?.startIndex)
        assertNull(RadioLists.queueFrom(list, "srv-2", "1"))
        assertNull(RadioLists.queueFrom(emptyList(), "srv-1", "1"))
    }

    @Test
    fun listState_stationsAreServerThenCustom() {
        val state = RadioListState(sourceId = "srv-1", serverStations = listOf(server("1")), customStations = listOf(custom("a")))
        assertEquals(listOf(server("1"), custom("a")), state.stations)
        assertTrue(RadioLists.isCustom(custom("a")))
        assertFalse(RadioLists.isCustom(server("1")))
    }

    // ---- Cache policy --------------------------------------------------------------------------------------------

    @Test
    fun entry_freshAfterLoadThenStale() {
        val entry = RadioServerEntry.EMPTY.loaded(listOf(server("1")), now = 1_000)
        assertTrue(entry.isFresh(1_000 + RadioServerEntry.FRESH_MS - 1))
        assertFalse(entry.shouldReload(1_000 + RadioServerEntry.FRESH_MS - 1))
        assertFalse(entry.isFresh(1_000 + RadioServerEntry.FRESH_MS))
        assertTrue(entry.shouldReload(1_000 + RadioServerEntry.FRESH_MS))
    }

    @Test
    fun entry_failureKeepsStationsAndBacksOff() {
        val loaded = RadioServerEntry.EMPTY.loaded(listOf(server("1")), now = 0)
        val failed = loaded.failed(now = 10_000)
        assertEquals(listOf(server("1")), failed.stations)
        assertFalse(failed.isFresh(10_001))
        assertTrue(failed.inBackoff(10_000 + RadioServerEntry.FAILURE_BACKOFF_MS - 1))
        assertFalse(failed.shouldReload(10_000 + RadioServerEntry.FAILURE_BACKOFF_MS - 1))
        assertTrue(failed.shouldReload(10_000 + RadioServerEntry.FAILURE_BACKOFF_MS))
        // A later success clears the failure.
        assertTrue(failed.loaded(emptyList(), now = 500_000).isFresh(500_001))
    }

    @Test
    fun entry_neverLoadedNeedsALoad() {
        assertTrue(RadioServerEntry.EMPTY.shouldReload(0))
        val failedFirst = RadioServerEntry.EMPTY.failed(now = 0)
        assertEquals(emptyList<RadioStation>(), failedFirst.stations)
        assertTrue(failedFirst.inBackoff(1))
    }
}
