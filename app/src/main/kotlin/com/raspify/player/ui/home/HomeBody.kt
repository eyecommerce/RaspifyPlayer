package com.raspify.player.ui.home

import com.raspify.player.core.model.Album
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.ui.util.isPermissionError

/** The layout Home shows for a [HomeUiState] (see [toBody]). */
internal sealed interface HomeBody {
    /**
     * Header and sections. [sections] null = the source is not known yet (placeholders); [visible] = the sections to
     * show, in order; [downloaded] = the "Scaricati" albums; [notice] = a compact message under the header, used when
     * the server's sections failed or are empty while sections that do not need the server (radio) still show.
     */
    data class Feed(
        val source: HomeSource?,
        val sections: HomeContent.Sections?,
        val visible: List<HomeSectionKind>,
        val downloaded: List<Album>,
        val notice: HomeNotice? = null,
    ) : HomeBody

    /** First launch: on-device library without permission and no server configured. */
    data object Welcome : HomeBody

    /** On-device library without permission, while a [server] is available. */
    data class Permission(val server: ServerShortcut) : HomeBody

    /** On-device library readable but without music; [server] is offered when one is configured. */
    data class LocalEmpty(val server: ServerShortcut?) : HomeBody

    /** The server library has no albums. */
    data class ServerEmpty(val sourceName: String) : HomeBody

    /** Every carousel failed with [error]. */
    data class Error(val error: Throwable) : HomeBody
}

/** A compact message at the top of the [HomeBody.Feed], instead of a full-screen one. */
internal sealed interface HomeNotice {
    /** Every section fetched from the source failed with [error] ("Riprova" reloads). */
    data class Failed(val error: Throwable) : HomeNotice

    /** The library of [sourceName] is empty ("Aggiorna" reloads); [isLocal] for the on-device library. */
    data class Empty(val sourceName: String, val isLocal: Boolean) : HomeNotice
}

/**
 * Picks what Home shows. The full-screen error and empty-library bodies are used only when nothing that does not
 * depend on the music source would show: the "Scaricati" albums or the radio stations ("Le mie radio" play over the
 * internet even when a LAN-only server is unreachable). Otherwise the feed stays, with a [HomeNotice] on top.
 */
internal fun HomeUiState.toBody(): HomeBody {
    val visible = source?.let { visibleHomeSections(layout, it.capabilities) }.orEmpty()
    val downloadedShown = if (HomeSectionKind.DOWNLOADED in visible) downloaded else emptyList()
    val radioShown = HomeSectionKind.RADIO in visible && hasStations
    return when (val current = content) {
        HomeContent.Starting ->
            HomeBody.Feed(source = source, sections = null, visible = visible, downloaded = downloadedShown)
        HomeContent.PermissionRequired -> permissionBody()
        is HomeContent.Sections -> {
            // Judge only what is shown: sections the user hid after they were fetched do not count.
            val shown = HomeContent.Sections(current.sections.filter { it.kind in visible })
            val error = shown.firstError
            val isLocal = source?.kind == SourceKind.LOCAL
            val feed = HomeBody.Feed(source = source, sections = shown, visible = visible, downloaded = downloadedShown)
            when {
                shown.allFailed && error != null && downloadedShown.isEmpty() -> when {
                    isLocal && error.isPermissionError -> permissionBody()
                    radioShown -> feed.copy(notice = HomeNotice.Failed(error))
                    else -> HomeBody.Error(error)
                }
                shown.isEmpty && downloadedShown.isEmpty() && requestsAlbumCarousels(layout) -> when {
                    radioShown -> feed.copy(notice = HomeNotice.Empty(source?.name.orEmpty(), isLocal))
                    isLocal -> HomeBody.LocalEmpty(firstServer)
                    else -> HomeBody.ServerEmpty(source?.name.orEmpty())
                }
                else -> feed
            }
        }
    }
}

private fun HomeUiState.permissionBody(): HomeBody =
    firstServer?.let { server -> HomeBody.Permission(server) } ?: HomeBody.Welcome
