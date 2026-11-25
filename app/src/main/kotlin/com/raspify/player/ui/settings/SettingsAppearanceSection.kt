package com.raspify.player.ui.settings

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raspify.player.R
import com.raspify.player.data.prefs.AccentColor
import com.raspify.player.data.prefs.AlbumGridSize
import com.raspify.player.data.prefs.AppSettings
import com.raspify.player.data.prefs.LibraryViewMode
import com.raspify.player.data.prefs.NowPlayingStyle
import com.raspify.player.data.prefs.StartTab
import com.raspify.player.data.prefs.ThemeMode
import com.raspify.player.ui.navigation.AppNavigator
import com.raspify.player.ui.theme.AccentPalette
import com.raspify.player.ui.theme.LocalDarkTheme
import com.raspify.player.ui.theme.NightBackground

/**
 * Settings → "Aspetto": theme (dark, light, system, with previews), the accent color
 * (seven swatches; Material You wins while it is on), Material You, artwork colors, the cover size of the album and
 * playlist grids (with previews), the Now Playing style (with small previews), the tab the app opens on, and the entry
 * to "Personalizza Home" ([AppNavigator.openHomeCustomize]).
 *
 * @param settings the current settings.
 * @param onUpdate saves a change.
 * @param nav app navigation.
 */
@Composable
fun SettingsAppearanceSection(settings: AppSettings, onUpdate: SettingsUpdate, nav: AppNavigator) {
    // Material You exists from Android 12 (API 31) only.
    val dynamicAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val dynamicActive = dynamicAvailable && settings.dynamicColor
    SettingsSection(title = stringResource(R.string.settings_section_appearance)) {
        SettingsRow(
            title = stringResource(R.string.settings_theme),
            icon = Icons.Rounded.DarkMode,
        )
        ThemeModePicker(
            selected = settings.themeMode,
            onSelect = { mode -> onUpdate { it.setThemeMode(mode) } },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )

        SettingsRow(
            title = stringResource(R.string.custom_accent),
            icon = Icons.Rounded.ColorLens,
            subtitle = if (dynamicActive) {
                stringResource(R.string.custom_accent_dynamic_note)
            } else {
                stringResource(settings.accentColor.labelRes())
            },
        )
        AccentPicker(
            selected = settings.accentColor,
            dimmed = dynamicActive,
            onSelect = { accent -> onUpdate { it.setAccentColor(accent) } },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )
        if (dynamicAvailable) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_dynamic_color),
                subtitle = stringResource(R.string.settings_dynamic_color_summary),
                icon = Icons.Rounded.Wallpaper,
                checked = settings.dynamicColor,
                onCheckedChange = { enabled -> onUpdate { it.setDynamicColor(enabled) } },
            )
        }
        SettingsSwitchRow(
            title = stringResource(R.string.settings_artwork_colors),
            subtitle = stringResource(R.string.settings_artwork_colors_summary),
            icon = Icons.Rounded.Palette,
            checked = settings.artworkTheming,
            onCheckedChange = { enabled -> onUpdate { it.setArtworkTheming(enabled) } },
        )

        SettingsRow(
            title = stringResource(R.string.custom_grid_size),
            subtitle = stringResource(R.string.custom_grid_size_summary),
            icon = Icons.Rounded.GridView,
        )
        OptionTiles(
            options = GridSizes,
            selected = settings.albumGridSize,
            label = { stringResource(it.labelRes()) },
            onSelect = { size -> onUpdate { it.setAlbumGridSize(size) } },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        ) { size, accent -> GridPreview(columns = size.previewColumns(), accent = accent) }

        SettingsRow(
            title = stringResource(R.string.custom_now_playing_style),
            icon = Icons.Rounded.PlayCircle,
        )
        OptionTiles(
            options = NowPlayingStyles,
            selected = settings.nowPlayingStyle,
            label = { stringResource(it.labelRes()) },
            onSelect = { style -> onUpdate { it.setNowPlayingStyle(style) } },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        ) { style, accent -> NowPlayingPreview(style = style, accent = accent) }

        StartTabRow(
            selected = settings.startTab,
            onSelect = { tab -> onUpdate { it.setStartTab(tab) } },
        )
        SettingsSwitchRow(
            title = stringResource(R.string.custom_auto_album_list),
            subtitle = stringResource(R.string.custom_auto_album_list_summary),
            icon = Icons.Rounded.DirectionsCar,
            checked = settings.autoAlbumViewMode == LibraryViewMode.LIST,
            onCheckedChange = { asList ->
                onUpdate { it.setAutoAlbumViewMode(if (asList) LibraryViewMode.LIST else LibraryViewMode.GRID) }
            },
        )
        SettingsRow(
            title = stringResource(R.string.custom_home_title),
            subtitle = stringResource(R.string.custom_home_summary),
            icon = Icons.Rounded.Dashboard,
            onClick = nav::openHomeCustomize,
            trailing = {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
    }
}

