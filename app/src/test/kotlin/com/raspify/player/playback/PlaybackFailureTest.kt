package com.raspify.player.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFailureTest {

    @Test
    fun `a read-only cache source that lost its data is recognised through the causes`() {
        val placeholder = java.io.IOException("PlaceholderDataSource cannot be opened")
        assertTrue(isCacheOnlyReadFailure(placeholder))
        assertTrue(isCacheOnlyReadFailure(RuntimeException("wrapped", java.io.IOException("x", placeholder))))
        assertFalse(isCacheOnlyReadFailure(java.io.IOException("Connection reset")))
        assertFalse(isCacheOnlyReadFailure(IllegalStateException("PlaceholderDataSource")))
        assertFalse(isCacheOnlyReadFailure(java.io.IOException()))
    }

    @Test
    fun `a lost or unreachable network is never blamed on the song`() {
        listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        ).forEach { code ->
            assertEquals(PlaybackFailure.CONNECTIVITY, classifyPlaybackFailure(code, httpStatus = null, networkCause = false))
        }
        // A read failure without a specific code counts as the network only when the socket itself failed.
        assertEquals(
            PlaybackFailure.CONNECTIVITY,
            classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, httpStatus = null, networkCause = true),
        )
        assertEquals(
            PlaybackFailure.TRACK,
            classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, httpStatus = null, networkCause = false),
        )
    }

    @Test
    fun `a 5xx answer is a server problem, any other refusal belongs to the song`() {
        listOf(500, 502, 503, 504).forEach { status ->
            assertEquals(
                PlaybackFailure.SERVER,
                classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, status, networkCause = false),
            )
        }
        listOf(401, 403, 404, 410, null).forEach { status ->
            assertEquals(
                PlaybackFailure.TRACK,
                classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, status, networkCause = false),
            )
        }
    }

    @Test
    fun `missing, unsupported or corrupt files belong to the song`() {
        listOf(
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        ).forEach { code ->
            assertEquals(PlaybackFailure.TRACK, classifyPlaybackFailure(code, httpStatus = null, networkCause = false))
        }
    }

    @Test
    fun `a live stream behind its live window restarts at the live edge`() {
        assertEquals(
            PlaybackFailure.LIVE_WINDOW,
            classifyPlaybackFailure(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, httpStatus = null, networkCause = true),
        )
    }

    @Test
    fun `audio output and unexpected failures are left alone`() {
        listOf(
            PlaybackException.ERROR_CODE_UNSPECIFIED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        ).forEach { code ->
            assertEquals(PlaybackFailure.OTHER, classifyPlaybackFailure(code, httpStatus = null, networkCause = true))
        }
    }
}
