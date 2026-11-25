package com.raspify.player.core

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The single media-id scheme shared by the phone UI, the player queue and the Android Auto browse tree.
 *
 * Every id is a '/'-separated list of URL-encoded segments, so source/item ids may contain any character.
 *
 *  - `root`                                  browse root
 *  - `node/<seg>/<seg>...`                   browse-only node (tabs, sections), see [MediaRef.Node]
 *  - `song/<src>/<songId>`                   a playable song (this is what the player queue holds)
 *  - `song/<src>/<songId>/<ctxType>/<ctxId>` a song shown inside a container; playing it from a single-item
 *                                            request (Android Auto) queues the whole container from that song
 *  - `album/<src>/<id>`, `artist/<src>/<id>`, `playlist/<src>/<id>`   browsable containers
 *  - `action/<src>/<name>[/<arg>]`           playable pseudo-item (e.g. shuffle all), see [Actions]
 *  - `radio/<src>/<stationId>`               a playable internet radio station ([MediaRef.RadioRef]); `<src>` is a
 *                                            server id or [com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID]
 */
object MediaIds {
    const val ROOT = "root"

    /** Top-level tab node names (Android Auto shows up to 4 root children as tabs). */
    object Tabs {
        const val HOME = "home"
        const val ALBUMS = "albums"
        const val ARTISTS = "artists"
        const val PLAYLISTS = "playlists"
    }

    /**
     * First segment of `node/...` ids whose children come from a provider instead of `LibraryTree` itself (the
     * Android Auto Home groups). `LibraryTree` hands every id of a namespace, whatever follows, to its
     * provider: `node/downloads/<src>[/...]` to `DownloadsNodes`, `node/radio/<src>[/...]` to `RadioNodes`.
     */
    object Nodes {
        /** "Scaricati": the downloaded albums of a source. */
        const val DOWNLOADS = "downloads"

        /** "Radio": the playable stations of the active source plus the user's own. */
        const val RADIO = "radio"
    }

    /** Names for [MediaRef.Action]. */
    object Actions {
        /** Shuffle random songs from the source. */
        const val SHUFFLE_ALL = "shuffle_all"
        /** Play starred songs. */
        const val PLAY_STARRED = "play_starred"
        /** Shuffle a container; arg = "<ctxType>:<id>" encoded via [contextArg]. */
        const val SHUFFLE_CONTEXT = "shuffle_context"
        /** Play a container from the start; arg as above. */
        const val PLAY_CONTEXT = "play_context"
    }

    fun node(vararg path: String): String = (listOf("node") + path.map(::enc)).joinToString("/")

    fun song(sourceId: String, songId: String, context: PlayContext? = null): String {
        val base = "song/${enc(sourceId)}/${enc(songId)}"
        return if (context == null) base else "$base/${enc(context.type.name)}/${enc(context.id)}"
    }

    fun album(sourceId: String, albumId: String): String = "album/${enc(sourceId)}/${enc(albumId)}"

    fun artist(sourceId: String, artistId: String): String = "artist/${enc(sourceId)}/${enc(artistId)}"

    fun playlist(sourceId: String, playlistId: String): String = "playlist/${enc(sourceId)}/${enc(playlistId)}"

    fun action(sourceId: String, name: String, arg: String? = null): String {
        val base = "action/${enc(sourceId)}/${enc(name)}"
        return if (arg == null) base else "$base/${enc(arg)}"
    }

    /** A playable internet radio station, see [MediaRef.RadioRef]. */
    fun radio(sourceId: String, stationId: String): String = "radio/${enc(sourceId)}/${enc(stationId)}"

    /**
     * The cache and download key of a remote song: `"<sourceId>/<songId>"`, raw (not encoded). It does not depend on
     * the stream quality, so the stream cache, the download cache and the download index all find a song by it.
     * Set as `MediaItem.LocalConfiguration.customCacheKey` (it becomes `DataSpec.key`) for remote songs only, and
     * used as the `DownloadRequest` id. Never parse it back: the download carries the song's ids in its data.
     */
    fun cacheKey(sourceId: String, songId: String): String = "$sourceId/$songId"

    fun contextArg(context: PlayContext): String = "${context.type.name}:${context.id}"

    fun parseContextArg(arg: String): PlayContext? {
        val i = arg.indexOf(':')
        if (i <= 0) return null
        val type = runCatching { ContextType.valueOf(arg.substring(0, i)) }.getOrNull() ?: return null
        return PlayContext(type, arg.substring(i + 1))
    }

    fun parse(mediaId: String?): MediaRef? {
        if (mediaId.isNullOrEmpty()) return null
        if (mediaId == ROOT) return MediaRef.Root
        val parts = mediaId.split('/').map(::dec)
        return when (parts.firstOrNull()) {
            "node" -> MediaRef.Node(parts.drop(1))
            "song" -> when (parts.size) {
                3 -> MediaRef.SongRef(parts[1], parts[2])
                5 -> {
                    val type = runCatching { ContextType.valueOf(parts[3]) }.getOrNull()
                    MediaRef.SongRef(parts[1], parts[2], type?.let { PlayContext(it, parts[4]) })
                }
                else -> null
            }
            "album" -> if (parts.size == 3) MediaRef.AlbumRef(parts[1], parts[2]) else null
            "artist" -> if (parts.size == 3) MediaRef.ArtistRef(parts[1], parts[2]) else null
            "playlist" -> if (parts.size == 3) MediaRef.PlaylistRef(parts[1], parts[2]) else null
            "action" -> when (parts.size) {
                3 -> MediaRef.Action(parts[1], parts[2], null)
                4 -> MediaRef.Action(parts[1], parts[2], parts[3])
                else -> null
            }
            "radio" -> if (parts.size == 3 && parts[1].isNotEmpty() && parts[2].isNotEmpty()) {
                MediaRef.RadioRef(parts[1], parts[2])
            } else {
                null
            }
            else -> null
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun dec(s: String): String = URLDecoder.decode(s, "UTF-8")
}

enum class ContextType { ALBUM, PLAYLIST, ARTIST, STARRED, RANDOM, SEARCH }

data class PlayContext(val type: ContextType, val id: String)

sealed interface MediaRef {
    data object Root : MediaRef

    data class Node(val path: List<String>) : MediaRef

    data class SongRef(val sourceId: String, val songId: String, val context: PlayContext? = null) : MediaRef

    data class AlbumRef(val sourceId: String, val albumId: String) : MediaRef

    data class ArtistRef(val sourceId: String, val artistId: String) : MediaRef

    data class PlaylistRef(val sourceId: String, val playlistId: String) : MediaRef

    data class Action(val sourceId: String, val name: String, val arg: String?) : MediaRef

    /**
     * An internet radio station. Playing one alone (a single-item request) queues every station of its list starting
     * from it, so next/previous change station. [sourceId] is a server id or `CUSTOM_RADIO_SOURCE_ID`.
     */
    data class RadioRef(val sourceId: String, val stationId: String) : MediaRef
}
