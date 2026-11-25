package com.raspify.player.data.downloads

import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * Emits once each time this serving flag goes from true to false: the source was answering from the downloads and
 * now reaches its server again. The first value alone never emits, and neither does a false → true change (that one
 * is caused by a load already in progress, which shows the offline answer by itself).
 */
fun Flow<Boolean>.backOnlineEdges(): Flow<Unit> = flow {
    // Per collection: every collector tracks its own previous value.
    var previous: Boolean? = null
    this@backOnlineEdges.collect { serving ->
        val was = previous
        previous = serving
        if (was == true && !serving) emit(Unit)
    }
}

/**
 * The active source each time its offline wrapper ([OfflineAwareSource.servingFromDownloads]) stops serving from the
 * downloads: what the phone screens loaded while offline is only the downloaded subset and must be loaded again.
 *
 * It follows the passive serving flag only (no pings of its own): the banner's collector of
 * [OfflineAwareSource.offlineState] drives the reconnection checks while the app is visible. A source without a
 * wrapper (the on-device library) never emits. Each collection starts with fresh edge tracking.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun SourceManager.backOnline(): Flow<MusicSource> = active.flatMapLatest { source ->
    val serving = (source as? OfflineAwareSource)?.servingFromDownloads ?: return@flatMapLatest emptyFlow()
    serving.backOnlineEdges().map { source }
}
