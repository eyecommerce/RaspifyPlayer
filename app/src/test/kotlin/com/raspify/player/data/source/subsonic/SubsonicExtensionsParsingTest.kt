package com.raspify.player.data.source.subsonic

import com.raspify.player.core.model.RadioStation
import com.raspify.player.core.model.ReplayGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Subsonic parser extensions: OpenSubsonic `replayGain` and `getInternetRadioStations`. */
class SubsonicExtensionsParsingTest {

    private val src = "srv-test"

    private fun ok(payload: String): String =
        """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true$payload}}"""

    private fun song(extra: String): String = """{"id":"s1","title":"Song","duration":200$extra}"""

    private fun parsedSong(extra: String) =
        parseSong(checkSubsonicResponse(ok(""","song":${song(extra)}"""), false), src)!!

    // --- ReplayGain ---------------------------------------------------------------------------------------

    @Test
    fun `a full replayGain object is parsed`() {
        val parsed = parsedSong(""","replayGain":{"trackGain":-6.5,"albumGain":-7.25,"trackPeak":0.98,"albumPeak":1.0}""")
        assertEquals(ReplayGain(trackGainDb = -6.5f, albumGainDb = -7.25f, trackPeak = 0.98f, albumPeak = 1.0f), parsed.replayGain)
    }

    @Test
    fun `missing or empty replayGain gives null`() {
        assertNull(parsedSong("").replayGain)
        assertNull(parsedSong(""","replayGain":{}""").replayGain)
        assertNull(parsedSong(""","replayGain":null""").replayGain)
        assertNull(parsedSong(""","replayGain":"loud"""").replayGain)
        assertNull(parsedSong(""","replayGain":[1,2]""").replayGain)
    }

    @Test
    fun `partial data keeps what is usable`() {
        val trackOnly = parsedSong(""","replayGain":{"trackGain":"-3.1","trackPeak":0.5}""").replayGain
        assertEquals(ReplayGain(trackGainDb = -3.1f, trackPeak = 0.5f), trackOnly)

        val albumOnly = parsedSong(""","replayGain":{"albumGain":2}""").replayGain
        assertEquals(ReplayGain(albumGainDb = 2f), albumOnly)
    }

    @Test
    fun `garbage values are dropped one by one`() {
        val gain = parsedSong(
            ""","replayGain":{"trackGain":"abc","albumGain":-4.0,"trackPeak":0,"albumPeak":-1,"baseGain":1}""",
        ).replayGain
        assertEquals(ReplayGain(albumGainDb = -4.0f), gain)

        // Peaks alone are useless; absurd gains are broken tags.
        assertNull(parsedSong(""","replayGain":{"trackPeak":0.9,"albumPeak":0.9}""").replayGain)
        assertNull(parsedSong(""","replayGain":{"trackGain":-120,"albumGain":99}""").replayGain)
        assertNull(parsedSong(""","replayGain":{"trackGain":"NaN","albumGain":"Infinity"}""").replayGain)
    }

    @Test
    fun `album songs carry their replayGain`() {
        val body = ok(
            ""","album":{"id":"al-1","name":"First","song":[${song(""","replayGain":{"trackGain":-1.5,"albumGain":-2.5}""")}]}""",
        )
        val detail = parseAlbumDetail(checkSubsonicResponse(body, false), src)
        assertEquals(ReplayGain(trackGainDb = -1.5f, albumGainDb = -2.5f), detail.songs.single().replayGain)
    }

    // --- Internet radio stations ----------------------------------------------------------------------------

    @Test
    fun `stations are parsed in server order`() {
        val body = ok(
            ""","internetRadioStations":{"internetRadioStation":[
                {"id":"1","name":"Radio Uno","streamUrl":"http://icecast.example.com/uno.mp3","homePageUrl":"https://uno.example.com"},
                {"id":2,"name":"Due","streamUrl":"https://example.com/due.pls"}
            ]}""",
        )
        val stations = parseInternetRadioStations(checkSubsonicResponse(body, false), src)
        assertEquals(
            listOf(
                RadioStation("1", src, "Radio Uno", "http://icecast.example.com/uno.mp3", "https://uno.example.com"),
                RadioStation("2", src, "Due", "https://example.com/due.pls", null),
            ),
            stations,
        )
    }

    @Test
    fun `a single station object and the homepageUrl spelling are accepted`() {
        val body = ok(
            ""","internetRadioStations":{"internetRadioStation":{"id":"7","name":"Sette","streamUrl":"http://x.example/s","homepageUrl":"http://sette.example"}}""",
        )
        val station = parseInternetRadioStations(checkSubsonicResponse(body, false), src).single()
        assertEquals("http://sette.example", station.homePageUrl)
    }

    @Test
    fun `no stations and broken entries give what can be played`() {
        assertTrue(parseInternetRadioStations(checkSubsonicResponse(ok(""), false), src).isEmpty())
        assertTrue(parseInternetRadioStations(checkSubsonicResponse(ok(""","internetRadioStations":{}"""), false), src).isEmpty())
        assertTrue(parseInternetRadioStations(checkSubsonicResponse(ok(""","internetRadioStations":"""""), false), src).isEmpty())

        val body = ok(
            ""","internetRadioStations":{"internetRadioStation":[
                {"name":"No id","streamUrl":"http://a.example/s"},
                {"id":"2","name":"No url"},
                {"id":"3","name":"Not http","streamUrl":"rtsp://b.example/s"},
                {"id":"4","streamUrl":"HTTPS://c.example/s","homePageUrl":"javascript:alert(1)"},
                {"id":"4","name":"Duplicate","streamUrl":"http://d.example/s"},
                "junk"
            ]}""",
        )
        val stations = parseInternetRadioStations(checkSubsonicResponse(body, false), src)
        assertEquals(listOf("4"), stations.map { it.id })
        assertEquals(UNTITLED_STATION, stations.single().name)
        assertNull(stations.single().homePageUrl)
    }
}
