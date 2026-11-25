package com.raspify.player.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.BuildConfig
import com.raspify.player.R
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.ServerConfig
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.ui.components.AudioPermissionState
import com.raspify.player.ui.components.ErrorState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.components.rememberAudioPermissionState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalBottomContentPadding
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.showMessage
import com.raspify.player.ui.util.toUserMessage

/**
 * The settings page, opened from the top bar of Home: music sources (this device and the Subsonic
 * servers, with the active one), appearance, streaming quality and scrobbling, audio, downloads, radio,
 * how to enable Android Auto for a sideloaded app, closing the app, and information about the app.
 *
 * The feature sections are composables in their own files: [SettingsAppearanceSection],
 * [SettingsAudioSection], [SettingsDownloadsSection], [SettingsRadioSection], [SettingsLifecycleSection] and
 * [SettingsExitButton]. They save through [SettingsUpdate].
 *
 * Every change is saved immediately (there is no "save" button) and applied app-wide.
 *
 * @param nav navigation actions: back, the server editor and the settings sub-pages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel { SettingsViewModel(container) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()

    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(notice) {
        val message = notice ?: return@LaunchedEffect
        snackbar.showMessage(scope, resources.getString(message))
        viewModel.noticeShown()
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = { SettingsBackButton(onBack = nav::back) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        // The top bar handles the status bar; the bottom is cleared with LocalBottomContentPadding (app chrome).
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        val topPadding = innerPadding.calculateTopPadding()
        when (val current = state) {
            SettingsUiState.Loading -> LoadingState(modifier = Modifier.padding(top = topPadding))
            is SettingsUiState.Error -> ErrorState(
                message = current.error.toUserMessage(),
                onRetry = viewModel::retry,
                modifier = Modifier.padding(top = topPadding),
            )
            is SettingsUiState.Content -> SettingsContent(
                content = current,
                topPadding = topPadding,
                nav = nav,
                viewModel = viewModel,
            )
        }
    }
}

@Composable
private fun SettingsContent(
    content: SettingsUiState.Content,
    topPadding: Dp,
    nav: AppNavigator,
    viewModel: SettingsViewModel,
) {
    val settings = content.settings
    Column(
        modifier = Modifier
            .fillMaxSize()
            // Edge-to-edge: keep the rows (radio buttons, "Concedi") clear of a navigation bar or cutout on the side.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .verticalScroll(rememberScrollState())
            .padding(top = topPadding, bottom = LocalBottomContentPadding.current + 24.dp),
    ) {
        val onUpdate: SettingsUpdate = viewModel::update
        SourcesSection(
            localName = content.localSourceName,
            servers = settings.servers,
            activeSourceId = content.activeSourceId,
            onSelectSource = viewModel::selectSource,
            onEditServer = { serverId -> nav.openServerEditor(serverId) },
            onAddServer = { nav.openServerEditor(null) },
        )
        // The feature sections live in their own files.
        SettingsAppearanceSection(settings = settings, onUpdate = onUpdate, nav = nav)
        PlaybackSection(
            settings = settings,
            onWifiQualityChange = viewModel::setWifiQuality,
            onMobileQualityChange = viewModel::setMobileQuality,
            onScrobblingChange = viewModel::setScrobbling,
        )
        SettingsAudioSection(settings = settings, onUpdate = onUpdate, nav = nav)
        SettingsDownloadsSection(settings = settings, onUpdate = onUpdate, nav = nav)
        SettingsRadioSection(settings = settings, onUpdate = onUpdate, nav = nav)
        AndroidAutoSection()
        SettingsLifecycleSection(settings = settings, onUpdate = onUpdate, nav = nav)
        AboutSection()
        SettingsExitButton()
    }
}

// ---- Sources ----

@Composable
private fun SourcesSection(
    localName: String,
    servers: List<ServerConfig>,
    activeSourceId: String,
    onSelectSource: (String) -> Unit,
    onEditServer: (String) -> Unit,
    onAddServer: () -> Unit,
) {
    val permission = rememberAudioPermissionState()
    SettingsSection(
        title = stringResource(R.string.settings_section_sources),
        footer = stringResource(R.string.settings_sources_footer),
    ) {
        Column(modifier = Modifier.selectableGroup()) {
            LocalSourceRow(
                name = localName,
                selected = activeSourceId == LOCAL_SOURCE_ID,
                permission = permission,
                onSelect = { onSelectSource(LOCAL_SOURCE_ID) },
            )
            servers.forEach { server ->
                key(server.id) {
                    ServerRow(
                        server = server,
                        selected = activeSourceId == server.id,
                        onSelect = { onSelectSource(server.id) },
                        onEdit = { onEditServer(server.id) },
                    )
                }
            }
        }
        SettingsRow(
            title = stringResource(R.string.settings_add_server),
            icon = Icons.Rounded.Add,
            subtitle = stringResource(R.string.settings_add_server_summary),
            onClick = onAddServer,
        )
    }
}

/**
 * "Questo dispositivo": the on-device library, with the state of the audio permission and a "Concedi"
 * button while it is missing. Tapping the row (or its radio button) makes it the active source.
 */
