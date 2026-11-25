package com.raspify.player.data.downloads

import com.raspify.player.data.source.SourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** A browse answer found in the downloads ([value] may itself be null, e.g. `getSong`). */
internal class OfflineHit<out T>(val value: T)

/**
 * The online/offline state machine of one [OfflineAwareSource], without Android dependencies (tested on the JVM).
 *
 * - **Offline** ([isOnline] false): a call the downloads can answer is answered from them without asking the server,
 *   and [serving] turns true.
 * - **Online, not serving**: the server is asked. A `SourceException(NETWORK)` turns into an answer from the downloads
 *   ([serving] true). Any other error (AUTH, NOT_FOUND, SERVER...) is never masked: it is rethrown, and it proves the
 *   server answered, so [serving] turns false.
 * - **Online, serving**: for [RETRY_COOLDOWN_MS] after the last network failure calls are answered from the downloads
 *   without waiting for another connection timeout; after that the next call first probes the server with one short
 *   [ping] (at most [INLINE_PROBE_TIMEOUT_MS]; a slower one counts as a failure). A probe that reaches the server
 *   ends serving; the call then goes to the server. **A browse call never waits for a probe that is already
 *   running** (the recovery supervisor's, or another call's): it answers from the downloads at once.
 * - **No completed downloads** for the source: the downloads are never used. The server's own result or error comes
 *   back unchanged (the "Server non raggiungibile" placeholders, the retries) and [serving] stays false.
 * - What the downloads cannot answer (a playlist, an album with no downloaded song) rethrows the original network
 *   error; while offline it is passed to the server, whose in-memory browse cache may still have it (an offline call
 *   fails at once).
 *
 * "Network failure" means `SourceException.Reason.NETWORK`, which includes a reverse proxy answering that the server
 * behind it is down (HTTP 502/503/504, see `SubsonicErrors.httpError`).
 *
 * [superviseRecovery] brings the source back when the network does: while [serving], it probes the server on every
 * connectivity change and with a backoff in between, each probe bounded by [PROBE_TIMEOUT_MS].
 *
 * @param isOnline whether a default network exists now (`NetworkMonitor.isOnline.value`).
 * @param ping the server's own `ping()` (not the wrapper's). It is cancelled when a probe runs out of time.
 * @param nowMs a monotonic clock in milliseconds.
 * @param inlineProbeTimeoutMs the budget of the probe a browse call makes.
 * @param probeTimeoutMs the budget of a recovery probe ([probe] forced).
 */