// ---- Theme ----

/** The theme modes, in the order they are offered. */
private val ThemeModes = listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM)

@StringRes
private fun ThemeMode.labelRes(): Int = when (this) {
    ThemeMode.DARK -> R.string.settings_theme_dark
    ThemeMode.LIGHT -> R.string.settings_theme_light
    ThemeMode.SYSTEM -> R.string.settings_theme_system
}

/** Three tiles previewing the dark, light and "follow the system" looks; the selected one is ringed. */
@Composable
private fun ThemeModePicker(
    selected: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    OptionTiles(
        options = ThemeModes,
        selected = selected,
        label = { stringResource(it.labelRes()) },
        onSelect = onSelect,
        modifier = modifier,
        previewAspectRatio = 0.8f,
    ) { mode, accent -> ThemePreview(mode = mode, accent = accent) }
}

/**
 * A row of equally wide, selectable tiles: a preview drawn by [preview] (given the option and the accent color) in a
 * ring that turns accent-colored when selected, and the option's label below. Announced as a radio group.
 */
@Composable
private fun <T> OptionTiles(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    previewAspectRatio: Float = 1f,
    preview: @Composable BoxScope.(option: T, accent: Color) -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        options.forEach { option ->
            OptionTile(
                label = label(option),
                selected = option == selected,
                onClick = { if (option != selected) onSelect(option) },
                previewAspectRatio = previewAspectRatio,
                modifier = Modifier.weight(1f),
            ) { accent -> preview(option, accent) }
        }
    }
}

@Composable
private fun OptionTile(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    previewAspectRatio: Float,
    modifier: Modifier = Modifier,
    preview: @Composable BoxScope.(accent: Color) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ringColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.outlineVariant,
        label = "optionTileRing",
    )
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(previewAspectRatio)
                .border(width = if (selected) 2.dp else 1.dp, color = ringColor, shape = RoundedCornerShape(16.dp))
                .padding(5.dp)
                .clip(RoundedCornerShape(11.dp)),
        ) {
            preview(colors.primary)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) colors.primary else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Colors of the miniature screens drawn by the previews: the brand dark and light looks. */
private class PreviewPalette(val background: Color, val surface: Color, val content: Color)

private val DarkPreview = PreviewPalette(
    background = NightBackground,
    surface = Color(0xFF1E2027),
    content = Color(0xFFE7E8EE),
)

private val LightPreview = PreviewPalette(
    background = Color(0xFFFAFAFC),
    surface = Color(0xFFE2E2E8),
    content = Color(0xFF1A1B20),
)

/** The right part of a tile, cut diagonally: the light half of the "Sistema" preview. */
private val DiagonalHalfShape = GenericShape { size, _ ->
    moveTo(size.width * 0.62f, 0f)
    lineTo(size.width, 0f)
    lineTo(size.width, size.height)
    lineTo(size.width * 0.38f, size.height)
    close()
}

