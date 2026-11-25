package com.raspify.player.ui.settings

import com.raspify.player.data.prefs.HomeSectionKind
import com.raspify.player.data.prefs.HomeSectionKind.DOWNLOADED
import com.raspify.player.data.prefs.HomeSectionKind.NEWEST
import com.raspify.player.data.prefs.HomeSectionKind.PLAYLISTS
import com.raspify.player.data.prefs.HomeSectionKind.QUICK_ACTIONS
import com.raspify.player.data.prefs.HomeSectionKind.RADIO
import com.raspify.player.data.prefs.HomeSectionSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class HomeCustomizeOrderTest {

    private val defaults = HomeSectionSetting.DEFAULTS

    private fun List<HomeSectionSetting>.kinds() = map { it.section }

    @Test
    fun moveDownShiftsTheOthersUp() {
        val moved = homeCustomizeMove(defaults, from = QUICK_ACTIONS, to = RADIO)
        assertEquals(listOf(DOWNLOADED, RADIO, QUICK_ACTIONS, NEWEST), moved.kinds().take(4))
        assertEquals(defaults.size, moved.size)
    }

    @Test
    fun moveUpShiftsTheOthersDown() {
        val moved = homeCustomizeMove(defaults, from = PLAYLISTS, to = QUICK_ACTIONS)
        assertEquals(PLAYLISTS, moved.first().section)
        assertEquals(QUICK_ACTIONS, moved[1].section)
        assertEquals(defaults.kinds().toSet(), moved.kinds().toSet())
    }

    @Test
    fun moveKeepsTheSwitches() {
        val start = homeCustomizeSetEnabled(defaults, RADIO, enabled = false)
        val moved = homeCustomizeMove(start, from = RADIO, to = QUICK_ACTIONS)
        assertEquals(HomeSectionSetting(RADIO, enabled = false), moved.first())
    }

    @Test
    fun invalidMovesLeaveTheListAlone() {
        assertSame(defaults, homeCustomizeMove(defaults, NEWEST, NEWEST))
        assertSame(defaults, homeCustomizeMoveAt(defaults, -1, 2))
        assertSame(defaults, homeCustomizeMoveAt(defaults, 0, defaults.size))
        val partial = defaults.filter { it.section != RADIO }
        assertSame(partial, homeCustomizeMove(partial, RADIO, NEWEST))
    }

    @Test
    fun moveAtByOne() {
        val down = homeCustomizeMoveAt(defaults, 0, 1)
        assertEquals(listOf(DOWNLOADED, QUICK_ACTIONS), down.kinds().take(2))
        val up = homeCustomizeMoveAt(down, 1, 0)
        assertEquals(defaults, up)
    }

    @Test
    fun setEnabledTouchesOnlyThatSection() {
        val off = homeCustomizeSetEnabled(defaults, DOWNLOADED, enabled = false)
        assertEquals(defaults.kinds(), off.kinds())
        assertEquals(listOf(DOWNLOADED), off.filterNot { it.enabled }.kinds())
        assertEquals(defaults, homeCustomizeSetEnabled(off, DOWNLOADED, enabled = true))
    }

    @Test
    fun rowKeysMapBackToKinds() {
        for (kind in HomeSectionKind.entries) assertEquals(kind, homeCustomizeKindOf(kind.name))
        assertNull(homeCustomizeKindOf("customize_intro"))
        assertNull(homeCustomizeKindOf(null))
        assertNull(homeCustomizeKindOf(42))
    }
}
