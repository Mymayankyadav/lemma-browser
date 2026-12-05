// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class B3FixtureStateTest {
    private val disclosureControls = B3FixtureBounds(left = 8.0, top = 124.0, right = 328.0, bottom = 187.0)

    @Test
    fun reloadedControlsCanAppearBeforeTheKeyboardViewportRecovers() {
        val viewport = B3FixtureViewport(width = 411.0, height = 500.0, pageX = 0.0, pageY = 0.0)
        val fresh = B3FixtureState(true, "", "blue", 0, viewport, disclosureControls)

        assertFalse(fresh.copy(viewport = viewport.copy(height = 110.0)).readyForDisclosure())
        assertFalse(fresh.copy(viewport = viewport.copy(pageY = 125.0)).readyForDisclosure())
        assertFalse(fresh.copy(rendered = false).readyForDisclosure())
        assertFalse(fresh.copy(fieldValue = "sample green").readyForDisclosure())
        assertTrue(fresh.readyForDisclosure())
    }

    @Test
    fun freshDisclosureCanBeReadyWhenTheReloadKeepsAChangedScale() {
        val beforeTyping = B3FixtureViewport(width = 411.0, height = 520.0, pageX = 0.0, pageY = 0.0)
        val afterReload = beforeTyping.copy(width = 357.39, height = 452.17)

        val fresh = B3FixtureState(true, "", "blue", 0, afterReload, disclosureControls)
        assertTrue("The new document's disclosure and dropdown are both visible", fresh.readyForDisclosure())
    }

    @Test
    fun regressionControlsCanBeReadyInAChangedViewport() {
        val beforeTyping = B3FixtureViewport(width = 411.0, height = 520.0, pageX = 0.0, pageY = 0.0)
        val afterTyping = beforeTyping.copy(width = 357.39, height = 452.17)
        val controls = B3FixtureBounds(left = 8.0, top = 114.0, right = 248.0, bottom = 302.0)

        assertTrue("The recovered viewport fits the fixture controls", afterTyping.contains(controls))
        assertTrue(afterTyping.copy(pageY = 48.0).contains(controls))
        assertFalse(afterTyping.copy(height = 190.0).contains(controls))
        assertFalse(afterTyping.copy(pageY = 115.0).contains(controls))
    }
}