@Composable
private fun BoxScope.ThemePreview(mode: ThemeMode, accent: Color) {
    when (mode) {
        ThemeMode.DARK -> MiniScreen(palette = DarkPreview, accent = accent, modifier = Modifier.matchParentSize())
        ThemeMode.LIGHT -> MiniScreen(palette = LightPreview, accent = accent, modifier = Modifier.matchParentSize())
        ThemeMode.SYSTEM -> {
            MiniScreen(palette = DarkPreview, accent = accent, modifier = Modifier.matchParentSize())
            MiniScreen(
                palette = LightPreview,
                accent = accent,
                modifier = Modifier
                    .matchParentSize()
                    .clip(DiagonalHalfShape),
            )
        }
    }
}

/** A miniature app screen: a cover with an accent gradient, two lines of text and a mini player. */
@Composable
private fun MiniScreen(
    palette: PreviewPalette,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val coverBrush = remember(accent, palette) {
        Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.35f).compositeOver(palette.background)))
    }
    Column(
        modifier = modifier
            .background(palette.background)
            .padding(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(coverBrush),
        )
        Spacer(Modifier.height(8.dp))
        PreviewLine(color = palette.content.copy(alpha = 0.9f), widthFraction = 0.8f)
        Spacer(Modifier.height(4.dp))
        PreviewLine(color = palette.content.copy(alpha = 0.45f), widthFraction = 0.55f)
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(palette.surface),
        )
    }
}

@Composable
private fun PreviewLine(color: Color, widthFraction: Float, height: Dp = 5.dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth(widthFraction)
            .height(height)
            .clip(CircleShape)
            .background(color),
    )
}

// ---- Accent ----

@StringRes
private fun AccentColor.labelRes(): Int = when (this) {
    AccentColor.RASPBERRY -> R.string.custom_accent_raspberry
    AccentColor.OCEAN -> R.string.custom_accent_ocean
    AccentColor.EMERALD -> R.string.custom_accent_emerald
    AccentColor.SUNSET -> R.string.custom_accent_sunset
    AccentColor.VIOLET -> R.string.custom_accent_violet
    AccentColor.AMBER -> R.string.custom_accent_amber
    AccentColor.MONO -> R.string.custom_accent_mono
}

/**
 * The seven accent swatches, each in the color it gives the current theme (dark or light). The selected one is ringed
 * and checked. [dimmed] (Material You on) fades them: the choice is kept for when Material You is turned off.
 */
@Composable
private fun AccentPicker(
    selected: AccentColor,
    dimmed: Boolean,
    onSelect: (AccentColor) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDarkTheme.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (dimmed) 0.45f else 1f)
            .selectableGroup(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccentColor.entries.forEach { accent ->
            AccentSwatch(
                color = Color(AccentPalette.seed(accent, dark)),
                checkColor = Color(AccentPalette.bestContentColor(AccentPalette.seed(accent, dark))),
                label = stringResource(accent.labelRes()),
                selected = accent == selected,
                onClick = { if (accent != selected) onSelect(accent) },
            )
        }
    }
}

@Composable
private fun AccentSwatch(
    color: Color,
    checkColor: Color,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val ring by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
        label = "accentSwatchRing",
    )
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label }
            .border(width = 2.dp, color = ring, shape = CircleShape)
            .padding(5.dp)
            .clip(CircleShape)
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = checkColor,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// ---- Grid size ----

private val GridSizes = listOf(AlbumGridSize.SMALL, AlbumGridSize.MEDIUM, AlbumGridSize.LARGE)

@StringRes
private fun AlbumGridSize.labelRes(): Int = when (this) {
    AlbumGridSize.SMALL -> R.string.custom_grid_small
    AlbumGridSize.MEDIUM -> R.string.custom_grid_medium
    AlbumGridSize.LARGE -> R.string.custom_grid_large
}

/** Columns the preview draws: what each size gives on a phone (see `coverGridMinCellWidthDp`). */
private fun AlbumGridSize.previewColumns(): Int = when (this) {
    AlbumGridSize.SMALL -> 3
    AlbumGridSize.MEDIUM -> 2
    AlbumGridSize.LARGE -> 1
}

