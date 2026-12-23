// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class B47MiniLayoutTest {
    @Test fun lineWindowKeepsItsPageBoundsWhenDockAndKeyboardChange() {
        val layout = MiniBrowserLayout(v12 = true, line = true)
        layout.setViewport(390f, 698f, false)
        val floating = checkNotNull(layout.request(MiniState.FLOAT, false, false).bounds)
        assertEquals(MiniBounds(12f, 290f, 366f, 396f), floating)
        val docked = layout.request(MiniState.DOCK_BOTTOM, false, false)
        assertEquals(0.56f, checkNotNull(docked.dockFraction), 0.001f)
        assertEquals(698f, checkNotNull(docked.bounds).height + docked.workspaceBounds.height, 0.01f)
        val typing = layout.request(MiniState.DOCK_BOTTOM, true, false)
        assertTrue(typing.dockCollapsed)
        assertEquals(54f, checkNotNull(typing.bounds).height, 0.01f)
        assertEquals(644f, typing.workspaceBounds.height, 0.01f)
        assertEquals(docked, layout.request(MiniState.DOCK_BOTTOM, false, false))
        assertEquals(floating, layout.request(MiniState.FLOAT, false, false).bounds)
    }

    @Test fun lineWindowRetainsResizeAndDockChoiceAcrossRotationAndClamping() {
        val layout = MiniBrowserLayout(v12 = true, line = true)
        layout.setViewport(390f, 698f, false)
        layout.resizeBy(-30f, -40f)
        val chosen = checkNotNull(layout.request(MiniState.FLOAT, false, false).bounds)
        assertNull(layout.selectedQuickSize(MiniState.FLOAT))
        layout.quickDockSize(MiniAction.SIZE_LARGE)
        layout.setViewport(1180f, 757f, true)
        val rotated = checkNotNull(layout.request(MiniState.FLOAT, false, false).bounds)
        assertEquals(chosen.width, rotated.width, 0.01f)
        assertEquals(chosen.height, rotated.height, 0.01f)
        layout.setViewport(310f, 240f, false)
        val small = checkNotNull(layout.request(MiniState.FLOAT, false, false).bounds)
        assertTrue(small.left >= 0f && small.top >= 0f && small.right <= 310f && small.bottom <= 240f)
        layout.setViewport(390f, 698f, false)
        val restored = checkNotNull(layout.request(MiniState.FLOAT, false, false).bounds)
        assertEquals(chosen, restored)
        assertEquals(MiniAction.SIZE_LARGE, layout.selectedQuickSize(MiniState.DOCK_BOTTOM))
        layout.quickSize(MiniAction.SIZE_MEDIUM)
        assertEquals(396f, checkNotNull(layout.request(MiniState.FLOAT, false, false).bounds).height, 0.01f)
    }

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
