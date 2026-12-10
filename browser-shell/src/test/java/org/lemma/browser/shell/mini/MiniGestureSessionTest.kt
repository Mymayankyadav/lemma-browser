// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniPersonalTabs
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.TabSessionView

class MiniGestureSessionTest {
    @Test fun releaseKeepsTheControllerDragAliveUntilItCanFling() {
        val fixture = Fixture()
        fixture.drag()
        fixture.controller.dragBy(20f, -40f)

        fixture.gesture.finish {
            assertTrue(fixture.controller.snapshot.dragging)
            // Rendering at completion may clean up input again; it must not cancel.
            fixture.gesture.reset()
            fixture.controller.endDrag(velocityX = 1400f)
        }

        assertEquals(MiniState.BUBBLE, fixture.controller.snapshot.state)
        assertEquals(0, fixture.cancellations)
        assertFalse(fixture.controller.snapshot.dragging)
        assertSame(fixture.tab.session, fixture.mini.session)
    }

    @Test fun dropToCloseCompletesBeforeTheCloseTargetIsRemoved() {
        val fixture = Fixture()
        fixture.drag()

        fixture.gesture.finish {
            assertTrue(fixture.controller.snapshot.dragging)
            fixture.controller.endDrag(closeTarget = true)
        }

        assertEquals(MiniState.BUBBLE, fixture.controller.snapshot.state)
        assertTrue(fixture.controller.snapshot.closed)
        assertEquals(0, fixture.cancellations)
        assertSame(fixture.tab.session, fixture.mini.session)
        assertEquals(listOf(fixture.tab), fixture.controller.miniTabs)
    }

    @Test fun cancellationCancelsExactlyOnceAndCannotLaterComplete() {
        val fixture = Fixture()
        fixture.drag()
        fixture.gesture.reset()
        fixture.gesture.reset()
        fixture.gesture.finish { error("A canceled gesture must not finish") }

        assertEquals(1, fixture.cancellations)
        assertEquals(MiniState.FLOAT, fixture.controller.snapshot.state)
        assertFalse(fixture.controller.snapshot.dragging)
        assertFalse(fixture.controller.snapshot.closed)
    }

    @Test fun tapCandidateNeverStartsOrFinishesADrag() {
        val fixture = Fixture()
        fixture.gesture.track(MiniGesture.MOVE)
        fixture.gesture.finish { error("A tap must preserve the clicked control") }
        assertEquals(0, fixture.cancellations)
        assertEquals(MiniState.FLOAT, fixture.controller.snapshot.state)
        assertFalse(fixture.controller.snapshot.dragging)
    }

    private class Fixture {
        val mini = Port()
        val tab = Any().let { MiniPersonalTab("personal", it, Port(it)) }
        val controller = MiniBrowserController(MiniPersonalTabs(mini) { TabSessionKind.PERSONAL })
        var cancellations = 0
        val gesture = MiniGestureSession(
            start = { controller.beginDrag() },
            cancel = { cancellations++; controller.cancelDrag() },
        )

        init {
            controller.setViewport(400f, 800f, wide = false)
            controller.openTab(tab, MiniState.FLOAT)
        }

        fun drag() {
            gesture.track(MiniGesture.MOVE)
            assertTrue(gesture.begin())
            assertTrue(controller.snapshot.dragging)
        }
    }

    private class Port(initialSession: Any? = null) : TabSessionView<Any> {
        override var session: Any? = initialSession
            private set
        override fun releaseSession(): Any? = session.also { session = null }
        override fun setSession(session: Any) { this.session = session }
    }
}
