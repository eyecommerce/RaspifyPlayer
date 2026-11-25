package com.raspify.player.ui.settings

import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.data.prefs.HomeSectionSetting

/*
 * The list edits of "Personalizza Home" (pure functions, unit tested). The repository normalizes what it stores
 * (duplicates dropped, missing sections appended); these keep the screen's own copy consistent in the meantime.
 */

/**
 * Moves the section [from] to the place of the section [to] (the others shift by one), as a drag over a row does.
 * Unknown kinds or a move onto itself leave the list unchanged.
 */
internal fun homeCustomizeMove(
    sections: List<HomeSectionSetting>,
    from: HomeSectionKind,
    to: HomeSectionKind,
): List<HomeSectionSetting> {
    val fromIndex = sections.indexOfFirst { it.section == from }
    val toIndex = sections.indexOfFirst { it.section == to }
    return homeCustomizeMoveAt(sections, fromIndex, toIndex)
}

/** Moves the entry at [fromIndex] to [toIndex]; out-of-range indexes leave the list unchanged. */
internal fun homeCustomizeMoveAt(
    sections: List<HomeSectionSetting>,
    fromIndex: Int,
    toIndex: Int,
): List<HomeSectionSetting> {
    if (fromIndex !in sections.indices || toIndex !in sections.indices || fromIndex == toIndex) return sections
    return sections.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
}

/** Switches the section [kind] on or off, keeping its place. */
internal fun homeCustomizeSetEnabled(
    sections: List<HomeSectionSetting>,
    kind: HomeSectionKind,
    enabled: Boolean,
): List<HomeSectionSetting> = sections.map { if (it.section == kind) it.copy(enabled = enabled) else it }

/** The section kind behind a row key of the reorderable list ([HomeSectionKind.name]); null for other rows. */
internal fun homeCustomizeKindOf(key: Any?): HomeSectionKind? =
    (key as? String)?.let { name -> HomeSectionKind.entries.firstOrNull { it.name == name } }
