package com.raspify.player.ui.radio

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.playback.RadioCheckFailure
import com.raspify.player.playback.RadioCheckResult
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalBottomContentPadding
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.showMessage

/**
 * The editor of one of the user's own stations (`Routes.RADIO_EDIT`): name, stream address
 * (http/https: a direct stream or a `.pls` / `.m3u` / `.m3u8` playlist), "Prova" (resolves the address and opens the
 * stream briefly, then says "Funziona" or why not), "Salva", and for a stored station "Elimina" (after confirmation).
 *
 * @param stationId the custom station to edit; null = a new one.
 * @param nav app navigation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioEditScreen(stationId: String?, nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel { RadioEditViewModel(container, stationId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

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

    val title = stringResource(if (stationId == null) R.string.radio_edit_new_title else R.string.radio_edit_title)
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = nav::back) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.radio_back),
                        )
                    }
                },
                actions = {
                    if (!state.isNew && state.phase == RadioEditPhase.Ready) {
                        IconButton(onClick = { confirmDelete = true }, enabled = !state.saving) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.radio_delete),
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
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val topPadding = padding.calculateTopPadding()
        when (state.phase) {
            RadioEditPhase.Loading -> LoadingState(modifier = Modifier.padding(top = topPadding))
            RadioEditPhase.NotFound -> EmptyState(
                icon = Icons.Rounded.Radio,
                title = stringResource(R.string.radio_edit_not_found),
                message = stringResource(R.string.radio_edit_not_found_message),
                actionLabel = stringResource(R.string.radio_back),
                onAction = nav::back,
                modifier = Modifier.padding(top = topPadding),
            )
            RadioEditPhase.Ready -> RadioForm(viewModel = viewModel, state = state, modifier = Modifier.padding(top = topPadding))
        }
    }

    if (confirmDelete) {
        RadioDeleteDialog(
            name = state.storedName,
            onConfirm = {
                confirmDelete = false
                viewModel.delete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/**
 * The confirmation before deleting one of the user's stations.
 *
 * @param name the station's name.
 * @param onConfirm deletes it.
 * @param onDismiss keeps it.
 */
@Composable
internal fun RadioDeleteDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
        title = { Text(stringResource(R.string.radio_delete_confirm_title)) },
        text = { Text(stringResource(R.string.radio_delete_confirm_message, name)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.radio_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.radio_cancel)) }
        },
    )
}

/** Shown until the user tests or saves: no field is marked as wrong while still typing. */
private val NoRadioErrors = RadioFormErrors()

@Composable
private fun RadioForm(viewModel: RadioEditViewModel, state: RadioEditUiState, modifier: Modifier = Modifier) {
    val focusManager = LocalFocusManager.current
    val errors = if (state.showErrors) viewModel.errors else NoRadioErrors
    val enabled = !state.saving

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = LocalBottomContentPadding.current + 24.dp)
            .padding(horizontal = 20.dp),
    ) {
        RadioEditIntro()
        Spacer(Modifier.height(20.dp))

        RadioFormField(
            value = viewModel.name,
            onValueChange = viewModel::onNameChange,
            label = stringResource(R.string.radio_edit_name),
            icon = Icons.Rounded.Badge,
            error = errors.name?.let { nameErrorText(it) },
            enabled = enabled,
            placeholder = stringResource(R.string.radio_edit_name_placeholder),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Next,
            ),
        )
        RadioFormField(
            value = viewModel.url,
            onValueChange = viewModel::onUrlChange,
            label = stringResource(R.string.radio_edit_url),
            icon = Icons.Rounded.Link,
            error = errors.url?.let { urlErrorText(it) },
            enabled = enabled,
            placeholder = stringResource(R.string.radio_edit_url_placeholder),
            hint = stringResource(R.string.radio_edit_url_hint),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        )

        Spacer(Modifier.height(8.dp))
        RadioTestStatus(test = state.test)
        Spacer(Modifier.height(16.dp))

        OutlinedButton(
            onClick = viewModel::test,
            enabled = enabled && state.test != RadioTestState.Running,
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.radio_edit_test))
        }
        Spacer(Modifier.height(12.dp))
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
                Text(stringResource(R.string.radio_edit_save))
            }
        }
    }
}

