package com.raspify.player.ui.components

import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raspify.player.R
import com.raspify.player.core.model.SourceKind
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.navigation.LocalAppContainer
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Pill-shaped chip showing the active music source ("Questo dispositivo", "Navidrome casa"...). Tapping
 * it opens a menu listing every configured source with a check on the active one; picking another
 * source makes it active (`SettingsRepository.setActiveSource`), and the last entry, "Gestisci sorgenti",
 * opens the settings. Every screen observing `sources.active` reloads by itself.
 *
 * @param nav used for "Gestisci sorgenti" ([AppNavigator.openSettings]).
 * @param modifier extra modifiers.
 */
@Composable
fun SourceSwitcher(
    nav: AppNavigator,
    modifier: Modifier = Modifier,
) {
    val container = LocalAppContainer.current
    val sources by container.sources.sources.collectAsStateWithLifecycle()
    val active by container.sources.active.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    val chipDescription = stringResource(R.string.ui_source_switcher_description, active.name)

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { contentDescription = chipDescription },
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .padding(start = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = sourceIcon(active.kind),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = active.name,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 200.dp),
                )
                Icon(imageVector = Icons.Rounded.ArrowDropDown, contentDescription = null)
            }
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            sources.forEach { source ->
                val selected = source.id == active.id
                DropdownMenuItem(
                    text = {
                        Text(text = source.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    onClick = {
                        expanded = false
                        if (!selected) {
                            // App scope: the write must survive this composable leaving the screen. It has
                            // no exception handler, so a failed DataStore write must not escape (crash).
                            container.appScope.launch {
                                try {
                                    container.settings.setActiveSource(source.id)
                                } catch (e: IOException) {
                                    Log.w(TAG, "Unable to switch to source ${source.id}", e)
                                }
                            }
                        }
                    },
                    leadingIcon = { Icon(imageVector = sourceIcon(source.kind), contentDescription = null) },
                    trailingIcon = if (selected) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = stringResource(R.string.ui_source_selected),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else {
                        null
                    },
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ui_source_manage)) },
                onClick = {
                    expanded = false
                    nav.openSettings()
                },
                leadingIcon = { Icon(imageVector = Icons.Rounded.Settings, contentDescription = null) },
            )
        }
    }
}

private const val TAG = "SourceSwitcher"

private fun sourceIcon(kind: SourceKind): ImageVector = when (kind) {
    SourceKind.LOCAL -> Icons.Rounded.PhoneAndroid
    SourceKind.SUBSONIC -> Icons.Rounded.Dns
}
