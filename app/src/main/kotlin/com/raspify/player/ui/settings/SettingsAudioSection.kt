package com.raspify.player.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raspify.player.R
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.REPLAY_GAIN_PREAMP_MAX_DB
import com.raspify.player.data.prefs.REPLAY_GAIN_PREAMP_MIN_DB
import com.raspify.player.data.prefs.ReplayGainMode
import com.raspify.player.ui.navigation.AppNavigator
import java.util.Locale

/** Alpha of the texts of a disabled slider row (same as the other settings rows). */
private const val AUDIO_DISABLED_ALPHA = 0.38f

/**
 * Settings → "Audio": ReplayGain mode (Disattivato / Traccia / Album / Auto), preamp −6…+6 dB, fade
 * duration 0 (off) … 12 s, "Non sfumare tra brani dello stesso album" and the "Equalizzatore" entry
 * ([AppNavigator.openEqualizer]).
 *
 * Sliders keep their position locally while the finger moves and save once on release, so the playback service
 * (which applies every change live) is not flooded with writes.
 *
 * @param settings the current settings.
 * @param onUpdate saves a change, e.g. `onUpdate { it.setReplayGainMode(ReplayGainMode.AUTO) }`.
 * @param nav app navigation.
 */
@Composable
fun SettingsAudioSection(settings: AppSettings, onUpdate: SettingsUpdate, nav: AppNavigator) {
    var modeDialogOpen by rememberSaveable { mutableStateOf(false) }
    val replayGainOn = settings.replayGainMode != ReplayGainMode.OFF
    val fadeSeconds = audioFadeSeconds(settings.fadeDurationMs)

    SettingsSection(
        title = stringResource(R.string.audio_section_title),
        footer = stringResource(R.string.audio_section_footer),
    ) {
        SettingsRow(
            title = stringResource(R.string.audio_replaygain_title),
            icon = Icons.Rounded.GraphicEq,
            subtitle = replayGainModeLabel(settings.replayGainMode),
            onClick = { modeDialogOpen = true },
            trailing = { AudioChevron() },
        )
        AudioSliderRow(
            title = stringResource(R.string.audio_preamp_title),
            subtitle = stringResource(R.string.audio_preamp_summary),
            icon = Icons.Rounded.Tune,
            savedValue = audioPreampToSlider(settings.replayGainPreampDb),
            valueRange = REPLAY_GAIN_PREAMP_MIN_DB..REPLAY_GAIN_PREAMP_MAX_DB,
            steps = AUDIO_PREAMP_SLIDER_STEPS,
            enabled = replayGainOn,
            valueLabel = { audioPreampLabel(it) },
            onCommit = { value ->
                val db = audioPreampFromSlider(value)
                onUpdate { it.setReplayGainPreampDb(db) }
            },
        )
        val fadeOffLabel = stringResource(R.string.audio_fade_off)
        val fadeSecondsTemplate = stringResource(R.string.audio_fade_seconds)
        AudioSliderRow(
            title = stringResource(R.string.audio_fade_title),
            subtitle = stringResource(R.string.audio_fade_summary),
            icon = Icons.Rounded.Waves,
            savedValue = fadeSeconds.toFloat(),
            valueRange = 0f..AUDIO_FADE_MAX_SECONDS.toFloat(),
            steps = AUDIO_FADE_SLIDER_STEPS,
            enabled = true,
            valueLabel = { value ->
                val seconds = audioFadeFromSlider(value) / AUDIO_FADE_STEP_MS
                if (seconds == 0) fadeOffLabel else String.format(Locale.ROOT, fadeSecondsTemplate, seconds)
            },
            onCommit = { value ->
                val ms = audioFadeFromSlider(value)
                onUpdate { it.setFadeDurationMs(ms) }
            },
        )
        SettingsSwitchRow(
            title = stringResource(R.string.audio_fade_same_album),
            subtitle = stringResource(R.string.audio_fade_same_album_summary),
            icon = Icons.Rounded.Album,
            checked = settings.fadeSkipSameAlbum,
            enabled = fadeSeconds > 0,
            onCheckedChange = { checked -> onUpdate { it.setFadeSkipSameAlbum(checked) } },
        )
        SettingsRow(
            title = stringResource(R.string.audio_equalizer_title),
            icon = Icons.Rounded.Equalizer,
            subtitle = stringResource(
                if (settings.eqEnabled) R.string.audio_equalizer_on else R.string.audio_equalizer_off,
            ),
            onClick = nav::openEqualizer,
            trailing = { AudioChevron() },
        )
    }

    if (modeDialogOpen) {
        ReplayGainModeDialog(
            current = settings.replayGainMode,
            onSelect = { mode ->
                modeDialogOpen = false
                if (mode != settings.replayGainMode) onUpdate { it.setReplayGainMode(mode) }
            },
            onDismiss = { modeDialogOpen = false },
        )
    }
}

