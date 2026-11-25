package com.raspify.player.ui.settings

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.ErrorState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.theme.isDark
import com.raspify.player.ui.util.LocalBottomContentPadding
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.showMessage
import com.raspify.player.ui.util.toUserMessage

/**
 * Adds or edits a Subsonic server: name, address, user, password (with a visibility toggle) and the
 * legacy authentication switch. "Prova connessione" pings the server with the values in the form;
 * "Salva" stores the server (testing the connection first when needed, and warning when it fails) and
 * goes back. A stored server can be deleted from the top bar, after confirmation.
 *
 * @param serverId the server to edit, or null to add a new one.
 * @param nav navigation actions (back once saved or deleted).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerEditScreen(serverId: String?, nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel { ServerEditViewModel(container, serverId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    // Saved or deleted: back to the settings.
    val finished = state.finished
    LaunchedEffect(finished) {
        if (finished) nav.back()
    }

    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val notice = state.notice
    LaunchedEffect(notice) {
        if (notice != null) {
            snackbar.showMessage(scope, resources.getString(notice))
            viewModel.noticeShown()
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (state.isNew) R.string.settings_server_new_title else R.string.settings_server_edit_title,
                        ),
                    )
                },
                navigationIcon = { SettingsBackButton(onBack = nav::back) },
                actions = {
                    if (!state.isNew && state.phase == ServerEditPhase.Ready) {
                        IconButton(onClick = { confirmDelete = true }, enabled = !state.saving) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.settings_server_delete),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        // The top bar handles the status bar; the bottom is cleared with LocalBottomContentPadding and the IME.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        val topPadding = innerPadding.calculateTopPadding()
        when (val phase = state.phase) {
            ServerEditPhase.Loading -> LoadingState(modifier = Modifier.padding(top = topPadding))
            is ServerEditPhase.LoadFailed -> ErrorState(
                message = phase.error.toUserMessage(),
                onRetry = viewModel::retry,
                modifier = Modifier.padding(top = topPadding),
            )
            ServerEditPhase.NotFound -> EmptyState(
                icon = Icons.Rounded.Dns,
                title = stringResource(R.string.settings_server_not_found),
                message = stringResource(R.string.settings_server_not_found_message),
                actionLabel = stringResource(R.string.settings_back),
                onAction = nav::back,
                modifier = Modifier.padding(top = topPadding),
            )
            ServerEditPhase.Ready -> ServerForm(viewModel = viewModel, state = state, topPadding = topPadding)
        }
    }

    if (confirmDelete) {
        DeleteServerDialog(
            name = state.storedName,
            onConfirm = {
                confirmDelete = false
                viewModel.delete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
    if (state.confirmUnreachable) {
        SaveAnywayDialog(
            error = (state.test as? ConnectionTest.Failed)?.error,
            suggestPlainHttp = suggestsPlainHttp(viewModel.url, state.test),
            onConfirm = viewModel::saveAnyway,
            onDismiss = viewModel::dismissUnreachable,
        )
    }
}

/** Shown until the user tries to test or save: no field is marked as wrong while still typing. */
private val NoErrors = ServerFormErrors()

