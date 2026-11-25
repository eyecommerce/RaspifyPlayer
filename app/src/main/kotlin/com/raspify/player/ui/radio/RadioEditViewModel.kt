package com.raspify.player.ui.radio

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.AppContainer
import com.raspify.player.R
import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import com.raspify.player.core.model.RadioStation
import com.raspify.player.playback.RadioCheckResult
import com.raspify.player.playback.RadioResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Loading state of [RadioEditScreen]. */
sealed interface RadioEditPhase {
    /** Reading the stored station. */
    data object Loading : RadioEditPhase

    /** The station to edit does not exist (anymore). */
    data object NotFound : RadioEditPhase

    /** The form is ready. */
    data object Ready : RadioEditPhase
}

/** Outcome of "Prova" for the address currently in the form. */
sealed interface RadioTestState {
    /** Not tested yet, or the address changed since the last test. */
    data object Idle : RadioTestState

    /** Waiting for the stream to answer. */
    data object Running : RadioTestState

    /** The last test's result. */
    data class Done(val result: RadioCheckResult) : RadioTestState
}

/**
 * Everything [RadioEditScreen] shows besides the text of the fields (see [RadioEditViewModel]).
 *
 * @property isNew adding a new station rather than editing a stored one.
 * @property phase loading state.
 * @property storedName name of the stored station (delete confirmation); empty for a new one.
 * @property showErrors show the validation errors (after the first test or save attempt).
 * @property test result of "Prova".
 * @property saving a save or a deletion is running.
 * @property notice a message (string resource) to show once in a snackbar.
 * @property finished saved or deleted: the screen should close.
 */
data class RadioEditUiState(
    val isNew: Boolean,
    val phase: RadioEditPhase = RadioEditPhase.Loading,
    val storedName: String = "",
    val showErrors: Boolean = false,
    val test: RadioTestState = RadioTestState.Idle,
    val saving: Boolean = false,
    @param:StringRes val notice: Int? = null,
    val finished: Boolean = false,
)

/**
 * State holder of [RadioEditScreen]: loads the custom station to edit, validates the form ([RadioEditValidation]),
 * tests the address ("Prova": [RadioResolver.check] resolves playlists and opens the stream briefly, on IO) and saves
 * or deletes through `SettingsRepository.upsertCustomRadio` / `removeCustomRadio`.
 *
 * The field texts are Compose state, so typing updates them synchronously; everything else is in [state].
 *
 * @param container the app container (settings and the shared OkHttp client).
 * @param stationId the custom station to edit, or null for a new one.
 */
class RadioEditViewModel(
    private val container: AppContainer,
    private val stationId: String?,
) : ViewModel() {

    /** "Nome". */
    var name by mutableStateOf("")
        private set

    /** "Indirizzo dello stream", as typed. */
    var url by mutableStateOf("")
        private set

    private val mutableState = MutableStateFlow(RadioEditUiState(isNew = stationId == null))

    /** Screen state. */
    val state: StateFlow<RadioEditUiState> = mutableState.asStateFlow()

    /** The stored station (null for a new one), kept to preserve the fields the form does not show. */
    private var stored: RadioStation? = null

    private val resolver by lazy { RadioResolver(container.okHttp) }
    private var testJob: Job? = null

    /** Current validation errors of the form. */
    val errors: RadioFormErrors get() = RadioEditValidation.validate(name, url)

    init {
        if (stationId == null) {
            mutableState.update { it.copy(phase = RadioEditPhase.Ready) }
        } else {
            viewModelScope.launch {
                val station = try {
                    container.settings.current().customRadios.firstOrNull { it.id == stationId }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read the custom stations", e)
                    null
                }
                if (station == null) {
                    mutableState.update { it.copy(phase = RadioEditPhase.NotFound) }
                } else {
                    stored = station
                    name = station.name
                    url = station.streamUrl
                    mutableState.update { it.copy(phase = RadioEditPhase.Ready, storedName = station.name) }
                }
            }
        }
    }

    /** The name field changed. */
    fun onNameChange(value: String) {
        name = value
    }

    /** The address field changed: an earlier test no longer applies. */
    fun onUrlChange(value: String) {
        if (value == url) return
        url = value
        testJob?.cancel()
        mutableState.update { it.copy(test = RadioTestState.Idle) }
    }

    /** "Prova": checks the address in the form (only the address needs to be valid). */
    fun test() {
        if (RadioEditValidation.urlError(url) != null) {
            mutableState.update { it.copy(showErrors = true) }
            return
        }
        val address = url.trim()
        testJob?.cancel()
        mutableState.update { it.copy(test = RadioTestState.Running) }
        testJob = viewModelScope.launch {
            val result = resolver.check(address)
            // The address may have changed while testing: then the result is for an old value.
            if (url.trim() == address) mutableState.update { it.copy(test = RadioTestState.Done(result)) }
        }
    }

    /** "Salva": validates, stores the station and closes the screen. */
    fun save() {
        val current = mutableState.value
        if (current.saving || current.phase != RadioEditPhase.Ready) return
        if (!errors.isValid) {
            mutableState.update { it.copy(showErrors = true) }
            return
        }
        val station = RadioStation(
            id = stored?.id ?: stationId ?: container.settings.newCustomRadioId(),
            sourceId = CUSTOM_RADIO_SOURCE_ID,
            name = name.trim(),
            streamUrl = url.trim(),
            homePageUrl = stored?.homePageUrl,
        )
        mutableState.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                container.settings.upsertCustomRadio(station)
                mutableState.update { it.copy(saving = false, finished = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not save the station", e)
                mutableState.update { it.copy(saving = false, notice = R.string.radio_edit_save_failed) }
            }
        }
    }

    /** Deletes the stored station and closes the screen. */
    fun delete() {
        val id = stored?.id ?: return
        if (mutableState.value.saving) return
        mutableState.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                container.settings.removeCustomRadio(id)
                mutableState.update { it.copy(saving = false, finished = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not delete the station", e)
                mutableState.update { it.copy(saving = false, notice = R.string.radio_edit_delete_failed) }
            }
        }
    }

    /** The snackbar for [RadioEditUiState.notice] was shown. */
    fun noticeShown() {
        mutableState.update { it.copy(notice = null) }
    }

    private companion object {
        const val TAG = "RadioEdit"
    }
}
