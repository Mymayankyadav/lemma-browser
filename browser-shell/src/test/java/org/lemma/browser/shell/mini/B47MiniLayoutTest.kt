// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class B47MiniLayoutTest {
    @Test fun v12DefaultDockAndKeyboardStripMatchTheReferenceProportions() {
        val layout = MiniBrowserLayout(v12 = true)
        layout.setViewport(390f, 734f, false)
        val phone = layout.request(MiniState.DOCK_BOTTOM, false, false)
        assertEquals(734f * 0.42f, checkNotNull(phone.bounds).height, 0.01f)
        assertEquals(MiniAction.SIZE_MEDIUM, layout.selectedQuickSize(MiniState.DOCK_BOTTOM))
        val collapsed = layout.request(MiniState.DOCK_BOTTOM, true, false)
        assertEquals(48f, checkNotNull(collapsed.bounds).height, 0.01f)
        layout.setViewport(1180f, 757f, true)
        val tablet = layout.request(MiniState.DOCK_SIDE, false, false)
        assertEquals(1180f * 0.38f, checkNotNull(tablet.bounds).width, 0.01f)
        layout.quickDockSize(MiniAction.SIZE_LARGE)
        assertEquals(MiniAction.SIZE_LARGE, layout.selectedQuickSize(MiniState.DOCK_SIDE))
        layout.quickDockSize(MiniAction.SIZE_MEDIUM)
        assertEquals(0.38f, checkNotNull(layout.request(MiniState.DOCK_SIDE, false, false).dockFraction), 0.01f)
    }

    @Test fun chosenFloatPresetSurvivesViewportClamping() {
        val layout = MiniBrowserLayout(v12 = true)
        layout.setViewport(390f, 250f, false)
        layout.quickSize(MiniAction.SIZE_LARGE)
        assertEquals(220f, checkNotNull(layout.request(MiniState.FLOAT, false, false).bounds).height, 0.01f)
        assertEquals(MiniAction.SIZE_LARGE, layout.selectedQuickSize(MiniState.FLOAT))
        layout.setViewport(390f, 734f, false)
        assertEquals(480f, checkNotNull(layout.request(MiniState.FLOAT, false, false).bounds).height, 0.01f)
        layout.resizeBy(-48f, -48f)
        assertNull(layout.selectedQuickSize(MiniState.FLOAT))
    }

    @Test fun legacyLayoutPreservesItsDefaultAndPresetFractions() {
        val layout = MiniBrowserLayout()
        layout.setViewport(390f, 734f, false)
        assertEquals(0.50f, checkNotNull(layout.request(MiniState.DOCK_BOTTOM, false, false).dockFraction), 0.01f)
        layout.setViewport(1180f, 757f, true)
        assertEquals(0.40f, checkNotNull(layout.request(MiniState.DOCK_SIDE, false, false).dockFraction), 0.01f)
        layout.quickDockSize(MiniAction.SIZE_MEDIUM)
        assertEquals(0.50f, checkNotNull(layout.request(MiniState.DOCK_SIDE, false, false).dockFraction), 0.01f)
    }
}