/** A radio icon in a tinted rounded square and one line about what can be added. */
@Composable
private fun RadioEditIntro() {
    val colors = MaterialTheme.colorScheme
    Row(modifier = Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Radio, contentDescription = null, tint = colors.primary, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.width(16.dp))
        Text(
            text = stringResource(R.string.radio_edit_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun RadioFormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    icon: ImageVector,
    error: String?,
    enabled: Boolean,
    placeholder: String,
    keyboardOptions: KeyboardOptions,
    hint: String? = null,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val supporting = error ?: hint
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        isError = error != null,
        supportingText = if (supporting != null) {
            { Text(supporting) }
        } else {
            null
        },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    )
}

/** The result of "Prova" (nothing before the first test), announced to screen readers. */
@Composable
private fun RadioTestStatus(test: RadioTestState) {
    AnimatedContent(targetState = test, label = "radioTest") { current ->
        when (current) {
            RadioTestState.Idle -> Spacer(Modifier.fillMaxWidth())
            RadioTestState.Running -> RadioStatusCard(
                text = stringResource(R.string.radio_edit_testing),
                icon = null,
                success = null,
            )
            is RadioTestState.Done -> when (val result = current.result) {
                is RadioCheckResult.Works -> RadioStatusCard(
                    text = stringResource(R.string.radio_test_works),
                    icon = Icons.Rounded.CheckCircle,
                    success = true,
                )
                is RadioCheckResult.Fails -> RadioStatusCard(
                    text = checkFailureText(result),
                    icon = Icons.Rounded.ErrorOutline,
                    success = false,
                )
            }
        }
    }
}

@Composable
private fun RadioStatusCard(text: String, icon: ImageVector?, success: Boolean?) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (success) {
        true -> colors.primaryContainer to colors.onPrimaryContainer
        false -> colors.errorContainer to colors.onErrorContainer
        null -> colors.surfaceContainer to colors.onSurface
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = container,
        contentColor = content,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            } else {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = content, strokeWidth = 2.dp)
            }
            Spacer(Modifier.width(12.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun nameErrorText(error: RadioNameError): String = when (error) {
    RadioNameError.MISSING -> stringResource(R.string.radio_error_name_missing)
    RadioNameError.TOO_LONG -> stringResource(R.string.radio_error_name_too_long, RadioEditValidation.MAX_NAME_LENGTH)
}

@Composable
private fun urlErrorText(error: RadioUrlError): String = when (error) {
    RadioUrlError.MISSING -> stringResource(R.string.radio_error_url_missing)
    RadioUrlError.NOT_HTTP -> stringResource(R.string.radio_error_url_scheme)
    RadioUrlError.INVALID -> stringResource(R.string.radio_error_url_invalid)
}

@Composable
private fun checkFailureText(result: RadioCheckResult.Fails): String = when (result.reason) {
    RadioCheckFailure.INVALID_URL -> stringResource(R.string.radio_error_url_invalid)
    RadioCheckFailure.UNKNOWN_HOST -> stringResource(R.string.radio_test_unknown_host)
    RadioCheckFailure.UNREACHABLE -> stringResource(R.string.radio_test_unreachable)
    RadioCheckFailure.TLS -> stringResource(R.string.radio_test_tls)
    RadioCheckFailure.HTTP -> if (result.httpCode != null) {
        stringResource(R.string.radio_test_http, result.httpCode)
    } else {
        stringResource(R.string.radio_test_http_generic)
    }
    RadioCheckFailure.NOT_AUDIO -> stringResource(R.string.radio_test_not_audio)
    RadioCheckFailure.EMPTY_PLAYLIST -> stringResource(R.string.radio_test_empty_playlist)
    RadioCheckFailure.OTHER -> stringResource(R.string.radio_test_other)
}
