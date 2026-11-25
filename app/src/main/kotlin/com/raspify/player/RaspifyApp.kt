package com.raspify.player

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import kotlinx.coroutines.Dispatchers

class RaspifyApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Debug builds: pre-configures the public Navidrome demo server on first launch. No-op in release.
        DevSeed.apply(container)
    }

    /**
     * Artwork is served by ArtworkProvider (content:// URIs), which keeps its own disk cache.
     *
     * Coil fetches on its own bounded view of [Dispatchers.IO], not on the shared pool: a cover that is not cached yet
     * blocks its fetch thread inside the provider until the server answers (up to 20 s), while the download runs on
     * Dispatchers.IO. With Coil's default (Dispatchers.IO itself, no limit), flinging a long list of uncached covers
     * could take every IO thread and stall the downloads, Subsonic browsing, MediaStore queries and settings writes.
     * The view is elastic, so its threads never count against the shared pool.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .crossfade(true)
            .fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(COVER_FETCH_PARALLELISM))
            .build()

    private companion object {
        /** Covers fetched at once: about one screen of them; also caps concurrent cover downloads per server. */
        const val COVER_FETCH_PARALLELISM = 12
    }
}
