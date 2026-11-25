package com.raspify.player

/**
 * App-wide one-shot events, sent through [AppContainer.emitAppEvent] from any thread (the playback service, a
 * receiver, the UI) and collected by [AppContainer.appEvents]. Events are not replayed: one sent while nobody
 * collects is lost, so use them only for things that matter to whoever is around right now.
 */
sealed interface AppEvent {
    /**
     * The app is closing ("Esci", Android Auto disconnected, swiped away while no car is connected): every open
     * activity should finish. `MainActivity` collects it for as long as it exists, even while stopped.
     */
    data object FinishUi : AppEvent
}
