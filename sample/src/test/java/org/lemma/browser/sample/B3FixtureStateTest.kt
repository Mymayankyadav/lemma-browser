// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class B3FixtureStateTest {
    @Test
    fun reloadedControlsCanAppearBeforeTheKeyboardViewportRecovers() {
        val viewport = B3FixtureViewport(width = 411.0, height = 500.0, pageX = 0.0, pageY = 0.0)
        val fresh = B3FixtureState(true, "", "blue", 0, viewport)

        assertFalse(fresh.copy(viewport = viewport.copy(height = 110.0)).readyForDisclosure(viewport))
        assertFalse(fresh.copy(viewport = viewport.copy(pageY = 80.0)).readyForDisclosure(viewport))
        assertFalse(fresh.copy(rendered = false).readyForDisclosure(viewport))
        assertFalse(fresh.copy(fieldValue = "sample green").readyForDisclosure(viewport))
        assertTrue(fresh.readyForDisclosure(viewport))
    }
}
