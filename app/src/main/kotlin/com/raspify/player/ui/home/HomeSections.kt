package com.raspify.player.ui.home

import com.raspify.player.core.model.AlbumListType
import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.data.prefs.HomeSectionSetting

/*
 * Which Home sections are shown, in which order (pure functions, unit tested): the user's order and switches
 * (`AppSettings.homeSections`) filtered by what the active source can provide.
 */

/**
 * What the active source can show on Home.
 *
 * @property albumListTypes the album orders the source supports (one carousel each).
 * @property playlists the source has playlists.
 * @property downloads the source can download songs (servers only; the on-device library never downloads).
 */
internal data class HomeCapabilities(
    val albumListTypes: Set<AlbumListType>,
    val playlists: Boolean,
    val downloads: Boolean,
)

/** The album list behind an album carousel section; null for the other sections. */
internal fun HomeSectionKind.albumListType(): AlbumListType? = when (this) {
    HomeSectionKind.NEWEST -> AlbumListType.NEWEST
    HomeSectionKind.RECENT -> AlbumListType.RECENT
    HomeSectionKind.FREQUENT -> AlbumListType.FREQUENT
    HomeSectionKind.RANDOM -> AlbumListType.RANDOM
    HomeSectionKind.STARRED -> AlbumListType.STARRED
    else -> null
}

/** True for the sections Home fetches from the source (album carousels and playlists). */
internal val HomeSectionKind.isLoadedFromSource: Boolean
    get() = albumListType() != null || this == HomeSectionKind.PLAYLISTS

/**
 * True when the source can provide [kind]. Quick actions and radio are always possible (radio shows nothing without
 * stations); a kind added to the enum later and not known here is never shown.
 */
internal fun isHomeSectionSupported(kind: HomeSectionKind, capabilities: HomeCapabilities): Boolean = when (kind) {
    HomeSectionKind.QUICK_ACTIONS, HomeSectionKind.RADIO -> true
    HomeSectionKind.DOWNLOADED -> capabilities.downloads
    HomeSectionKind.PLAYLISTS -> capabilities.playlists
    else -> kind.albumListType()?.let { it in capabilities.albumListTypes } ?: false
}

/**
 * The sections to show, in display order: the entries of [layout] that are enabled (the first entry of a kind rules,
 * as in the repository) and that the source can provide.
 */
internal fun visibleHomeSections(
    layout: List<HomeSectionSetting>,
    capabilities: HomeCapabilities,
): List<HomeSectionKind> = layout.asSequence()
    .distinctBy { it.section }
    .filter { it.enabled }
    .map { it.section }
    .filter { isHomeSectionSupported(it, capabilities) }
    .toList()

/** The visible sections Home has to fetch from the source, in display order. */
internal fun sourceHomeSections(
    layout: List<HomeSectionSetting>,
    capabilities: HomeCapabilities,
): List<HomeSectionKind> = visibleHomeSections(layout, capabilities).filter { it.isLoadedFromSource }

/**
 * True when [layout] enables at least one album carousel. Only then can Home conclude that the library is empty
 * when nothing arrived (with every album carousel switched off, an empty feed is the user's choice).
 */
internal fun requestsAlbumCarousels(layout: List<HomeSectionSetting>): Boolean =
    layout.any { it.enabled && it.section.albumListType() != null }
