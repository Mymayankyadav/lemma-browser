// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniPersonalTabs
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.TabSessionView

class TwoPageLayoutTest {
    private class Page(val kind: TabSessionKind = TabSessionKind.PERSONAL) {
        var scroll = 79
    }

    private class Host(private var page: Page? = null) : TabSessionView<Page> {
        override val session get() = page
        override fun releaseSession() = page.also { page = null }
        override fun setSession(session: Page) { check(page == null); page = session }
    }

    private val area = MiniBounds(312f, 73f, 868f, 655f)
    private val mini = Host()
    private val full = Host(Page())
    private val tab = MiniPersonalTab("reading", checkNotNull(full.session), full)
    private val controller = MiniBrowserController(MiniPersonalTabs(mini) { it.kind }, line = true)

    private fun pair() {
        controller.setViewport(1180f, 820f, true)
        controller.openTab(tab, MiniState.FLOAT)
        assertTrue(controller.pairWithPage(tab.id, area))
    }

    @Test fun onlyTheSelectedPersonalMiniCanBeTheSecondPage() {
        controller.setViewport(1180f, 820f, true)
        assertFalse(controller.pairWithPage(tab.id, area))
        val secret = Page(TabSessionKind.PRIVATE)
        assertTrue(controller.openTab(MiniPersonalTab("private", secret, Host(secret))) is MiniTabOpenResult.Refused)
        assertFalse(controller.pairWithPage("private", area))
        controller.openTab(tab, MiniState.FLOAT)
        assertFalse(controller.pairWithPage("other", area))
        assertFalse(controller.pairWithPage(tab.id, area.copy(width = 745f)))
        assertTrue(controller.pairWithPage(tab.id, area))
        assertEquals(MiniBounds(312f, 73f, 421f, 655f), controller.snapshot.layout.workspaceBounds)
        assertEquals(MiniBounds(759f, 73f, 421f, 655f), controller.snapshot.layout.bounds)
    }

    @Test fun dividerMovesContinuouslyWithRoomForBothPagesAndTheGrip() {
        pair()
        assertEquals(.5f, controller.pairShare(746f), .0001f)
        for (fraction in listOf(0f, .47f, .51f, 1f)) {
            controller.previewDock(fraction)
            val split = controller.snapshot.layout
            val right = checkNotNull(split.bounds)
            assertTrue(right.width >= 360f && split.workspaceBounds.width >= 360f)
            assertEquals(26f, right.left - split.workspaceBounds.right, .001f)
            assertEquals((842f * fraction).coerceIn(360f, 482f), right.width, .001f)
            controller.snapDock(fraction)
            assertEquals(right, controller.snapshot.layout.bounds)
        }
    }

    @Test fun rotationRetainsTheSessionScrollChoiceAndFractionUntilExplicitFloatOrFull() {
        pair()
        controller.setFocus(MiniFocus.BROWSER)
        assertEquals(MiniFocus.BROWSER, controller.snapshot.focus)
        controller.snapDock(.47f)
        val expected = controller.snapshot.layout
        checkNotNull(mini.session).scroll = 931
        controller.setViewport(530f, 900f, false)
        assertEquals(MiniState.FLOAT, controller.snapshot.state)
        assertFalse(controller.paired)
        assertSame(tab.session, mini.session)
        assertNull(full.session)
        controller.setViewport(1180f, 820f, true)
        assertTrue(controller.paired)
        assertEquals(expected, controller.snapshot.layout)
        assertEquals(931, checkNotNull(mini.session).scroll)
        controller.setFocus(MiniFocus.WORKSPACE)
        assertEquals(MiniFocus.WORKSPACE, controller.snapshot.focus)
        controller.perform(MiniAction.DOCK)
        assertFalse(controller.pairing)
        controller.setViewport(1200f, 820f, true)
        assertEquals(MiniState.FLOAT, controller.snapshot.state)
        assertSame(tab, controller.show(MiniState.FULL))
        assertSame(tab.session, full.session)
        assertEquals(931, checkNotNull(full.session).scroll)
    }

    @Test fun differentSessionAndOldLookDoNotInheritTheChoice() {
        pair()
        val next = Page()
        controller.openTab(MiniPersonalTab("new", next, Host(next)), MiniState.FLOAT)
        assertFalse(controller.pairing)
        assertSame(next, mini.session)
        controller.returnTabsToFull()
        val original = MiniBrowserController(MiniPersonalTabs(Host()) { it.kind })
        original.setViewport(1180f, 820f, true)
        original.openTab(tab, MiniState.FLOAT)
        assertFalse(original.pairWithPage(tab.id, area))
        assertEquals(MiniState.FLOAT, original.snapshot.state)
    }
}
