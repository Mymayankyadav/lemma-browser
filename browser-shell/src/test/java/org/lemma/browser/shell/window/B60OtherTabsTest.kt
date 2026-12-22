// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.core.NameShield
import org.lemma.browser.core.ShieldedWindow
import org.lemma.browser.core.WindowProtection

/** The Personal window's side of the shared list: when it may know Private names, and every way they go. */
class B60OtherTabsTest {
    private val key = SharedTabKey("tab-11", 1)

    /** Like Android's window: one flag, whoever set it. It draws only when the test says so. */
    private class Window(var flag: Boolean = false) : ShieldedWindow {
        val reasons = WindowProtection({ flag }) { flag = it }
        val frames = ArrayDeque<() -> Unit>()
        override fun protect(on: Boolean) = if (on) reasons.hold(this) else reasons.release(this)
        override fun afterNextFrame(task: () -> Unit) { frames += task }
        fun draw() = repeat(frames.size) { frames.removeFirst()() }
    }

    /** The Private window: it sends titles only while it is asked to, like the real one. */
    private inner class Pair(val window: Window = Window()) : OtherTabs.Viewer {
        val asked = mutableListOf<Boolean>()
        var shown = emptyMap<SharedTabKey, String>()
        var redraws = 0
        val others = OtherTabs(privateMode = false, NameShield(window)) { asked += it }.also { it.viewer = this }

        override fun otherTabsChanged() { redraws++ }

        override fun showOtherTitles(titles: Map<SharedTabKey, String>) {
            if (titles.isNotEmpty()) assertTrue("a name may only stand in a protected window", window.flag)
            shown = titles
        }

        fun send(locked: Boolean = false, title: String? = null) =
            others.received(SharedTabs(locked, listOf(SharedTab(key, 1, title)), emptyList()))

        fun showNames(): Pair = apply {
            others.place(front = true, switching = false)
            send()
            others.listShown(true)
            window.draw()
            assertEquals(listOf(true), asked)
            send(title = "Clinic hours")
            assertEquals(mapOf(key to "Clinic hours"), shown)
        }

        /** Not at the next redraw: in the same call. */
        fun assertNamesGone() {
            assertTrue("still in a view", shown.isEmpty())
            assertTrue("still in the model", others.titles.isEmpty())
            assertEquals("still asking", false, asked.last())
        }
    }

    @Test fun `names come only after a protected frame`() {
        val pair = Pair()
        pair.others.place(front = true, switching = false)
        pair.send()
        assertFalse("a closed list needs no protection", pair.window.flag)
        pair.others.listShown(true)
        assertTrue(pair.window.flag)
        assertTrue("nothing is asked for before the protected frame", pair.asked.isEmpty())
        pair.send(title = "Too early")
        assertTrue("a title that comes unasked is dropped", pair.shown.isEmpty() && pair.others.titles.isEmpty())
        pair.window.draw()
        assertEquals(listOf(true), pair.asked)
    }

    @Test fun `locking takes the names at once`() {
        val pair = Pair().showNames()
        pair.send(locked = true)
        pair.assertNamesGone()
        assertEquals("the tile and its number stay", listOf(key), pair.others.tabs.map { it.key })
        assertTrue(pair.others.locked)
    }

    @Test fun `a locked window cannot put a name on the screen`() {
        val pair = Pair().showNames()
        pair.send(locked = true)
        pair.window.draw()
        pair.send(locked = false, title = "Late")
        assertTrue("the old permission does not count", pair.shown.isEmpty())
        assertTrue(pair.others.titles.isEmpty())
    }

    @Test fun `closing Private or the end of its process takes names and tiles`() {
        val pair = Pair().showNames()
        pair.others.gone()
        pair.assertNamesGone()
        assertTrue(pair.others.tabs.isEmpty())
    }

    @Test fun `leaving Lemma and closing the list take the names`() {
        Pair().showNames().run {
            others.place(front = false, switching = false)
            assertNamesGone()
        }
        Pair().showNames().run {
            others.listShown(false)
            assertNamesGone()
        }
    }

