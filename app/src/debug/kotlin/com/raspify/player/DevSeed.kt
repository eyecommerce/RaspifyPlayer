package com.raspify.player

import android.content.Context
import android.util.Log
import com.raspify.player.data.prefs.ServerConfig
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * DEBUG BUILDS ONLY (the release source set has a no-op twin).
 *
 * On the very first launch, adds the public Navidrome demo server (https://demo.navidrome.org, demo/demo)
 * and makes it the active source, so a freshly installed test build has music without typing anything.
 * It runs once per install: if you delete the demo server it will not come back (until you reinstall).
 */
internal object DevSeed {
    private const val TAG = "DevSeed"
    private const val PREFS = "dev_seed"
    private const val KEY_DONE = "demo_server_seeded"
    private const val DEMO_URL = "https://demo.navidrome.org"

    fun apply(container: AppContainer) {
        container.appScope.launch {
            val prefs = container.app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_DONE, false)) return@launch
            val settings = container.settings
            try {
                val current = settings.current()
                if (current.servers.none { it.url.trimEnd('/') == DEMO_URL }) {
                    val demo = ServerConfig(
                        id = settings.newServerId(),
                        name = "Navidrome Demo",
                        url = DEMO_URL,
                        username = "demo",
                        password = "demo",
                        salt = settings.newSalt(),
                    )
                    settings.upsertServer(demo)
                    if (current.servers.isEmpty()) settings.setActiveSource(demo.id)
                }
            } catch (e: IOException) {
                // The settings cannot be written right now (appScope has no handler: this must not crash the app).
                // Not marked as done, so the next launch tries again.
                Log.w(TAG, "Could not add the demo server", e)
                return@launch
            }
            prefs.edit().putBoolean(KEY_DONE, true).apply()
        }
    }
}