@Composable
private fun ServerForm(
    viewModel: ServerEditViewModel,
    state: ServerEditUiState,
    topPadding: Dp,
) {
    val focusManager = LocalFocusManager.current
    val errors = if (state.showErrors) viewModel.errors else NoErrors
    val enabled = !state.saving
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    val passwordMask = remember { PasswordVisualTransformation() }
    // Tell the user when the address will be stored differently from what they typed (e.g. "https://" added).
    val urlHint = viewModel.normalizedUrl
        ?.takeIf { it != viewModel.url.trim().trimEnd('/') }
        ?.let { stringResource(R.string.settings_server_url_normalized, it) }
    // Plain http to a server on the Internet: the credentials would travel unencrypted. Stronger with legacy auth,
    // which sends the password itself.
    val urlWarning = if (viewModel.isCleartextToPublicHost) {
        stringResource(
            if (viewModel.legacyAuth) R.string.settings_server_url_cleartext_legacy else R.string.settings_server_url_cleartext,
        )
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            // Edge-to-edge: keep the fields (the password eye at their end) clear of a navigation bar or cutout on
            // the side. Only the sides are consumed, so the keyboard padding below still applies.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            // The viewport shrinks above the keyboard, so the focused field can always be scrolled into view.
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(top = topPadding, bottom = LocalBottomContentPadding.current + 24.dp)
            .padding(horizontal = 20.dp),
    ) {
        ServerIntro()
        Spacer(Modifier.height(20.dp))

        FormField(
            value = viewModel.name,
            onValueChange = viewModel::onNameChange,
            label = stringResource(R.string.settings_server_name),
            icon = Icons.Rounded.Badge,
            error = errors.name,
            enabled = enabled,
            placeholder = stringResource(R.string.settings_server_name_placeholder),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Next,
            ),
        )
        FormField(
            value = viewModel.url,
            onValueChange = viewModel::onUrlChange,
            label = stringResource(R.string.settings_server_url),
            icon = Icons.Rounded.Link,
            error = errors.url,
            enabled = enabled,
            placeholder = stringResource(R.string.settings_server_url_placeholder),
            hint = urlHint,
            warning = urlWarning,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
        )
        FormField(
            value = viewModel.username,
            onValueChange = viewModel::onUsernameChange,
            label = stringResource(R.string.settings_server_username),
            icon = Icons.Rounded.Person,
            error = errors.username,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.semantics { contentType = ContentType.Username },
        )
        FormField(
            value = viewModel.password,
            onValueChange = viewModel::onPasswordChange,
            label = stringResource(R.string.settings_server_password),
            icon = Icons.Rounded.Lock,
            error = errors.password,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            visualTransformation = if (passwordVisible) VisualTransformation.None else passwordMask,
            trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    Icon(
                        imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = stringResource(
                            if (passwordVisible) R.string.settings_server_hide_password else R.string.settings_server_show_password,
                        ),
                    )
                }
            },
            modifier = Modifier.semantics { contentType = ContentType.Password },
        )

        Spacer(Modifier.height(8.dp))
        Surface(
            shape = SettingsCardShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_server_legacy_auth),
                    subtitle = stringResource(R.string.settings_server_legacy_auth_summary),
                    icon = Icons.Rounded.Key,
                    checked = viewModel.legacyAuth,
                    onCheckedChange = viewModel::onLegacyAuthChange,
                    enabled = enabled,
                )
                MakeActiveRow(
                    state = state,
                    checked = viewModel.makeActive,
                    onCheckedChange = viewModel::onMakeActiveChange,
                    enabled = enabled,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        ConnectionTestStatus(test = state.test, suggestPlainHttp = suggestsPlainHttp(viewModel.url, state.test))
        Spacer(Modifier.height(16.dp))

        OutlinedButton(
            onClick = viewModel::testConnection,
            enabled = enabled && state.test != ConnectionTest.Running,
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.settings_server_test))
        }
        Spacer(Modifier.height(12.dp))
        // Always enabled: while saving it shows progress and the view model ignores further taps.
        Button(
            onClick = viewModel::save,
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            if (state.saving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = LocalContentColor.current,
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.settings_server_save))
            }
        }
    }
}