internal class OfflineGate(
    private val isOnline: () -> Boolean,
    private val ping: suspend () -> Unit,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val inlineProbeTimeoutMs: Long = INLINE_PROBE_TIMEOUT_MS,
    private val probeTimeoutMs: Long = PROBE_TIMEOUT_MS,
) {
    private val servingState = MutableStateFlow(false)

    /** True while browse calls are answered from the downloads. */
    val serving: StateFlow<Boolean> = servingState.asStateFlow()

    @Volatile private var lastFailureAtMs: Long? = null
    @Volatile private var lastProbeAtMs: Long? = null
    @Volatile private var lastError: SourceException? = null

    /** Held while a probe runs. Nobody waits on it: a caller that cannot take it skips its probe. */
    private val probeLock = Mutex()

    /**
     * Runs one browse call. [library] returns the source's offline library, or null when it has no completed
     * download (it waits for the download index first); [answer] answers from it, or returns null when the
     * downloads cannot; [call] asks the server. While serving it never waits for a probe already in flight, and its
     * own probe is bounded by [inlineProbeTimeoutMs].
     */
    suspend fun <T> run(
        library: suspend () -> OfflineLibrary?,
        answer: suspend (OfflineLibrary) -> OfflineHit<T>?,
        call: suspend () -> T,
    ): T {
        if (!isOnline()) {
            val offlineLibrary = library()
            if (offlineLibrary == null) {
                servingState.value = false
                return call()
            }
            servingState.value = true
            answer(offlineLibrary)?.let { return it.value }
            return call()
        }

        if (servingState.value && !quickProbe()) {
            val offlineLibrary = library()
            if (offlineLibrary != null) {
                answer(offlineLibrary)?.let { return it.value }
                throw lastError ?: noNetworkError()
            }
            // The downloads were removed meanwhile: back to the server alone.
            servingState.value = false
        }

        val result = try {
            call()
        } catch (error: SourceException) {
            if (error.reason != SourceException.Reason.NETWORK) {
                servingState.value = false
                throw error
            }
            val offlineLibrary = library()
            if (offlineLibrary == null) {
                servingState.value = false
                throw error
            }
            recordFailure(error)
            servingState.value = true
            answer(offlineLibrary)?.let { return it.value }
            throw error
        }
        servingState.value = false
        return result
    }

    /**
     * While [serving] and online, asks the server whether it is reachable again ([ping]); returns true when the
     * server answered (serving ended), false otherwise. Not [force]d, it is the browse calls' probe: skipped within
     * [RETRY_COOLDOWN_MS] of the last network failure and bounded by [inlineProbeTimeoutMs]. [force]d (a connectivity
     * change, the recovery backoff), it is skipped only within [MIN_PROBE_GAP_MS] of the last probe (two collectors
     * probing at once) and bounded by [probeTimeoutMs]. Single flight without waiting: while another probe runs, this
     * one returns false at once (the running probe's outcome shows in [serving]). Never throws (cancellation aside).
     */
    suspend fun probe(force: Boolean): Boolean {
        if (!force) return quickProbe()
        if (!servingState.value) return true
        if (!isOnline()) return false
        if (!probeLock.tryLock()) return false
        try {
            if (!servingState.value) return true
            if (lastProbeAtMs?.let { nowMs() - it < MIN_PROBE_GAP_MS } == true) return false
            return probeLocked(probeTimeoutMs)
        } finally {
            probeLock.unlock()
        }
    }

    /** The browse calls' probe: never waits for a running probe, skipped within the cooldown, short budget. */
    private suspend fun quickProbe(): Boolean {
        if (!servingState.value) return true
        if (!isOnline()) return false
        if (inCooldown()) return false
        if (!probeLock.tryLock()) return false
        try {
            // Another probe may have finished just now: its outcome stands.
            if (!servingState.value) return true
            if (inCooldown()) return false
            return probeLocked(inlineProbeTimeoutMs)
        } finally {
            probeLock.unlock()
        }
    }

    private fun inCooldown(): Boolean = lastFailureAtMs?.let { nowMs() - it < RETRY_COOLDOWN_MS } ?: false

    /** One [ping] within [timeoutMs], with [probeLock] held. True when the server answered (serving ends). */
    private suspend fun probeLocked(timeoutMs: Long): Boolean {
        lastProbeAtMs = nowMs()
        val reached = try {
            // Null when the budget ran out: the ping is cancelled (OkHttp cancels its call) and counts as unreachable.
            withTimeoutOrNull(timeoutMs) {
                ping()
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceException) {
            if (error.reason == SourceException.Reason.NETWORK) {
                recordFailure(error)
                return false
            }
            // The server answered (wrong password, server error...): that error belongs to the real calls.
            servingState.value = false
            return true
        } catch (error: IOException) {
            recordFailure(null)
            return false
        } catch (error: RuntimeException) {
            recordFailure(null)
            return false
        }
        if (reached == null) {
            recordFailure(null)
            return false
        }
        servingState.value = false
        return true
    }

    /** The server answered a call outside [run] (an explicit `ping()`): it is reachable. */
    fun markReachable() {
        servingState.value = false
    }

    /** The user asked for fresh data ("Riprova", pull to refresh): the next call probes the server at once. */
    fun resetCooldown() {
        lastFailureAtMs = null
    }

    /**
     * Runs for as long as the caller collects: whenever [serving] is true, probes the server after each
     * [connectivity] change (its current value is skipped) and otherwise every [RECOVERY_FIRST_MS], doubling up to
     * [RECOVERY_MAX_MS]. A successful probe ends serving. Each probe takes at most [probeTimeoutMs].
     */
    suspend fun superviseRecovery(connectivity: Flow<Any>) {
        servingState.collectLatest { serving ->
            if (!serving) return@collectLatest
            var waitMs = RECOVERY_FIRST_MS
            while (true) {
                val changed = withTimeoutOrNull(waitMs) { connectivity.drop(1).first() } != null
                if (isOnline() && probe(force = true)) return@collectLatest
                waitMs = if (changed) RECOVERY_FIRST_MS else (waitMs * 2).coerceAtMost(RECOVERY_MAX_MS)
            }
        }
    }

    private fun recordFailure(error: SourceException?) {
        lastFailureAtMs = nowMs()
        if (error != null) lastError = error
    }

    companion object {
        /** After a network failure, calls are answered from the downloads this long without asking the server. */
        const val RETRY_COOLDOWN_MS = 30_000L

        /** Budget of the probe a browse call makes after the cooldown: past it the server counts as unreachable. */
        const val INLINE_PROBE_TIMEOUT_MS = 2_000L

        /** Budget of a recovery probe, so it never runs for a whole connection timeout. */
        const val PROBE_TIMEOUT_MS = 6_000L

        /** Forced probes closer than this are merged (the banner and Android Auto both supervise). */
        const val MIN_PROBE_GAP_MS = 3_000L

        /** First wait between recovery probes without a connectivity change. */
        const val RECOVERY_FIRST_MS = 10_000L

        /** Longest wait between recovery probes. */
        const val RECOVERY_MAX_MS = 120_000L

        /** The error of a call the downloads cannot answer while no network exists. */
        fun noNetworkError(): SourceException = SourceException(
            "Nessuna connessione di rete: sono disponibili solo i brani scaricati",
            SourceException.Reason.NETWORK,
        )
    }
}
