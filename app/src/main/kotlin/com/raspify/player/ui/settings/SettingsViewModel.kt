package com.raspify.player.ui.settings

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.AppContainer
import com.raspify.player.R
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.prefs.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What [SettingsScreen] shows. */
sealed interface SettingsUiState {
    /** The stored settings are being read for the first time. */
    data object Loading : SettingsUiState

    /** The stored settings could not be read. */
    data class Error(val error: Throwable) : SettingsUiState

    /**
     * The current settings.
     *
     * @property settings everything the user configured.
     * @property localSourceName display name of the on-device library ("Questo dispositivo").
     */
    data class Content(
        val settings: AppSettings,
        val localSourceName: String,
    ) : SettingsUiState {
        /**
         * The source shown as active: the stored one, or the on-device library when the stored id does
         * not match any configured server (the same fallback as `SourceManager.active`).
         */
        val activeSourceId: String
            get() {
                val stored = settings.activeSourceId
                return if (stored == LOCAL_SOURCE_ID || settings.servers.any { it.id == stored }) stored else LOCAL_SOURCE_ID
            }
    }
}

/**
 * State holder of [SettingsScreen]: exposes the stored [AppSettings] and writes every change through
 * [SettingsRepository].
 *
 * Writes run in the app scope, so a change survives the user leaving the screen right after making it.
 * A failed write never crashes: it is reported through [notice].
 *
 * @param container the app container (settings repository, sources and app scope).
 */
class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow<SettingsUiState>(SettingsUiState.Loading)

    /** The settings to show; follows every change, including those made elsewhere (e.g. the source switcher). */
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private val _notice = MutableStateFlow<Int?>(null)

    /** A message (string resource) to show once in a snackbar, then acknowledge with [noticeShown]. */
    val notice: StateFlow<Int?> = _notice.asStateFlow()

    private var loadJob: Job? = null

    init {
        load()
    }

    /** Reads the settings again after an [SettingsUiState.Error]. */
    fun retry() {
        load()
    }

    /** Makes [sourceId] the source browsed by the app and Android Auto. */
    fun selectSource(sourceId: String) {
        val current = _state.value as? SettingsUiState.Content
        if (current?.activeSourceId == sourceId) return
        persist { it.setActiveSource(sourceId) }
    }

    /** Dark, light, or follow the system. */
    fun setThemeMode(mode: ThemeMode) {
        persist { it.setThemeMode(mode) }
    }

    /** Material You wallpaper colors instead of the brand palette (Android 12+). */
    fun setDynamicColor(enabled: Boolean) {
        persist { it.setDynamicColor(enabled) }
    }

    /** Tint Now Playing and detail pages with colors taken from the artwork. */
    fun setArtworkTheming(enabled: Boolean) {
        persist { it.setArtworkTheming(enabled) }
    }

    /** Streaming quality used on unmetered networks (Wi-Fi). */
    fun setWifiQuality(quality: StreamQuality) {
        persist { it.setWifiQuality(quality) }
    }

    /** Streaming quality used on metered networks (mobile data). */
    fun setMobileQuality(quality: StreamQuality) {
        persist { it.setMobileQuality(quality) }
    }

    /** Report played songs to the server. */
    fun setScrobbling(enabled: Boolean) {
        persist { it.setScrobbling(enabled) }
    }

    /**
     * Saves any change through [SettingsRepository] (the settings sections use it as their [SettingsUpdate]): runs
     * [write] in the app scope and reports a failure through [notice].
     */
    fun update(write: suspend (SettingsRepository) -> Unit) {
        persist(write)
    }

    /** Acknowledges the current [notice] once it has been shown. */
    fun noticeShown() {
        _notice.value = null
    }

    private fun load() {
        loadJob?.cancel()
        _state.value = SettingsUiState.Loading
        loadJob = viewModelScope.launch {
            container.settings.flow
                .map<AppSettings, SettingsUiState> { settings ->
                    SettingsUiState.Content(settings = settings, localSourceName = container.sources.local.name)
                }
                .catch { error ->
                    Log.w(TAG, "Unable to read the settings", error)
                    emit(SettingsUiState.Error(error))
                }
                .collect { _state.value = it }
        }
    }

    /** Runs a settings write in the app scope; a failure is reported through [notice] instead of crashing. */
    private fun persist(write: suspend (SettingsRepository) -> Unit) {
        container.appScope.launch {
            try {
                write(container.settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Unable to save a setting", e)
                showNotice(R.string.settings_error_save)
            }
        }
    }

    private fun showNotice(@StringRes message: Int) {
        _notice.value = message
    }

    private companion object {
        const val TAG = "SettingsViewModel"
    }
}
