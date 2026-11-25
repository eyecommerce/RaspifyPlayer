package com.raspify.player.data.downloads

import com.raspify.player.core.model.Song
import com.raspify.player.data.source.SourceException
import com.raspify.player.data.source.SourceException.Reason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OfflineGateTest {

    private var online = true
    private var now = 0L
    private var pings = 0
    private var pingError: SourceException? = null

    private val gate = OfflineGate(
        isOnline = { online },
        ping = {
            pings++
            pingError?.let { throw it }
        },
        nowMs = { now },
    )

    private val downloaded = OfflineLibrary("srv", listOf(Song(id = "1", sourceId = "srv", title = "Scaricato")))
    private var library: OfflineLibrary? = downloaded
    private var calls = 0

    private val networkError = SourceException("rete", Reason.NETWORK)

    /** One browse call: the downloads answer "offline", the server answers [server] (or throws it). */
    private suspend fun browse(server: () -> String, answerable: Boolean = true): String = gate.run(
        library = { library },
        answer = { if (answerable) OfflineHit("offline") else null },
        call = {
            calls++
            server()
        },
    )

    private fun failing(error: SourceException): () -> String = { throw error }

    private suspend fun expectError(block: suspend () -> Unit): SourceException {
        try {
            block()
        } catch (error: SourceException) {
            return error
        }
        fail("expected a SourceException")
        throw AssertionError()
    }

    @Test
    fun onlineSuccessGoesToTheServer() = runBlocking {
        assertEquals("server", browse({ "server" }))
        assertFalse(gate.serving.value)
        assertEquals(1, calls)
    }

    @Test
    fun networkFailureIsAnsweredFromTheDownloads() = runBlocking {
        assertEquals("offline", browse(failing(networkError)))
        assertTrue(gate.serving.value)
    }

    @Test
    fun noDownloadsKeepsTheServerError() = runBlocking {
        library = null
        val error = expectError { browse(failing(networkError)) }
        assertSame(networkError, error)
        assertFalse(gate.serving.value)
    }

    @Test
    fun authErrorsAreNeverMasked() = runBlocking {
        val auth = SourceException("password", Reason.AUTH)
        assertSame(auth, expectError { browse(failing(auth)) })
        assertFalse(gate.serving.value)
        val server = SourceException("500", Reason.SERVER)
        assertSame(server, expectError { browse(failing(server)) })
    }

    @Test
    fun unanswerableCallsRethrowTheNetworkError() = runBlocking {
        assertSame(networkError, expectError { browse(failing(networkError), answerable = false) })
        assertTrue(gate.serving.value)
    }

    @Test
    fun offlineAnswersWithoutAskingTheServer() = runBlocking {
        online = false
        assertEquals("offline", browse({ "server" }))
        assertEquals(0, calls)
        assertTrue(gate.serving.value)
    }

    @Test
    fun offlineWithoutDownloadsBehavesAsBefore() = runBlocking {
        online = false
        library = null
        assertSame(networkError, expectError { browse(failing(networkError)) })
        assertEquals(1, calls)
        assertFalse(gate.serving.value)
    }

    @Test
    fun offlineUnanswerableCallsTryTheServer() = runBlocking {
        online = false
        assertEquals("cached", browse({ "cached" }, answerable = false))
        assertEquals(1, calls)
    }

    @Test
    fun servingDoesNotRetryTheServerDuringTheCooldown() = runBlocking {
        browse(failing(networkError))
        now += OfflineGate.RETRY_COOLDOWN_MS - 1
        assertEquals("offline", browse({ "server" }))
        assertEquals(1, calls)
        assertEquals(0, pings)
        assertTrue(gate.serving.value)
    }

    @Test
    fun afterTheCooldownAPingDecides() = runBlocking {
        browse(failing(networkError))
        now += OfflineGate.RETRY_COOLDOWN_MS

        // Still unreachable: one ping, answered from the downloads, cooldown restarted.
        pingError = networkError
        assertEquals("offline", browse({ "server" }))
        assertEquals(1, pings)
        assertEquals(1, calls)
        assertEquals("offline", browse({ "server" }))
        assertEquals(1, pings)

        // Reachable again: the ping ends serving and the call goes to the server.
        now += OfflineGate.RETRY_COOLDOWN_MS
        pingError = null
        assertEquals("server", browse({ "server" }))
        assertEquals(2, pings)
        assertFalse(gate.serving.value)
    }

    @Test
    fun resetCooldownProbesAtOnce() = runBlocking {
        browse(failing(networkError))
        gate.resetCooldown()
        assertEquals("server", browse({ "server" }))
        assertEquals(1, pings)
        assertFalse(gate.serving.value)
    }

    @Test
    fun aPingAnsweredWithAuthEndsServingAndTheRealErrorShows() = runBlocking {
        browse(failing(networkError))
        gate.resetCooldown()
        pingError = SourceException("password", Reason.AUTH)
        val auth = SourceException("password", Reason.AUTH)
        assertSame(auth, expectError { browse(failing(auth)) })
        assertFalse(gate.serving.value)
    }

    @Test
    fun downloadsRemovedWhileServingGoBackToTheServer() = runBlocking {
        browse(failing(networkError))
        library = null
        assertEquals("server", browse({ "server" }))
        assertFalse(gate.serving.value)
    }

    @Test
    fun theIndexIsAwaitedBeforeAnswering() = runBlocking {
        val loaded = CompletableDeferred<OfflineLibrary?>()
        val pending = async {
            gate.run(
                library = { loaded.await() },
                answer = { OfflineHit("offline") },
                call = { throw networkError },
            )
        }
        yield()
        assertFalse(pending.isCompleted)
        loaded.complete(downloaded)
        assertEquals("offline", pending.await())
    }

    @Test
    fun forcedProbesAreMergedAndNeedANetwork() = runBlocking {
        browse(failing(networkError))
        pingError = networkError
        assertFalse(gate.probe(force = true))
        assertFalse(gate.probe(force = true))
        assertEquals(1, pings)
        now += OfflineGate.MIN_PROBE_GAP_MS
        online = false
        assertFalse(gate.probe(force = true))
        assertEquals(1, pings)
        online = true
        pingError = null
        assertTrue(gate.probe(force = true))
        assertFalse(gate.serving.value)
        // Not serving: nothing to probe.
        assertTrue(gate.probe(force = true))
        assertEquals(2, pings)
    }

    @Test
    fun aReconnectionPingsAndBringsTheSourceBack() = runBlocking {
        val connectivity = MutableStateFlow<Any>(false to false)
        val supervisor = launch { gate.superviseRecovery(connectivity) }
        online = false
        browse({ "server" })
        assertTrue(gate.serving.value)
        // Let the supervisor start waiting for a connectivity change.
        repeat(20) { yield() }

        online = true
        connectivity.value = true to false
        withTimeout(5_000) { gate.serving.first { !it } }
        assertEquals(1, pings)
        supervisor.cancel()
    }

    @Test
    fun anExplicitPingMarksTheServerReachable() = runBlocking {
        browse(failing(networkError))
        gate.markReachable()
        assertFalse(gate.serving.value)
    }

    // ---- Browse calls never wait for a probe

    /** A gate whose ping waits on [pingGate] (or forever) and whose probe budgets are small. */
    private fun slowGate(pingGate: CompletableDeferred<Unit>, inlineMs: Long = 50L, probeMs: Long = 60_000L) = OfflineGate(
        isOnline = { online },
        ping = {
            pings++
            pingGate.await()
        },
        nowMs = { now },
        inlineProbeTimeoutMs = inlineMs,
        probeTimeoutMs = probeMs,
    )

    private suspend fun OfflineGate.browseOn(server: () -> String): String = run(
        library = { library },
        answer = { OfflineHit("offline") },
        call = {
            calls++
            server()
        },
    )

    @Test
    fun aBrowseCallDoesNotWaitForARunningRecoveryProbe() = runBlocking {
        val hung = CompletableDeferred<Unit>()
        val slow = slowGate(hung)
        assertEquals("offline", slow.browseOn(failing(networkError)))
        now += OfflineGate.RETRY_COOLDOWN_MS
        // The supervisor's probe hangs on a server that drops packets.
        val probing = async { slow.probe(force = true) }
        repeat(5) { yield() }
        assertEquals(1, pings)
        // Past the cooldown, but the running probe holds the lock: answered from the downloads at once.
        assertEquals("offline", withTimeout(1_000) { slow.browseOn({ "server" }) })
        assertEquals(1, pings)
        assertEquals(1, calls)
        // A second forced probe (the other supervisor) does not queue either.
        assertFalse(withTimeout(1_000) { slow.probe(force = true) })
        hung.complete(Unit)
        assertTrue(probing.await())
        assertFalse(slow.serving.value)
    }

    @Test
    fun aSlowInlinePingCountsAsAFailureAndArmsTheCooldown() = runBlocking {
        val never = CompletableDeferred<Unit>()
        val slow = slowGate(never, inlineMs = 50L)
        slow.browseOn(failing(networkError))
        now += OfflineGate.RETRY_COOLDOWN_MS
        // The inline ping runs out of its short budget: the call is answered from the downloads.
        assertEquals("offline", withTimeout(2_000) { slow.browseOn({ "server" }) })
        assertEquals(1, pings)
        assertTrue(slow.serving.value)
        // Cooldown armed again: no new ping.
        assertEquals("offline", slow.browseOn({ "server" }))
        assertEquals(1, pings)
        assertEquals(1, calls)
    }

    @Test
    fun aRecoveryProbeIsBoundedToo() = runBlocking {
        val never = CompletableDeferred<Unit>()
        val slow = slowGate(never, probeMs = 50L)
        slow.browseOn(failing(networkError))
        assertFalse(withTimeout(2_000) { slow.probe(force = true) })
        assertTrue(slow.serving.value)
    }

    @Test
    fun aGatewayErrorDuringACallIsAnsweredFromTheDownloads() = runBlocking {
        // SubsonicErrors maps a proxy's 502 to NETWORK: the downloads answer and the gate serves.
        val gateway = SourceException("proxy 502", Reason.NETWORK)
        assertEquals("offline", browse(failing(gateway)))
        assertTrue(gate.serving.value)
        // A recovery ping answered 502 again keeps serving.
        pingError = gateway
        assertFalse(gate.probe(force = true))
        assertTrue(gate.serving.value)
    }
}
