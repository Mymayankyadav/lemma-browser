// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TabPreferencesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun defaultsAreFourteenDaysNeverAndBothTogglesOn() {
        val preferences = TabPreferenceFile(folder.root.resolve("tab-preferences")).read()

        assertEquals(14, preferences.inactiveTabsDays)
        assertNull(preferences.closeTabsAfter)
        assertTrue(preferences.lockPrivateTabs)
        assertTrue(preferences.tabGroupsEnabled)
    }

    @Test fun storesEveryInactiveDaysOptionAndReadsChangesFromAnotherInstance() {
        val path = folder.root.resolve("tab-preferences")
        val personal = TabPreferenceFile(path)
        val privateProcess = TabPreferenceFile(path)
        for (days in listOf(7, 14, 21, 30)) {
            personal.set(TabPreferences.INACTIVE_TABS_DAYS, days.toString())
            assertEquals(days, privateProcess.read().inactiveTabsDays)
        }

        personal.set(TabPreferences.INACTIVE_TABS_DAYS, TabPreferences.NEVER)
        personal.set(TabPreferences.LOCK_PRIVATE_TABS, "false")
        privateProcess.set(TabPreferences.TAB_GROUPS_ENABLED, "false")
        privateProcess.set(TabPreferences.CLOSE_TABS_AFTER, "14")
        val latest = personal.read()
        assertNull(latest.inactiveTabsDays)
        assertEquals(14, latest.closeTabsAfter)
        assertFalse(latest.lockPrivateTabs)
        assertFalse(latest.tabGroupsEnabled)
    }

    @Test fun invalidStoredValuesFallBackToDefaults() {
        val preferences = TabPreferenceFile(folder.root.resolve("tab-preferences"))
        preferences.set(TabPreferences.INACTIVE_TABS_DAYS, "1")
        preferences.set(TabPreferences.CLOSE_TABS_AFTER, "-8")
        preferences.set(TabPreferences.LOCK_PRIVATE_TABS, "broken")
        preferences.set(TabPreferences.TAB_GROUPS_ENABLED, "broken")

        val values = preferences.read()
        assertEquals(14, values.inactiveTabsDays)
        assertNull(values.closeTabsAfter)
        assertTrue(values.lockPrivateTabs)
        assertTrue(values.tabGroupsEnabled)
    }
}
