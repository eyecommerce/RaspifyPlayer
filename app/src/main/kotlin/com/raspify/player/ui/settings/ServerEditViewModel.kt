package com.raspify.player.ui.settings

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raspify.player.AppContainer
import com.raspify.player.R
import com.raspify.player.data.prefs.ServerConfig
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.source.SourceException
import com.raspify.player.data.source.subsonic.SubsonicSource
import com.raspify.player.data.source.subsonic.defaultSchemeFor
import com.raspify.player.data.source.subsonic.findHttpsRedirect
import com.raspify.player.data.source.subsonic.isLocalServerHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.UnknownHostException

/** Loading state of [ServerEditScreen]. */
sealed interface ServerEditPhase {
    /** Reading the stored server. */
    data object Loading : ServerEditPhase

    /** The settings could not be read. */
    data class LoadFailed(val error: Throwable) : ServerEditPhase

    /** The server to edit does not exist (anymore). */
    data object NotFound : ServerEditPhase

    /** The form is ready. */
    data object Ready : ServerEditPhase
}

/** Outcome of "Prova connessione" for the values currently in the form. */
sealed interface ConnectionTest {
    /** Not tested yet, or the address/credentials changed since the last test. */
    data object Idle : ConnectionTest

    /** Waiting for the server to answer. */
    data object Running : ConnectionTest

    /** The server answered the ping and accepted the credentials. */
    data object Success : ConnectionTest

    /** The ping failed; [error] carries the reason (a `SourceException` with an Italian message). */
    data class Failed(val error: Throwable) : ConnectionTest
}

/**
 * Everything [ServerEditScreen] shows besides the text of the form fields (see [ServerEditViewModel]).
 *
 * @property isNew adding a new server rather than editing a stored one.
 * @property phase loading state of the screen.
 * @property storedName name of the stored server (for the delete confirmation); empty for a new server.
 * @property isFirstServer no server is configured yet: saving makes this one the active source.
 * @property isActive the stored server is already the active source.
 * @property showErrors show the validation errors (after the first test or save attempt).
 * @property test result of the connection test for the current values.
 * @property saving a save (with its automatic connection test) or a deletion is in progress.
 * @property confirmUnreachable ask whether to save even though the server could not be reached.
 * @property notice a message (string resource) to show once in a snackbar.
 * @property finished the server was saved or deleted: the screen should close.
 */
data class ServerEditUiState(
    val isNew: Boolean,
    val phase: ServerEditPhase = ServerEditPhase.Loading,
    val storedName: String = "",
    val isFirstServer: Boolean = false,
    val isActive: Boolean = false,
    val showErrors: Boolean = false,
    val test: ConnectionTest = ConnectionTest.Idle,
    val saving: Boolean = false,
    val confirmUnreachable: Boolean = false,
    @param:StringRes val notice: Int? = null,
    val finished: Boolean = false,
)

/**
 * Validation errors of the server form, as string resources; null fields are valid.
 */
data class ServerFormErrors(
    @param:StringRes val name: Int? = null,
    @param:StringRes val url: Int? = null,
    @param:StringRes val username: Int? = null,
    @param:StringRes val password: Int? = null,
) {
    /** True when every field is valid. */
    val isValid: Boolean
        get() = name == null && url == null && username == null && password == null
}

/**
 * State holder of [ServerEditScreen]: loads the server to edit, validates the form, tests the connection
 * with a temporary [SubsonicSource] and saves through the settings repository.
 *
 * The text of the form fields is Compose state (not a `StateFlow`) so typing updates the fields
 * synchronously, as recommended for text fields; everything else is in [state].
 *
 * Saving first checks the connection when it has not been tested yet: on success the server is saved
 * right away, otherwise the user is asked whether to save it anyway ([ServerEditUiState.confirmUnreachable]).
 *
 * @param container the app container (settings repository and shared OkHttp client).
 * @param serverId id of the server to edit, or null to add a new one.
 */