@Composable
private fun LocalSourceRow(
    name: String,
    selected: Boolean,
    permission: AudioPermissionState,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // Picking the device library without access asks for it right away, unless the system would no longer
    // show the dialog (then the "Concedi" button opens the system settings instead).
    val select = {
        onSelect()
        if (!permission.granted && !permission.permanentlyDenied) permission.request()
    }
    val status = when {
        permission.granted -> R.string.settings_local_granted
        permission.permanentlyDenied -> R.string.settings_local_denied
        else -> R.string.settings_local_missing
    }
    val selectDescription = stringResource(R.string.settings_source_use, name)
    SettingsRow(
        title = name,
        icon = Icons.Rounded.PhoneAndroid,
        subtitle = stringResource(status),
        subtitleColor = if (permission.granted) colors.onSurfaceVariant else colors.error,
        onClick = select,
        trailing = {
            if (!permission.granted) {
                FilledTonalButton(
                    onClick = permission::request,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                ) {
                    Text(stringResource(R.string.settings_local_grant))
                }
            }
            RadioButton(
                selected = selected,
                onClick = select,
                modifier = Modifier.semantics { contentDescription = selectDescription },
            )
        },
    )
}

/** A configured server: tapping the row opens its editor, the radio button makes it the active source. */
@Composable
private fun ServerRow(
    server: ServerConfig,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
) {
    val title = server.name.ifBlank { server.url }
    val selectDescription = stringResource(R.string.settings_source_use, title)
    SettingsRow(
        title = title,
        icon = Icons.Rounded.Dns,
        subtitle = server.url,
        onClick = onEdit,
        onClickLabel = stringResource(R.string.settings_server_edit_action),
        trailing = {
            RadioButton(
                selected = selected,
                onClick = onSelect,
                modifier = Modifier.semantics { contentDescription = selectDescription },
            )
        },
    )
}

// ---- Playback ----

/** Which streaming quality picker is open. */
private enum class QualityPicker { WIFI, MOBILE }

/**
 * The qualities offered by the pickers: the original file, then MP3 transcoding. No Opus: a server streams a
 * transcode while encoding it, without a length, and Ogg Opus cannot be seeked (or resumed at a position) without
 * one, while constant bitrate MP3 can. Opus choices saved by earlier versions are read as MP3 (SettingsRepository).
 *
 * Internal so that "Qualità download" (`SettingsDownloadsSection`) offers exactly the same choices, through
 * [QualityDialog] and [qualityLabel].
 */
internal val QualityOptions = listOf(
    StreamQuality(),
    StreamQuality(maxBitRateKbps = 320, format = "mp3"),
    StreamQuality(maxBitRateKbps = 256, format = "mp3"),
    StreamQuality(maxBitRateKbps = 192, format = "mp3"),
    StreamQuality(maxBitRateKbps = 128, format = "mp3"),
)

@Composable
private fun PlaybackSection(
    settings: AppSettings,
    onWifiQualityChange: (StreamQuality) -> Unit,
    onMobileQualityChange: (StreamQuality) -> Unit,
    onScrobblingChange: (Boolean) -> Unit,
) {
    var openPicker by rememberSaveable { mutableStateOf<QualityPicker?>(null) }
    SettingsSection(
        title = stringResource(R.string.settings_section_playback),
        footer = stringResource(R.string.settings_quality_footer),
    ) {
        SettingsRow(
            title = stringResource(R.string.settings_quality_wifi),
            icon = Icons.Rounded.Wifi,
            subtitle = qualityLabel(settings.wifiQuality),
            onClick = { openPicker = QualityPicker.WIFI },
            trailing = { ChevronIcon() },
        )
        SettingsRow(
            title = stringResource(R.string.settings_quality_mobile),
            icon = Icons.Rounded.SignalCellularAlt,
            subtitle = qualityLabel(settings.mobileQuality),
            onClick = { openPicker = QualityPicker.MOBILE },
            trailing = { ChevronIcon() },
        )
        SettingsSwitchRow(
            title = stringResource(R.string.settings_scrobbling),
            subtitle = stringResource(R.string.settings_scrobbling_summary),
            icon = Icons.Rounded.History,
            checked = settings.scrobbling,
            onCheckedChange = onScrobblingChange,
        )
    }

    when (openPicker) {
        QualityPicker.WIFI -> QualityDialog(
            title = stringResource(R.string.settings_quality_wifi),
            current = settings.wifiQuality,
            onSelect = { quality ->
                openPicker = null
                onWifiQualityChange(quality)
            },
            onDismiss = { openPicker = null },
        )
        QualityPicker.MOBILE -> QualityDialog(
            title = stringResource(R.string.settings_quality_mobile),
            current = settings.mobileQuality,
            onSelect = { quality ->
                openPicker = null
                onMobileQualityChange(quality)
            },
            onDismiss = { openPicker = null },
        )
        null -> Unit
    }
}