/** A server icon in a tinted rounded square and one line about what can be connected. */
@Composable
private fun ServerIntro() {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Dns,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.width(16.dp))
        Text(
            text = stringResource(R.string.settings_server_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * One single-line field of the form: rounded outlined text field with a leading icon, and below it the
 * validation error (when [error] is set), or else an optional [hint] followed by an optional [warning] (in the error
 * color, without marking the value as invalid).
 */
@Composable
private fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    icon: ImageVector,
    @StringRes error: Int?,
    enabled: Boolean,
    keyboardOptions: KeyboardOptions,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    hint: String? = null,
    warning: String? = null,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val errorText = error?.let { stringResource(it) }
    val supporting: (@Composable () -> Unit)? = when {
        errorText != null -> {
            { Text(errorText) }
        }
        hint != null || warning != null -> {
            {
                Column {
                    if (hint != null) Text(hint)
                    if (warning != null) Text(warning, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        else -> null
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        enabled = enabled,
        label = { Text(label) },
        placeholder = if (placeholder != null) {
            { Text(placeholder) }
        } else {
            null
        },
        leadingIcon = { Icon(imageVector = icon, contentDescription = null) },
        trailingIcon = trailingIcon,
        supportingText = supporting,
        isError = error != null,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
    )
}

/**
 * "Usa come sorgente attiva". Already decided (checked and locked) for the first server ever added and
 * for the server that is active already; the subtitle says why.
 */
@Composable
private fun MakeActiveRow(
    state: ServerEditUiState,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean,
) {
    val automatic = state.isFirstServer || state.isActive
    val summary = when {
        state.isActive -> R.string.settings_server_make_active_current
        state.isFirstServer -> R.string.settings_server_make_active_first
        else -> R.string.settings_server_make_active_summary
    }
    val value = checked || automatic
    val canChange = enabled && !automatic
    SettingsRow(
        title = stringResource(R.string.settings_server_make_active),
        icon = Icons.Rounded.LibraryMusic,
        subtitle = stringResource(summary),
        modifier = Modifier.toggleable(
            value = value,
            enabled = canChange,
            role = Role.Checkbox,
            onValueChange = onCheckedChange,
        ),
        trailing = {
            Checkbox(checked = value, onCheckedChange = null, enabled = canChange)
        },
    )
}

/**
 * Live result of "Prova connessione": nothing, a progress line, a success or an error banner. With [suggestPlainHttp]
 * the error banner adds that a server without https needs its address typed with `http://` (see [suggestsPlainHttp]).
 */
@Composable
private fun ConnectionTestStatus(test: ConnectionTest, suggestPlainHttp: Boolean, modifier: Modifier = Modifier) {
    AnimatedContent(
        targetState = test,
        modifier = modifier.fillMaxWidth(),
        label = "connectionTest",
    ) { current ->
        when (current) {
            ConnectionTest.Idle -> Spacer(Modifier.fillMaxWidth())
            ConnectionTest.Running -> StatusBanner(
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                title = stringResource(R.string.settings_server_testing),
                leading = {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                },
            )
            ConnectionTest.Success -> {
                val tint = successColor()
                StatusBanner(
                    tint = tint,
                    title = stringResource(R.string.settings_server_test_ok),
                    message = stringResource(R.string.settings_server_test_ok_summary),
                    leading = { Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = tint) },
                )
            }
            is ConnectionTest.Failed -> {
                val tint = MaterialTheme.colorScheme.error
                val reason = current.error.toUserMessage()
                StatusBanner(
                    tint = tint,
                    title = stringResource(R.string.settings_server_test_failed),
                    message = if (suggestPlainHttp) {
                        reason + "\n" + stringResource(R.string.settings_server_https_hint)
                    } else {
                        reason
                    },
                    leading = { Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = tint) },
                )
            }
        }
    }
}

/** A softly tinted rounded banner; announced by screen readers when it appears or changes. */
@Composable
private fun StatusBanner(
    tint: Color,
    title: String,
    leading: @Composable () -> Unit,
    message: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(tint.copy(alpha = 0.12f))
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(16.dp),
        verticalAlignment = if (message == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            leading()
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = tint,
            )
            if (message != null) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** Green of a successful connection test, readable on the dark and on the light background. */
@Composable
private fun successColor(): Color = if (MaterialTheme.colorScheme.isDark) SuccessOnDark else SuccessOnLight

private val SuccessOnDark = Color(0xFF7BD88F)
private val SuccessOnLight = Color(0xFF1B7A3A)

@Composable
private fun DeleteServerDialog(
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Rounded.DeleteOutline, contentDescription = null) },
        title = { Text(stringResource(R.string.settings_server_delete_title, name)) },
        text = { Text(stringResource(R.string.settings_server_delete_message)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(R.string.settings_server_delete_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
    )
}

/**
 * The connection test failed while saving: show why, and let the user save anyway. With [suggestPlainHttp] it also
 * says that a server without https needs its address typed with `http://`.
 */
@Composable
private fun SaveAnywayDialog(
    error: Throwable?,
    suggestPlainHttp: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Rounded.CloudOff, contentDescription = null) },
        title = { Text(stringResource(R.string.settings_server_test_failed)) },
        text = {
            Column {
                if (error != null) {
                    Text(error.toUserMessage())
                    Spacer(Modifier.height(12.dp))
                }
                if (suggestPlainHttp) {
                    Text(stringResource(R.string.settings_server_https_hint))
                    Spacer(Modifier.height(12.dp))
                }
                Text(stringResource(R.string.settings_server_unreachable_message))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.settings_server_save_anyway))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
    )
}