    @Test fun `a switch by Lemma keeps the last frame whole, and its end takes the names`() {
        val pair = Pair().showNames()
        pair.others.place(front = false, switching = true)
        assertEquals("no flicker on the way out", mapOf(key to "Clinic hours"), pair.shown)
        pair.others.hidden(switched = true)
        pair.assertNamesGone()
    }

    @Test fun `a switch cannot start names`() {
        val pair = Pair()
        pair.others.place(front = true, switching = false)
        pair.send()
        pair.others.place(front = false, switching = true)
        pair.others.listShown(true)
        pair.window.draw()
        assertTrue(pair.asked.isEmpty())
        assertFalse(pair.window.flag)
    }

    @Test fun `the protection leaves one clean frame after the names`() {
        val pair = Pair().showNames()
        pair.others.listShown(false)
        assertTrue("still protected while the last frame with names may be on the screen", pair.window.flag)
        pair.window.draw()
        assertFalse("and not a frame longer", pair.window.flag)
    }

    @Test fun `a hidden window stays protected until it has drawn without names`() {
        val pair = Pair().showNames()
        pair.others.hidden(switched = true)
        assertTrue(pair.window.flag)
        pair.others.place(front = true, switching = false)
        pair.others.listShown(false)
        assertTrue(pair.window.flag)
        pair.window.draw()
        assertFalse(pair.window.flag)
    }

    @Test fun `opening the list again before the clean frame never lifts the protection under a name`() {
        val pair = Pair().showNames()
        pair.others.listShown(false)
        pair.others.listShown(true)
        pair.send(title = "Clinic hours")
        assertEquals(mapOf(key to "Clinic hours"), pair.shown)
        pair.window.draw()
        assertTrue("the older request to lift it is spent", pair.window.flag)
    }

    @Test fun `closing the list before the protected frame asks for nothing and lifts the protection`() {
        val pair = Pair()
        pair.others.place(front = true, switching = false)
        pair.send()
        pair.others.listShown(true)
        pair.others.listShown(false)
        pair.window.draw()
        assertFalse(pair.window.flag)
        assertFalse(true in pair.asked)
    }

    @Test fun `a window its host protects keeps that protection`() {
        val pair = Pair(Window(flag = true)).showNames()
        pair.others.listShown(false)
        pair.window.draw()
        assertTrue("the protection was there before the names", pair.window.flag)
    }

    @Test fun `another reason for the protection outlasts the names, and the names outlast it`() {
        val pair = Pair().showNames()
        pair.window.reasons.hold("payment")
        pair.window.reasons.release("payment")
        assertTrue("still protected under the names", pair.window.flag)
        pair.window.reasons.hold("payment")
        pair.others.listShown(false)
        pair.window.draw()
        assertTrue("the payment still needs it", pair.window.flag)
        pair.window.reasons.release("payment")
        assertFalse(pair.window.flag)
    }

    @Test fun `a new title changes the labels without a redraw of the list`() {
        val pair = Pair().showNames()
        val before = pair.redraws
        pair.send(title = "Clinic map")
        assertEquals(mapOf(key to "Clinic map"), pair.shown)
        assertEquals(before, pair.redraws)
        pair.send(locked = true)
        assertEquals("the lock changes the tile itself", before + 1, pair.redraws)
    }

    @Test fun `the window in front keeps the order and the next one takes it over`() {
        val pair = Pair()
        pair.others.received(SharedTabs(false, listOf(SharedTab(key, 1, null)), listOf("tab-11", "tab-1")))
        assertEquals("the order the owner saw last", listOf("tab-11", "tab-1"), pair.others.arrange(listOf("tab-1")))
        pair.others.place(front = true, switching = false)
        assertEquals(listOf("tab-11", "tab-1", "tab-2"), pair.others.arrange(listOf("tab-1", "tab-2")))
        pair.others.received(SharedTabs(false, listOf(SharedTab(key, 1, null)), listOf("tab-1", "tab-11")))
        assertEquals("a later message does not move tiles under the finger",
            listOf("tab-11", "tab-1", "tab-2"), pair.others.lastOrder)
        pair.others.hidden(switched = true)
        pair.others.received(SharedTabs(false, listOf(SharedTab(key, 1, null)), listOf("tab-1", "tab-11")))
        assertEquals(listOf("tab-1", "tab-11"), pair.others.lastOrder)
    }
}