/** A miniature cover grid of [columns] columns (two rows, the second cut by the edge) on the dark background. */
@Composable
private fun BoxScope.GridPreview(columns: Int, accent: Color) {
    Column(
        modifier = Modifier
            .matchParentSize()
            .background(DarkPreview.background)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(2) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(columns) { column ->
                    val shade = (row * columns + column) % 3
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                lerp(accent, DarkPreview.surface, 0.25f + 0.25f * shade)
                                    .compositeOver(DarkPreview.background),
                            ),
                    )
                }
            }
        }
    }
}

// ---- Now Playing style ----

private val NowPlayingStyles = listOf(NowPlayingStyle.BLURRED, NowPlayingStyle.GRADIENT, NowPlayingStyle.MINIMAL)

@StringRes
private fun NowPlayingStyle.labelRes(): Int = when (this) {
    NowPlayingStyle.BLURRED -> R.string.custom_style_blurred
    NowPlayingStyle.GRADIENT -> R.string.custom_style_gradient
    NowPlayingStyle.MINIMAL -> R.string.custom_style_minimal
}

/** A miniature Now Playing (always dark): the style's backdrop, a cover, two lines and a play button. */
@Composable
private fun BoxScope.NowPlayingPreview(style: NowPlayingStyle, accent: Color) {
    val background = DarkPreview.background
    val backdrop = remember(style, accent) {
        when (style) {
            // Soft color blobs, as the blurred cover looks.
            NowPlayingStyle.BLURRED -> Brush.linearGradient(
                listOf(
                    accent.copy(alpha = 0.85f).compositeOver(background),
                    lerp(accent, Color(0xFF3A6EA5), 0.5f).copy(alpha = 0.6f).compositeOver(background),
                    background,
                ),
            )
            NowPlayingStyle.GRADIENT -> Brush.verticalGradient(
                listOf(lerp(background, accent, 0.45f), lerp(background, accent, 0.15f), background),
            )
            NowPlayingStyle.MINIMAL -> Brush.verticalGradient(listOf(DarkPreview.surface, background))
        }
    }
    Column(
        modifier = Modifier
            .matchParentSize()
            .background(backdrop)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.62f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(5.dp))
                .background(
                    Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.4f).compositeOver(background))),
                ),
        )
        Spacer(Modifier.height(6.dp))
        Column(modifier = Modifier.fillMaxWidth()) {
            PreviewLine(color = DarkPreview.content.copy(alpha = 0.9f), widthFraction = 0.7f, height = 4.dp)
            Spacer(Modifier.height(3.dp))
            PreviewLine(color = DarkPreview.content.copy(alpha = 0.45f), widthFraction = 0.45f, height = 4.dp)
        }
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(DarkPreview.content.copy(alpha = 0.9f)),
        )
    }
}

// ---- Start tab ----

private val StartTabs = listOf(StartTab.HOME, StartTab.ALBUMS, StartTab.ARTISTS, StartTab.PLAYLISTS)

@StringRes
private fun StartTab.labelRes(): Int = when (this) {
    StartTab.HOME -> R.string.ui_tab_home
    StartTab.ALBUMS -> R.string.ui_tab_albums
    StartTab.ARTISTS -> R.string.ui_tab_artists
    StartTab.PLAYLISTS -> R.string.ui_tab_playlists
}

/** "Scheda iniziale": the current tab as subtitle; tapping opens the list of the four tabs. */
@Composable
private fun StartTabRow(selected: StartTab, onSelect: (StartTab) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsRow(
            title = stringResource(R.string.custom_start_tab),
            subtitle = stringResource(selected.labelRes()),
            icon = Icons.Rounded.Home,
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Text(
                text = stringResource(R.string.custom_start_tab_dialog_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            StartTabs.forEach { tab ->
                val isSelected = tab == selected
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(tab.labelRes()),
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Unspecified,
                        )
                    },
                    onClick = {
                        expanded = false
                        if (!isSelected) onSelect(tab)
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}
