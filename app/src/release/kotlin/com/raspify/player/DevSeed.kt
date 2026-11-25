package com.raspify.player

/** Release builds: no pre-configured servers (see the debug source set for the test seed). */
internal object DevSeed {
    @Suppress("UNUSED_PARAMETER")
    fun apply(container: AppContainer) = Unit
}