@Composable
private fun ChevronIcon() {
    Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * Picks one of [QualityOptions]; choosing calls [onSelect] (the caller saves it and closes the dialog). Shared by the
 * streaming pickers here and "Qualità download".
 *
 * @param title the dialog title, e.g. "Qualità streaming Wi-Fi".
 * @param current the saved quality, shown selected.
 * @param onSelect a quality was picked.
 * @param onDismiss the dialog was cancelled.
 */
@Composable
internal fun QualityDialog(
    title: String,
    current: StreamQuality,
    onSelect: (StreamQuality) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Rounded.GraphicEq, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.settings_quality_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Column(modifier = Modifier.selectableGroup()) {
                    QualityOptions.forEach { option ->
                        QualityOptionRow(
                            quality = option,
                            selected = option.sameAs(current),
                            onClick = { onSelect(option) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
    )
}

@Composable
private fun QualityOptionRow(
    quality: StreamQuality,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val isOriginal = quality.maxBitRateKbps <= 0 && quality.formatOrNull() == null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(
                text = qualityLabel(quality),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (isOriginal) {
                Text(
                    text = stringResource(R.string.settings_quality_original_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** "Originale", "MP3 320 kbps", "Max 128 kbps"; also covers combinations stored by older versions. */
@Composable
internal fun qualityLabel(quality: StreamQuality): String {
    val format = quality.formatOrNull()
    val bitrate = quality.maxBitRateKbps
    return when {
        format == null && bitrate <= 0 -> stringResource(R.string.settings_quality_original)
        format == null -> stringResource(R.string.settings_quality_max_bitrate, bitrate)
        bitrate <= 0 -> formatDisplayName(format)
        else -> stringResource(R.string.settings_quality_format_bitrate, formatDisplayName(format), bitrate)
    }
}

/** The requested transcoding format, or null when none (blank counts as none). */
private fun StreamQuality.formatOrNull(): String? = format?.trim()?.takeIf { it.isNotEmpty() }

/** True when both qualities ask the server for the same thing (formats compared ignoring case). */
private fun StreamQuality.sameAs(other: StreamQuality): Boolean =
    maxBitRateKbps == other.maxBitRateKbps && formatOrNull().equals(other.formatOrNull(), ignoreCase = true)

/** Codec names as people know them: "MP3", "Opus", "AAC"... */
private fun formatDisplayName(format: String): String = when (format.lowercase()) {
    "opus" -> "Opus"
    else -> format.uppercase()
}

// ---- Android Auto ----

/** The steps that let Android Auto show a sideloaded app. */
private val AndroidAutoSteps = listOf(
    R.string.settings_auto_step_1,
    R.string.settings_auto_step_2,
    R.string.settings_auto_step_3,
    R.string.settings_auto_step_4,
)

@Composable
private fun AndroidAutoSection() {
    val colors = MaterialTheme.colorScheme
    SettingsSection(title = stringResource(R.string.settings_section_android_auto)) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsIcon(icon = Icons.Rounded.DirectionsCar)
                Spacer(Modifier.width(16.dp))
                Text(
                    text = stringResource(R.string.settings_auto_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.settings_auto_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            AndroidAutoSteps.forEachIndexed { index, step ->
                AutoStep(number = index + 1, text = stringResource(step))
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.settings_auto_outro),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.primary,
            )
        }
    }
}

/** One numbered step: the number in an accent-colored circle, then the instruction. */
@Composable
private fun AutoStep(number: Int, text: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(colors.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onPrimary,
            )
        }
        Spacer(Modifier.width(14.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            modifier = Modifier
                .weight(1f)
                .padding(top = 4.dp),
        )
    }
}

// ---- About ----

@Composable
private fun AboutSection() {
    SettingsSection(title = stringResource(R.string.settings_section_about)) {
        SettingsRow(
            title = stringResource(R.string.settings_version),
            icon = Icons.Rounded.Info,
            subtitle = stringResource(R.string.settings_version_value, BuildConfig.VERSION_NAME),
        )
        SettingsRow(
            title = stringResource(R.string.settings_credits),
            icon = Icons.Rounded.Favorite,
            subtitle = stringResource(R.string.settings_credits_summary),
        )
    }
}
