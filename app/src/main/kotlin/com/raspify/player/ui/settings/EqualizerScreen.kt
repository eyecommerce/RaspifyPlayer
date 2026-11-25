package com.raspify.player.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raspify.player.R
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.BASS_BOOST_MAX
import com.raspify.player.data.prefs.EQ_PRESET_CUSTOM
import com.raspify.player.playback.audio.EqualizerInfo
import com.raspify.player.ui.components.EmptyState
import com.raspify.player.ui.components.LoadingState
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import com.raspify.player.ui.util.LocalBottomContentPadding
import com.raspify.player.ui.util.LocalSnackbarHostState
import com.raspify.player.ui.util.showMessage

/** Height of the band sliders' track area. */
private val EqualizerSliderLength = 220.dp

/** Narrowest column of a band; more bands than fit scroll sideways. */
private val EqualizerMinBandWidth = 56.dp

/**
 * The equalizer (`Routes.EQUALIZER`): on/off switch, preset chips (system presets and
 * "Personalizzato"), vertical band sliders with their frequency and level, bass boost (only when the device supports
 * it) and "Ripristina".
 *
 * Laid out from the device's [EqualizerInfo] (read off the main thread by [EqualizerViewModel]); a device without an
 * equalizer gets an Italian explanation and "Riprova". Sliders keep their position locally while the finger moves and
 * save on release. Which curve is shown: a valid system preset shows that preset's levels, and the first drag saves
 * that curve with the moved band changed (the preset becomes "Personalizzato"); otherwise the saved custom levels
 * mapped onto the device's bands (see [equalizerShownLevels]).
 *
 * @param nav app navigation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerScreen(nav: AppNavigator) {
    val container = LocalAppContainer.current
    val viewModel = viewModel { EqualizerViewModel(container) }
    val device by viewModel.device.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()

    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(notice) {
        val message = notice ?: return@LaunchedEffect
        snackbar.showMessage(scope, resources.getString(message))
        viewModel.noticeShown()
    }

    val title = stringResource(R.string.audio_equalizer_title)
    val currentDevice = device
    val currentSettings = settings
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { SettingsBackButton(onBack = nav::back) },
                actions = {
                    if (currentDevice is EqualizerDeviceState.Ready && currentSettings != null) {
                        TextButton(
                            onClick = { viewModel.update(R.string.audio_eq_reset_done) { it.resetEqualizer() } },
                        ) {
                            Text(stringResource(R.string.audio_eq_reset))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        when {
            currentDevice is EqualizerDeviceState.Unavailable -> EmptyState(
                icon = Icons.Rounded.Equalizer,
                title = stringResource(R.string.audio_eq_unavailable_title),
                message = stringResource(R.string.audio_eq_unavailable_message),
                actionLabel = stringResource(R.string.audio_eq_retry),
                onAction = viewModel::retry,
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
            )
            currentDevice is EqualizerDeviceState.Ready && currentSettings != null -> EqualizerContent(
                info = currentDevice.info,
                settings = currentSettings,
                topPadding = padding.calculateTopPadding(),
                onUpdate = { write -> viewModel.update(write = write) },
            )
            else -> LoadingState(modifier = Modifier.padding(top = padding.calculateTopPadding()))
        }
    }
}

@Composable
private fun EqualizerContent(
    info: EqualizerInfo,
    settings: AppSettings,
    topPadding: Dp,
    onUpdate: SettingsUpdate,
) {
    val enabled = settings.eqEnabled
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .verticalScroll(rememberScrollState())
            .padding(top = topPadding, bottom = LocalBottomContentPadding.current + 24.dp),
    ) {
        Surface(
            shape = SettingsCardShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                SettingsSwitchRow(
                    title = stringResource(R.string.audio_eq_enable),
                    subtitle = stringResource(R.string.audio_eq_enable_summary),
                    icon = Icons.Rounded.Equalizer,
                    checked = enabled,
                    onCheckedChange = { checked -> onUpdate { it.setEqEnabled(checked) } },
                )
            }
        }

        if (info.presetNames.isNotEmpty()) {
            SettingsSection(title = stringResource(R.string.audio_eq_presets)) {
                EqualizerPresetChips(
                    presetNames = info.presetNames,
                    selected = equalizerSelectedPreset(settings.eqPreset, info),
                    enabled = enabled,
                    onSelect = { preset -> onUpdate { it.setEqPreset(preset) } },
                )
            }
        }

        SettingsSection(
            title = stringResource(R.string.audio_eq_bands),
            footer = stringResource(R.string.audio_eq_bands_footer),
        ) {
            EqualizerBands(
                info = info,
                savedLevels = equalizerShownLevels(settings.eqPreset, settings.eqBandLevels, info),
                enabled = enabled,
                onCommit = { levels -> onUpdate { it.setEqBandLevels(levels) } },
            )
        }

        if (info.bassBoostSupported) {
            SettingsSection(title = stringResource(R.string.audio_eq_bass)) {
                EqualizerBassBoost(
                    saved = settings.bassBoost,
                    enabled = enabled,
                    onCommit = { strength -> onUpdate { it.setBassBoost(strength) } },
                )
            }
        }
    }
}

/** "Personalizzato" followed by the device's presets, in one sideways-scrolling row; the selected one is checked. */
@Composable
private fun EqualizerPresetChips(
    presetNames: List<String>,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    val custom = stringResource(R.string.audio_eq_custom)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        EqualizerPresetChip(
            label = custom,
            selected = selected == EQ_PRESET_CUSTOM,
            enabled = enabled,
            onClick = { if (selected != EQ_PRESET_CUSTOM) onSelect(EQ_PRESET_CUSTOM) },
        )
        presetNames.forEachIndexed { index, name ->
            EqualizerPresetChip(
                label = name.trim().ifEmpty { stringResource(R.string.audio_eq_preset_fallback, index + 1) },
                selected = selected == index,
                enabled = enabled,
                onClick = { if (selected != index) onSelect(index) },
            )
        }
    }
}

