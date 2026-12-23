// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test

class HidePartMenuTest {
    @Test fun bothProfilesRequireAnActualPageProviderAndRecheckAtTapTime() {
        for (privateMode in listOf(false, true)) {
            val context = MenuContext(MenuTarget.PAGE, privateMode, url = "https://fixture.invalid/dinner/")
            val registry = MenuRegistry()
            assertFalse(registry.isAvailable(MenuIds.HidePart, context))
            var ready = false
            var calls = 0
            registry.register(MenuIds.HidePart, { ready }) { calls++ }
            assertFalse(registry.perform(MenuIds.HidePart, context))
            ready = true
            assertEquals(MenuIds.HidePart, registry.actions(context).single().id)
            assertTrue(registry.perform(MenuIds.HidePart, context))
            ready = false
            assertFalse(registry.perform(MenuIds.HidePart, context))
            assertEquals(1, calls)
        }
    }
}
