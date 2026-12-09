// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryTabActivityTest {
    @Test fun sameAddressReloadMakesOnlyTheUsedOldTabEligibleForRecentDeletion() {
        val now = 1_800_000_000_000L
        val old = now - 7_200_000L
        val times = mutableMapOf("reloaded" to old, "untouched" to old)
        val activity = LibraryTabActivity { times["reloaded"] = now }
        activity.locationChanged(valid = true)
        activity.loaded(success = true, valid = true)
        assertEquals(old, times["reloaded"])
        // Gecko reports a new successful load even when onLocation has the same address.
        activity.loaded(success = true, valid = true)
        val window = ClearDataRange.LAST_HOUR.window(now)
        assertEquals(setOf("reloaded"), times.filterValues { it in window }.keys)
        assertEquals(old, times["untouched"])
    }

    @Test fun failedLoadsAndRestorationDoNotInventNewActivity() {
        var uses = 0
        val activity = LibraryTabActivity { uses++ }
        activity.loaded(success = true, valid = true)
        activity.loaded(success = false, valid = true)
        activity.loaded(success = true, valid = false)
        assertEquals(0, uses)
        activity.locationChanged(valid = true)
        assertEquals(1, uses)
    }
}