@Composable
private fun EqualizerPresetChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text = label, maxLines = 1) },
        enabled = enabled,
        leadingIcon = if (selected) {
            {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            }
        } else {
            null
        },
    )
}

/**
 * One vertical slider per device band: the level on top, the frequency below. The moved band follows the finger
 * locally; on release the whole curve on screen (with that band changed) is saved, and it stays shown until the
 * settings report it.
 */
@Composable
private fun EqualizerBands(
    info: EqualizerInfo,
    savedLevels: List<Int>,
    enabled: Boolean,
    onCommit: (List<Int>) -> Unit,
) {
    val range = remember(info) { equalizerSliderRange(info) }
    val sliderRange = range.first.toFloat()..range.last.toFloat()
    // The band being dragged and its finger position; null otherwise.
    var drag by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    // Curve written on release, shown until the saved curve changes.
    var committed by remember { mutableStateOf<List<Int>?>(null) }
    LaunchedEffect(savedLevels) { committed = null }

    val base = committed?.takeIf { it.size == savedLevels.size } ?: savedLevels
    val latestBase by rememberUpdatedState(base)
    val latestOnCommit by rememberUpdatedState(onCommit)
    if (base.isEmpty()) return

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 12.dp),
    ) {
        val bandWidth = (maxWidth / base.size).coerceAtLeast(EqualizerMinBandWidth)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            base.forEachIndexed { band, savedLevel ->
                val dragged = drag?.takeIf { it.first == band }?.second
                val shownLevel = dragged?.let { equalizerSliderToMillibels(it, range) } ?: savedLevel
                val frequency = equalizerFrequencyLabel(info.centerFrequenciesHz.getOrNull(band) ?: 0)
                val levelText = equalizerLevelLabel(shownLevel)
                EqualizerBand(
                    width = bandWidth,
                    value = dragged ?: savedLevel.toFloat(),
                    valueRange = sliderRange,
                    levelText = levelText,
                    frequencyText = frequency,
                    description = stringResource(R.string.audio_eq_band_description, frequency),
                    enabled = enabled,
                    onValueChange = { drag = band to it },
                    onValueChangeFinished = {
                        val moved = drag
                        drag = null
                        if (moved != null) {
                            val curve = latestBase
                            val levels = equalizerLevelsAfterMove(
                                shown = curve,
                                band = moved.first,
                                levelMb = equalizerSliderToMillibels(moved.second, range),
                                range = range,
                            )
                            if (levels != curve) {
                                committed = levels
                                latestOnCommit(levels)
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun EqualizerBand(
    width: Dp,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    levelText: String,
    frequencyText: String,
    description: String,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.width(width),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = levelText,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = if (enabled) colors.primary else colors.onSurfaceVariant,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        EqualizerVerticalSlider(
            value = value.coerceIn(valueRange),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            enabled = enabled,
            modifier = Modifier
                .height(EqualizerSliderLength)
                .semantics {
                    contentDescription = description
                    stateDescription = levelText
                },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = frequencyText,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * A Material slider turned upright: the minimum at the bottom, the maximum at the top. [modifier] must give it a
 * bounded height (the track length); its width is the slider's own thickness.
 *
 * The slider is measured with the constraints swapped and rotated by 270° around its top-left corner, after being
 * placed one length to the left, so it ends up exactly inside the reported (thickness × length) box. Touches follow
 * the rotation (the graphics layer transforms pointer input).
 */
@Composable
private fun EqualizerVerticalSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange,
        enabled = enabled,
        modifier = modifier
            .graphicsLayer {
                rotationZ = 270f
                transformOrigin = TransformOrigin(0f, 0f)
            }
            .layout { measurable, constraints ->
                val placeable = measurable.measure(
                    Constraints(
                        minWidth = constraints.minHeight,
                        maxWidth = constraints.maxHeight,
                        minHeight = 0,
                        maxHeight = constraints.maxWidth,
                    ),
                )
                layout(placeable.height, placeable.width) {
                    placeable.place(-placeable.width, 0)
                }
            },
    )
}

/** "Potenziamento bassi": 0..100 %, saved on release. */
@Composable
private fun EqualizerBassBoost(saved: Int, enabled: Boolean, onCommit: (Int) -> Unit) {
    var dragValue by remember { mutableStateOf<Float?>(null) }
    var committed by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(saved) { committed = null }
    val latestOnCommit by rememberUpdatedState(onCommit)

    val shownStrength = dragValue?.let(::equalizerSliderToBassBoost) ?: committed ?: saved.coerceIn(0, BASS_BOOST_MAX)
    val percentText = stringResource(R.string.audio_eq_bass_percent, equalizerBassBoostPercent(shownStrength))
    val title = stringResource(R.string.audio_eq_bass_boost)
    val colors = MaterialTheme.colorScheme

    Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsIcon(icon = Icons.Rounded.Speaker)
            Spacer(Modifier.width(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = percentText,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = if (enabled) colors.primary else colors.onSurfaceVariant,
            )
        }
        Slider(
            value = dragValue ?: shownStrength.toFloat(),
            onValueChange = { dragValue = it },
            onValueChangeFinished = {
                val value = dragValue
                dragValue = null
                if (value != null) {
                    val strength = equalizerSliderToBassBoost(value)
                    committed = strength
                    latestOnCommit(strength)
                }
            },
            valueRange = 0f..BASS_BOOST_MAX.toFloat(),
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 56.dp)
                .semantics {
                    contentDescription = title
                    stateDescription = percentText
                },
        )
    }
}