/** "Disattivato", "Traccia", "Album", "Auto". */
@Composable
private fun replayGainModeLabel(mode: ReplayGainMode): String = stringResource(
    when (mode) {
        ReplayGainMode.OFF -> R.string.audio_replaygain_off
        ReplayGainMode.TRACK -> R.string.audio_replaygain_track
        ReplayGainMode.ALBUM -> R.string.audio_replaygain_album
        ReplayGainMode.AUTO -> R.string.audio_replaygain_auto
    },
)

/** One line explaining a ReplayGain mode, shown under its name in the picker. */
@Composable
private fun replayGainModeSummary(mode: ReplayGainMode): String = stringResource(
    when (mode) {
        ReplayGainMode.OFF -> R.string.audio_replaygain_off_summary
        ReplayGainMode.TRACK -> R.string.audio_replaygain_track_summary
        ReplayGainMode.ALBUM -> R.string.audio_replaygain_album_summary
        ReplayGainMode.AUTO -> R.string.audio_replaygain_auto_summary
    },
)

/** Picks a ReplayGain mode; choosing calls [onSelect] (the caller saves it and closes the dialog). */
@Composable
private fun ReplayGainModeDialog(
    current: ReplayGainMode,
    onSelect: (ReplayGainMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Rounded.GraphicEq, contentDescription = null) },
        title = { Text(stringResource(R.string.audio_replaygain_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.audio_replaygain_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Column(modifier = Modifier.selectableGroup()) {
                    ReplayGainMode.entries.forEach { mode ->
                        ReplayGainModeRow(
                            mode = mode,
                            selected = mode == current,
                            onClick = { onSelect(mode) },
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
private fun ReplayGainModeRow(mode: ReplayGainMode, selected: Boolean, onClick: () -> Unit) {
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
                text = replayGainModeLabel(mode),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = replayGainModeSummary(mode),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * A settings row with a slider under its title: icon badge, title, explanation and the current value on the right,
 * then the slider. The position follows the finger locally and [onCommit] runs once on release; the committed value
 * stays on screen until the saved value ([savedValue]) changes, so the thumb never jumps back while DataStore saves.
 */
@Composable
private fun AudioSliderRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    savedValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    valueLabel: (Float) -> String,
    onCommit: (Float) -> Unit,
) {
    // Finger position while dragging; null otherwise.
    var dragValue by remember { mutableStateOf<Float?>(null) }
    // Value written on release, shown until the settings report a new value.
    var committedValue by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(savedValue) { committedValue = null }
    val latestOnCommit by rememberUpdatedState(onCommit)

    val shown = (dragValue ?: committedValue ?: savedValue).coerceIn(valueRange)
    val label = valueLabel(shown)
    val alpha = if (enabled) 1f else AUDIO_DISABLED_ALPHA
    val colors = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsIcon(icon = icon, tint = colors.primary.copy(alpha = alpha))
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface.copy(alpha = alpha),
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant.copy(alpha = alpha),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = colors.primary.copy(alpha = alpha),
            )
        }
        Slider(
            value = shown,
            onValueChange = { dragValue = it },
            onValueChangeFinished = {
                val value = dragValue
                dragValue = null
                if (value != null) {
                    committedValue = value
                    latestOnCommit(value)
                }
            },
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 56.dp)
                .semantics {
                    contentDescription = title
                    stateDescription = label
                },
        )
    }
}

@Composable
private fun AudioChevron() {
    Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
