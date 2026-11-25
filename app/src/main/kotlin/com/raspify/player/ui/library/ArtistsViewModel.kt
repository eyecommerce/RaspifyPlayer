package com.raspify.player.ui.library

import com.raspify.player.AppContainer
import com.raspify.player.core.model.Artist
import com.raspify.player.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator
import java.text.Normalizer

/**
 * ViewModel of the Artists tab: every artist of the active source, sorted by name and grouped by initial
 * for the sticky letter headers. Reloads when the active source changes.
 *
 * @param container the app dependencies.
 */
internal class ArtistsViewModel(container: AppContainer) :
    LibraryListViewModel<ArtistIndex>(container.sources, fetch = { source -> loadArtistIndex(source) })

/**
 * Artists grouped by initial.
 *
 * @property sections the non-empty groups: A to Z, then "#" (names starting with a digit, a symbol or a
 *   non-Latin letter), so the list opens on named artists rather than on numbers and symbols.
 * @property count total number of artists.
 */
internal data class ArtistIndex(val sections: List<ArtistSection>, val count: Int)

/**
 * The artists listed under one letter header.
 *
 * @property letter 'A'..'Z', or [OTHER_SECTION].
 * @property artists the artists, sorted by name.
 */
internal data class ArtistSection(val letter: Char, val artists: List<Artist>)

/** Header of the names that do not start with a Latin letter. */
internal const val OTHER_SECTION = '#'

private suspend fun loadArtistIndex(source: MusicSource): ArtistIndex {
    val artists = source.getArtists()
    return withContext(Dispatchers.Default) { buildArtistIndex(artists) }
}

/**
 * Sorts [artists] by name, ignoring case and accents, and groups them by initial. Our own sort (rather than
 * the server's, which may skip articles such as "The") guarantees that every letter appears exactly once.
 * Artists with a duplicated id are dropped, as list keys must be unique.
 */
internal fun buildArtistIndex(artists: List<Artist>): ArtistIndex {
    val collator = Collator.getInstance().apply { strength = Collator.PRIMARY }
    val sorted = artists
        .distinctBy { it.id }
        .map { artist -> artist to collator.getCollationKey(artist.name) }
        .sortedBy { (_, key) -> key }
        .map { (artist, _) -> artist }
    val sections = sorted
        .groupBy { sectionLetter(it.name) }
        .map { (letter, group) -> ArtistSection(letter, group) }
        .sortedWith(compareBy<ArtistSection> { it.letter == OTHER_SECTION }.thenBy { it.letter })
    return ArtistIndex(sections = sections, count = sorted.size)
}

/** 'A'..'Z' for names starting with a (possibly accented) Latin letter, [OTHER_SECTION] otherwise. */
private fun sectionLetter(name: String): Char {
    val first = name.trimStart().firstOrNull() ?: return OTHER_SECTION
    // Canonical decomposition splits "É" into "E" plus a combining accent.
    val base = Normalizer.normalize(first.toString(), Normalizer.Form.NFD).first().uppercaseChar()
    return if (base in 'A'..'Z') base else OTHER_SECTION
}
