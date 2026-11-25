package com.raspify.player.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.session.SessionCommand

/**
 * The phone UI's "play this" for things the session expands itself: an action ("Mix casuale", "Preferiti"), an artist,
 * a voice search. [PlayerConnection] sends one custom command, and [PlaybackService] replaces the queue and starts
 * playing only once the request resolved; otherwise it answers with the Italian reason ("Nessun brano tra i
 * preferiti", "Server non raggiungibile") and the current queue is left alone.
 *
 * (Sending the request as a plain set-media-items followed by prepare and play would play the old queue when the
 * request fails: Media3 still runs the queued prepare and play.)
 *
 * Only the app itself may send it; other controllers keep using the standard set-media-items requests.
 */
internal object PlayRequests {
    const val ACTION = "com.raspify.player.PLAY_REQUEST"

    val COMMAND = SessionCommand(ACTION, Bundle.EMPTY)

    private const val ARG_MEDIA_ID = "mediaId"
    private const val ARG_QUERY = "query"
    private const val ARG_HINTS = "hints"

    /** Arguments to play a media id the session expands (see MediaIds). */
    fun mediaId(mediaId: String): Bundle = Bundle().apply { putString(ARG_MEDIA_ID, mediaId) }

    /** Arguments for a voice search; [hints] are the Assistant's `MediaStore.EXTRA_MEDIA_*` extras. */
    fun search(query: String, hints: Bundle?): Bundle = Bundle().apply {
        putString(ARG_QUERY, query)
        if (hints != null) putBundle(ARG_HINTS, hints)
    }

    /** The single request item [MediaResolver] expands, or null when [args] carry no request. */
    fun requestItem(args: Bundle): MediaItem? {
        args.getString(ARG_MEDIA_ID)?.takeIf { it.isNotEmpty() }?.let { mediaId ->
            return MediaItem.Builder().setMediaId(mediaId).build()
        }
        val query = args.getString(ARG_QUERY) ?: return null
        val metadata = MediaItem.RequestMetadata.Builder()
            .setSearchQuery(query)
            .setExtras(args.getBundle(ARG_HINTS))
            .build()
        return MediaItem.Builder().setRequestMetadata(metadata).build()
    }
}