class ServerEditViewModel(
    private val container: AppContainer,
    private val serverId: String?,
) : ViewModel() {

    /** "Nome": how the server is listed in the app. */
    var name by mutableStateOf("")
        private set

    /**
     * "Indirizzo server" as typed; normalized when saved (see [normalizeServerUrl]). A connection test replaces it with
     * the https address when the server redirects plain http there.
     */
    var url by mutableStateOf("")
        private set

    /** "Utente". */
    var username by mutableStateOf("")
        private set

    /** "Password", kept exactly as typed. */
    var password by mutableStateOf("")
        private set

    /** Send the password instead of a token (very old servers, LDAP backends). */
    var legacyAuth by mutableStateOf(false)
        private set

    /** "Usa come sorgente attiva" ticked. */
    var makeActive by mutableStateOf(false)
        private set

    private val _state = MutableStateFlow(ServerEditUiState(isNew = serverId == null))

    /** Loading, connection test and save state of the screen. */
    val state: StateFlow<ServerEditUiState> = _state.asStateFlow()

    /** The stored server being edited; null for a new server (or before loading). */
    private var stored: ServerConfig? = null

    // A new server keeps the same id and salt between a connection test and the save.
    private val newServerId: String by lazy { container.settings.newServerId() }
    private val newSalt: String by lazy { container.settings.newSalt() }

    private var loadJob: Job? = null
    private var testJob: Job? = null
    private var saveJob: Job? = null

    init {
        load()
    }

    /** Validation errors of the current values (always computed; show them only when [ServerEditUiState.showErrors]). */
    val errors: ServerFormErrors
        get() = validateServerForm(name = name, url = url, username = username, password = password)

    /** The address that will be stored for the current [url], or null when it is not valid. */
    val normalizedUrl: String?
        get() = normalizeServerUrl(url)

    /**
     * True when the current address reaches a host outside the local network over plain http: every request would
     * carry the credentials unencrypted across the Internet, so the form warns about it.
     */
    val isCleartextToPublicHost: Boolean
        get() = normalizedUrl?.let(::isPlainHttpToPublicHost) == true

    /** Updates [name]. */
    fun onNameChange(value: String) {
        name = value
    }

    /** Updates [url]; a previous connection test no longer applies. */
    fun onUrlChange(value: String) {
        url = value
        connectionSettingsChanged()
    }

    /** Updates [username]; a previous connection test no longer applies. */
    fun onUsernameChange(value: String) {
        username = value
        connectionSettingsChanged()
    }

    /** Updates [password]; a previous connection test no longer applies. */
    fun onPasswordChange(value: String) {
        password = value
        connectionSettingsChanged()
    }

    /** Updates [legacyAuth]; a previous connection test no longer applies. */
    fun onLegacyAuthChange(value: Boolean) {
        legacyAuth = value
        connectionSettingsChanged()
    }

    /** Updates [makeActive]. */
    fun onMakeActiveChange(value: Boolean) {
        makeActive = value
    }

    /** Reads the stored server again after a [ServerEditPhase.LoadFailed]. */
    fun retry() {
        load()
    }

    /** "Prova connessione": pings the server with the values in the form. */
    fun testConnection() {
        if (_state.value.saving) return
        val config = validConfigOrNull() ?: return
        startTest(config, saveWhenDone = false)
    }

    /**
     * "Salva": saves when the connection works; when it was not tested yet, tests it first. A failed test
     * asks for confirmation ([ServerEditUiState.confirmUnreachable]). A stored server whose address and
     * credentials did not change (e.g. only renamed) is saved without a test, so it works offline too.
     */
    fun save() {
        val current = _state.value
        if (current.saving || current.phase != ServerEditPhase.Ready) return
        val config = validConfigOrNull() ?: return
        when (current.test) {
            ConnectionTest.Success -> launchSave(config)
            is ConnectionTest.Failed -> _state.update { it.copy(confirmUnreachable = true) }
            ConnectionTest.Idle, ConnectionTest.Running ->
                if (sameConnectionAsStored(config)) launchSave(config) else startTest(config, saveWhenDone = true)
        }
    }

    /** "Salva comunque" after a failed connection test. */
    fun saveAnyway() {
        _state.update { it.copy(confirmUnreachable = false) }
        if (_state.value.saving) return
        val config = validConfigOrNull() ?: return
        launchSave(config)
    }

    /** Closes the "save anyway?" question without saving. */
    fun dismissUnreachable() {
        _state.update { it.copy(confirmUnreachable = false) }
    }

    /** Removes the stored server (confirmed by the user). If it was active, the device library becomes active. */
    fun delete() {
        val id = stored?.id ?: return
        if (_state.value.saving) return
        testJob?.cancel()
        _state.update { it.copy(saving = true, test = ConnectionTest.Idle) }
        saveJob = viewModelScope.launch {
            try {
                container.settings.removeServer(id)
                _state.update { it.copy(saving = false, finished = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Unable to delete the server", e)
                _state.update { it.copy(saving = false, notice = R.string.settings_server_error_delete) }
            }
        }
    }

    /** Acknowledges [ServerEditUiState.notice] once it has been shown. */
    fun noticeShown() {
        _state.update { it.copy(notice = null) }
    }

    private fun load() {
        loadJob?.cancel()
        _state.update { it.copy(phase = ServerEditPhase.Loading) }
        loadJob = viewModelScope.launch {
            val settings = try {
                container.settings.current()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read the settings", e)
                _state.update { it.copy(phase = ServerEditPhase.LoadFailed(e)) }
                return@launch
            }
            if (serverId == null) {
                _state.update { it.copy(phase = ServerEditPhase.Ready, isFirstServer = settings.servers.isEmpty()) }
                return@launch
            }
            val config = settings.servers.firstOrNull { it.id == serverId }
            if (config == null) {
                _state.update { it.copy(phase = ServerEditPhase.NotFound) }
                return@launch
            }
            stored = config
            name = config.name
            url = config.url
            username = config.username
            password = config.password
            legacyAuth = config.legacyAuth
            _state.update {
                it.copy(
                    phase = ServerEditPhase.Ready,
                    storedName = config.name.ifBlank { config.url },
                    isActive = settings.activeSourceId == config.id,
                )
            }
        }
    }

    /**
     * The address or the credentials changed: a previous test result no longer applies. While saving the
     * fields are disabled, so a running save always works on the values the user confirmed.
     */
    private fun connectionSettingsChanged() {
        val current = _state.value
        if (current.saving) return
        if (current.test == ConnectionTest.Idle && testJob?.isActive != true) return
        testJob?.cancel()
        testJob = null
        _state.update { it.copy(test = ConnectionTest.Idle) }
    }

    /**
     * Pings the server described by [config]; with [saveWhenDone] the save continues after the test. A plain-http
     * address of a host outside the local network that redirects to https is moved to https first (see
     * [upgradedToHttps]), so the ping, and everything after it, never sends the credentials in cleartext.
     */
    private fun startTest(config: ServerConfig, saveWhenDone: Boolean) {
        testJob?.cancel()
        _state.update { it.copy(test = ConnectionTest.Running, saving = saveWhenDone) }
        testJob = viewModelScope.launch {
            var tested = config
            val outcome = try {
                tested = upgradedToHttps(config)
                // A temporary source: it is not registered anywhere and only lives for this ping.
                SubsonicSource(tested, container.okHttp) { StreamQuality() }.ping()
                ConnectionTest.Success
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ConnectionTest.Failed(e)
            }
            _state.update { it.copy(test = outcome) }
            if (saveWhenDone) {
                if (outcome == ConnectionTest.Success) {
                    writeServer(tested)
                } else {
                    _state.update { it.copy(saving = false, confirmUnreachable = true) }
                }
            }
        }
    }

    /**
     * [config], moved to https when its address is plain http to a host outside the local network and the server
     * redirects there (a reverse proxy's "always use HTTPS"). The check sends no credentials. When the address moves,
     * the form shows the new one (without resetting the test, which runs on it), so saving stores https too.
     * Throws a `SourceException` when the server cannot be reached at all.
     */
    private suspend fun upgradedToHttps(config: ServerConfig): ServerConfig {
        if (!isPlainHttpToPublicHost(config.url)) return config
        val httpsUrl = findHttpsRedirect(config.url, container.okHttp)?.let(::normalizeServerUrl) ?: return config
        url = httpsUrl
        _state.update { it.copy(notice = R.string.settings_server_url_upgraded) }
        return config.copy(url = httpsUrl)
    }

    private fun launchSave(config: ServerConfig) {
        testJob?.cancel()
        // A test cancelled here has no result: do not leave its progress banner behind.
        _state.update { it.copy(saving = true, test = if (it.test == ConnectionTest.Running) ConnectionTest.Idle else it.test) }
        saveJob = viewModelScope.launch { writeServer(config) }
    }

    /**
     * Stores [config]; makes it the active source when the user asked for it or when it is the first
     * server ever added.
     */
    private suspend fun writeServer(config: ServerConfig) {
        try {
            val settings = container.settings
            val otherServers = settings.current().servers.filterNot { it.id == config.id }
            settings.upsertServer(config)
            if (makeActive || (stored == null && otherServers.isEmpty())) {
                settings.setActiveSource(config.id)
            }
            _state.update { it.copy(saving = false, finished = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Unable to save the server", e)
            _state.update { it.copy(saving = false, notice = R.string.settings_server_error_save) }
        }
    }

    /** True when [config] reaches the stored server with the same address and credentials. */
    private fun sameConnectionAsStored(config: ServerConfig): Boolean {
        val base = stored ?: return false
        return base.url == config.url &&
            base.username == config.username &&
            base.password == config.password &&
            base.legacyAuth == config.legacyAuth
    }

    /**
     * The server described by the form, or null (and errors shown) when a field is not valid.
     * A stored server keeps its id and salt, so its stream and cover URLs stay stable.
     */
    private fun validConfigOrNull(): ServerConfig? {
        val baseUrl = normalizeServerUrl(url)
        if (!errors.isValid || baseUrl == null) {
            _state.update { it.copy(showErrors = true) }
            return null
        }
        val base = stored
        return ServerConfig(
            id = base?.id ?: newServerId,
            name = name.trim(),
            url = baseUrl,
            username = username.trim(),
            password = password,
            legacyAuth = legacyAuth,
            salt = base?.salt ?: newSalt,
        )
    }

    private companion object {
        const val TAG = "ServerEditViewModel"
    }
}

/** Validates the server form: every field is required and the address must be a valid http(s) URL. */
internal fun validateServerForm(name: String, url: String, username: String, password: String): ServerFormErrors =
    ServerFormErrors(
        name = if (name.isBlank()) R.string.settings_server_error_name else null,
        url = when {
            url.isBlank() -> R.string.settings_server_error_url_required
            normalizeServerUrl(url) == null -> R.string.settings_server_error_url_invalid
            else -> null
        },
        username = if (username.isBlank()) R.string.settings_server_error_username else null,
        password = if (password.isEmpty()) R.string.settings_server_error_password else null,
    )

/**
 * Turns a user-typed server address into the base URL stored in [ServerConfig.url], or returns null when
 * it is not a valid http(s) address.
 *
 * Adds a scheme when none is given: `http://` for a host of the local network (self-hosted servers on the LAN are
 * usually plain http), `https://` for anything else, so credentials never cross the Internet in cleartext unless the
 * user typed `http://` on purpose (see [defaultSchemeFor]). Removes credentials, query, fragment, trailing slashes and
 * a trailing `/rest` (people often paste the API endpoint itself). Examples: `"192.168.1.10:4533/"` ->
 * `"http://192.168.1.10:4533"`, `"music.example.com"` -> `"https://music.example.com"`,
 * `"https://music.example.com/navidrome/rest/"` -> `"https://music.example.com/navidrome"`.
 *
 * Pure string work (no DNS lookup), so it is safe during composition.
 */
internal fun normalizeServerUrl(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val withScheme = if (text.contains("://")) text else "${defaultSchemeFor(text)}://$text"
    val parsed = withScheme.toHttpUrlOrNull() ?: return null
    val cleaned = parsed.newBuilder()
        .username("")
        .password("")
        .query(null)
        .fragment(null)
        .build()
    var base = cleaned.toString().trimEnd('/')
    if (cleaned.encodedPath.trimEnd('/').endsWith("/rest", ignoreCase = true)) {
        base = base.dropLast("/rest".length).trimEnd('/')
    }
    return base
}

/**
 * True when [baseUrl] (a normalized server address) is plain http to a host outside the local network (see
 * [isLocalServerHost]): its requests would carry the credentials unencrypted across the Internet.
 */
internal fun isPlainHttpToPublicHost(baseUrl: String): Boolean {
    val parsed = baseUrl.toHttpUrlOrNull() ?: return false
    return !parsed.isHttps && !isLocalServerHost(parsed.host)
}

/**
 * True when [test] could not connect over the https that [normalizeServerUrl] chose by itself for [typedUrl] (typed
 * without a scheme, for a host outside the local network): the server may only speak plain http, so the form suggests
 * typing `http://` explicitly. Not for an unknown host, where the scheme makes no difference.
 */
internal fun suggestsPlainHttp(typedUrl: String, test: ConnectionTest): Boolean {
    val error = (test as? ConnectionTest.Failed)?.error as? SourceException ?: return false
    // Only a transport failure: a gateway answering 502/503/504 over https is NETWORK too, but https worked there.
    if (error.reason != SourceException.Reason.NETWORK || error.cause !is IOException) return false
    if (error.cause is UnknownHostException) return false
    val text = typedUrl.trim()
    return !text.contains("://") && normalizeServerUrl(text)?.startsWith("https://") == true
}
