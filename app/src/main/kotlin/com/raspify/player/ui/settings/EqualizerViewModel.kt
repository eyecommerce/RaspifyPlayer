package com.raspify.player.ui.settings

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.AppContainer
import com.raspify.player.R
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.playback.audio.EqualizerInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Equalizer screen knows about the device's equalizer. */
sealed interface EqualizerDeviceState {
    /** The band layout is being read. */
    data object Loading : EqualizerDeviceState

    /** The device offers no usable equalizer (or another app holds it). */
    data object Unavailable : EqualizerDeviceState

    /** The device's layout: bands, level range, presets and bass boost support. */
    data class Ready(val info: EqualizerInfo) : EqualizerDeviceState
}

/**
 * State and actions of the Equalizer screen (`Routes.EQUALIZER`).
 *
 * The device's band layout comes from [EqualizerInfo.query], which creates a temporary equalizer: it always runs on a
 * background dispatcher and any failure reads as [EqualizerDeviceState.Unavailable]. The settings come from
 * `container.settings.flow`; writes run in the app scope (they survive leaving the screen) and a failure is reported
 * through [notice] instead of crashing. The playback service applies every saved change live.
 */
class EqualizerViewModel(private val container: AppContainer) : ViewModel() {

    private val _device = MutableStateFlow<EqualizerDeviceState>(EqualizerDeviceState.Loading)

    /** The device's equalizer layout. */
    val device: StateFlow<EqualizerDeviceState> = _device.asStateFlow()

    private val _settings = MutableStateFlow<AppSettings?>(null)

    /** The current settings; null until the first value is read. */
    val settings: StateFlow<AppSettings?> = _settings.asStateFlow()

    private val _notice = MutableStateFlow<Int?>(null)

    /** A message (string resource) to show once in a snackbar, then acknowledge with [noticeShown]. */
    val notice: StateFlow<Int?> = _notice.asStateFlow()

    private var queryJob: Job? = null

    init {
        viewModelScope.launch {
            container.settings.flow
                .catch { error -> Log.w(TAG, "Unable to read the settings", error) }
                .collect { _settings.value = it }
        }
        queryDevice()
    }

    /** Reads the device's equalizer layout again (the "Riprova" button of the unavailable state). */
    fun retry() {
        queryDevice()
    }

    /**
     * Saves a change through [SettingsRepository] in the app scope, e.g. `update { it.setEqPreset(2) }`; a failure
     * is reported through [notice]. [onSavedNotice], when given, is shown once the write succeeded.
     */
    fun update(@StringRes onSavedNotice: Int? = null, write: suspend (SettingsRepository) -> Unit) {
        container.appScope.launch {
            try {
                write(container.settings)
                if (onSavedNotice != null) _notice.value = onSavedNotice
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Unable to save an equalizer setting", e)
                _notice.value = R.string.settings_error_save
            }
        }
    }

    /** Acknowledges the current [notice] once it has been shown. */
    fun noticeShown() {
        _notice.value = null
    }

    private fun queryDevice() {
        if (queryJob?.isActive == true) return
        _device.value = EqualizerDeviceState.Loading
        queryJob = viewModelScope.launch {
            val info = try {
                // query() is documented as main-safe; the explicit dispatcher keeps the temporary audio effect off the
                // main thread whatever its implementation does.
                withContext(Dispatchers.IO) { EqualizerInfo.query(container.app) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read the equalizer layout", e)
                EqualizerInfo.UNAVAILABLE
            }
            _device.value = if (info.isAvailable) EqualizerDeviceState.Ready(info) else EqualizerDeviceState.Unavailable
        }
    }

    private companion object {
        const val TAG = "EqualizerViewModel"
    }
}
