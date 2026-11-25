package com.raspify.player.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raspify.player.R
import com.raspify.player.data.prefs.SettingsRepository

/*
 * Building blocks shared by the settings screens: titled groups drawn as rounded cards, rows with a
 * tinted icon badge, switch rows and the back button of the top bars.
 */

/**
 * How a settings section saves a change: `onUpdate { it.setDownloadWifiOnly(true) }`. The write runs in the app
 * scope (it survives leaving the screen) and a failure shows "Impossibile salvare l'impostazione" instead of crashing
 * (see [SettingsViewModel.update]).
 */
typealias SettingsUpdate = (write: suspend (SettingsRepository) -> Unit) -> Unit

/** Shape of the grouped cards ([SettingsSection]) and of the cards in the server editor. */
internal val SettingsCardShape: Shape = RoundedCornerShape(24.dp)

/** Alpha applied to the texts of a disabled row. */
private const val DISABLED_ALPHA = 0.38f

/**
 * A titled group of settings: a small accent-colored heading, then [content] (usually [SettingsRow]s)
 * on one rounded card, then an optional explanatory [footer].
 *
 * @param title heading of the group (e.g. "Sorgenti").
 * @param modifier extra modifiers.
 * @param footer short explanation shown below the card.
 * @param content the rows of the group.
 */
@Composable
internal fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = 12.dp, top = 28.dp, bottom = 10.dp)
                .semantics { heading() },
        )
        Surface(
            shape = SettingsCardShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp), content = content)
        }
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
            )
        }
    }
}

/**
 * The round, softly tinted badge holding a setting's icon.
 *
 * @param icon the icon.
 * @param modifier extra modifiers.
 * @param tint icon color; the badge background is a translucent version of it.
 */
@Composable
internal fun SettingsIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .background(tint.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/**
 * A settings row: optional icon badge, title, optional subtitle and an optional trailing control.
 *
 * @param title main text.
 * @param modifier extra modifiers, applied before the row's padding (e.g. `Modifier.toggleable(...)` to
 *   make the whole row the touch target).
 * @param icon leading icon, drawn in a [SettingsIcon] badge; null for none.
 * @param iconTint color of the icon badge.
 * @param subtitle secondary text under the title.
 * @param subtitleColor color of [subtitle] (e.g. the error color for a warning).
 * @param enabled false draws the texts faded; it does not disable [onClick] or the trailing content.
 * @param onClick makes the whole row clickable; null for a static row.
 * @param onClickLabel accessibility label of the click action (e.g. "Modifica").
 * @param trailing controls at the end of the row (switch, radio button, buttons...).
 */
@Composable
internal fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    subtitle: String? = null,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val clickModifier = if (onClick != null) {
        Modifier.clickable(onClickLabel = onClickLabel, onClick = onClick)
    } else {
        Modifier
    }
    val alpha = if (enabled) 1f else DISABLED_ALPHA
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickModifier)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            SettingsIcon(icon = icon, tint = iconTint.copy(alpha = iconTint.alpha * alpha))
            Spacer(Modifier.width(16.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = subtitleColor.copy(alpha = subtitleColor.alpha * alpha),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

/**
 * A [SettingsRow] with a [Switch]: the whole row toggles the value and is announced as a switch.
 *
 * @param title main text.
 * @param checked current value.
 * @param onCheckedChange called with the new value.
 * @param modifier extra modifiers.
 * @param icon leading icon; null for none.
 * @param subtitle explanation under the title.
 * @param enabled false disables the row and the switch.
 */
@Composable
internal fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    SettingsRow(
        title = title,
        icon = icon,
        subtitle = subtitle,
        enabled = enabled,
        modifier = modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        trailing = {
            // The row handles the toggle (and its semantics); the switch only shows the value.
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        },
    )
}

/**
 * The "back" arrow of the settings top bars.
 *
 * @param onBack called on tap (usually `nav.back()`).
 */
@Composable
internal fun SettingsBackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_back),
        )
    }
}
