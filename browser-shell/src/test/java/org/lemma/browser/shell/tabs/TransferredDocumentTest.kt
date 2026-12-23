// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.mini.MiniBrowserController
import org.lemma.browser.shell.mini.MiniState

class TransferredDocumentTest {
    @Test fun secondMiniAndBothReturnsInvalidateAnEarlyEmptyRead() {
        val page = Page()
        val full = Surface(page).apply { visible = true }
        val tab = MiniPersonalTab("fixture", page, full)
        repeat(2) {
            // Just as in B39TransferredTab, a fresh small window takes the same, already loaded page.
            val mini = Surface()
            val controller = MiniBrowserController(MiniPersonalTabs(mini) { TabSessionKind.PERSONAL })
            controller.setViewport(400f, 800f, false)
            val observer = controller.observe { snapshot ->
                mini.visible = snapshot.visible && snapshot.state == MiniState.FLOAT
                full.visible = !mini.visible
            }
            controller.openTab(tab, MiniState.FLOAT)
            assertSame(page, mini.session)
            mini.checkArrival()
            assertSame(tab, controller.show(MiniState.FULL))
            assertSame(page, full.session)
            full.checkArrival()
            observer.close()
        }
        assertTrue(page.drawCallbacks.isEmpty())
    }

    @Test fun aQueuedFrameFromThePreviousOwnerCannotAnnounceTheNewPage() {
        val first = Page()
        val second = Page()
        val surface = Surface().apply { visible = true }
        surface.setSession(first)
        first.draw()
        surface.releaseSession()
        surface.setSession(second)
        first.dispatch()
        assertEquals(listOf(false), surface.reads)
        second.draw()
        second.dispatch()
        assertEquals(listOf(false, true), surface.reads)
        assertTrue(first.drawCallbacks.isEmpty() && second.drawCallbacks.isEmpty())
    }

    @Test fun hiddenFramesWaitAndLostOwnershipDropsTheCallback() {
        val page = Page()
        val surface = Surface()
        surface.setSession(page)
        page.draw()
        page.dispatch()
        assertEquals(listOf(false), surface.reads)
        assertEquals(1, page.drawCallbacks.size)
        surface.visible = true
        page.draw()
        surface.providerHere = false
        page.dispatch()
        assertEquals(listOf(false), surface.reads)
        assertTrue(page.drawCallbacks.isEmpty())
    }

    private class Page {
        val drawCallbacks = mutableListOf<Runnable>()
        val posted = mutableListOf<Runnable>()
        fun draw() {
            // Gecko iterates the live callback list. A removal during this loop is invalid.
            for (callback in drawCallbacks) callback.run()
        }
        fun dispatch() {
            for (callback in posted) callback.run()
            posted.clear()
        }
    }

    private class Surface(initial: Page? = null) : TabSessionView<Page> {
        private var mounted = initial
        private var document: TransferredDocument? = null
        override val session get() = mounted
        var visible = false
        var providerHere = true
        private var visibleAtSwap = false
        private var painted = false
        val reads = mutableListOf<Boolean>()

        override fun releaseSession(): Page? {
            document?.cancel()
            return mounted.also { mounted = null }
        }

        override fun setSession(session: Page) {
            mounted = session
            visibleAtSwap = visible
            reads.clear()
            painted = false
            document = TransferredDocument(
                // The reader only revisits the virtual root after a subtree change.
                announce = { reads += visible && painted },
                subscribe = { session.drawCallbacks.add(it) },
                unsubscribe = { session.drawCallbacks.remove(it) },
                post = { painted = true; session.posted.add(it) },
                ownsPage = { mounted === session && providerHere },
                visible = { visible },
            ).also { it.attached() }
        }

        fun checkArrival() {
            val page = checkNotNull(session)
            assertTrue(visible)
            assertFalse("The transfer preceded publication of its new surface", visibleAtSwap)
            assertFalse(reads.single())
            page.draw()
            page.draw()
            assertEquals(1, page.posted.size)
            page.dispatch()
            assertEquals(listOf(false, true), reads)
            page.draw()
            assertTrue(page.posted.isEmpty())
            assertTrue(page.drawCallbacks.isEmpty())
        }
    }
}
