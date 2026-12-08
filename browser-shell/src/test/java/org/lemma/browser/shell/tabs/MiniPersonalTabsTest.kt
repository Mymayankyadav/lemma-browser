// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPersonalTabsTest {
    private val operations = mutableListOf<String>()
    private val mini = RecordingView("mini")
    private val tabs = MiniPersonalTabs(mini, Session::kind)

    @Test
    fun transfersExactSessionBetweenViewsAndBack() {
        val tab = tab("first")

        assertEquals(MiniTabOpenResult.Opened(tab, null), tabs.open(tab))
        assertNull(tab.fullView.session)
        assertSame(tab.session, mini.session)
        assertSame(tab, tabs.selected)
        assertTrue(tabs.hasWindowBadge(tab.id))
        assertEquals(listOf("first release first", "mini set first"), operations)

        assertSame(tab, tabs.moveToFull(tab.id))
        assertSame(tab.session, tab.fullView.session)
        assertNull(mini.session)
        assertNull(tabs.selected)
        assertFalse(tabs.hasWindowBadge(tab.id))
        assertEquals(
            listOf("first release first", "mini set first", "mini release first", "first set first"),
            operations,
        )
    }

    @Test
    fun sixthTabReturnsTheOldestToTheFullListEvenWhenOldestWasSelected() {
        val opened = (1..6).map { tab("tab-$it") }
        opened.take(5).forEach { assertNull((tabs.open(it) as MiniTabOpenResult.Opened<*>).evicted) }
        assertTrue(tabs.select(opened.first().id))
        assertSame(opened.first().session, mini.session)
        assertEquals(5, tabs.tabs.size)

        val result = tabs.open(opened.last()) as MiniTabOpenResult.Opened<*>

        assertSame(opened.first(), result.evicted)
        assertSame(opened.first().session, opened.first().fullView.session)
        assertEquals(opened.drop(1), tabs.tabs)
        assertSame(opened.last().session, mini.session)
        assertFalse(tabs.hasWindowBadge(opened.first().id))
        assertTrue(opened.drop(1).all { tabs.hasWindowBadge(it.id) })
        assertFalse(tabs.select(opened.first().id))
    }

    @Test
    fun openingAKnownTabReusesItsSessionAndMovesSelectionWithoutChangingAge() {
        val first = tab("first")
        val second = tab("second")
        tabs.open(first)
        tabs.open(second)

        assertEquals(MiniTabOpenResult.Opened(first, null), tabs.open(first))
        assertEquals(listOf(first, second), tabs.tabs)
        assertSame(first.session, mini.session)
        assertSame(second.session, second.fullView.session)
    }

    @Test
    fun movingTheSelectionToFullLeavesEveryRetainedSessionInItsOriginalView() {
        val first = tab("first")
        val second = tab("second")
        val third = tab("third")
        val opened = listOf(first, second, third)
        opened.forEach { tabs.open(it) }
        assertTrue(tabs.select(second.id))
        operations.clear()

        assertSame(second, tabs.moveToFull(second.id))
        assertEquals(listOf(first, third), tabs.tabs)
        assertNull(tabs.selected)
        assertNull(mini.session)
        opened.forEach { assertSame(it.session, it.fullView.session) }
        assertEquals(listOf("mini release second", "second set second"), operations)

        operations.clear()
        assertTrue(tabs.select(first.id))
        assertSame(first, tabs.selected)
        assertSame(first.session, mini.session)
        assertSame(third.session, third.fullView.session)
        assertEquals(listOf("first release first", "mini set first"), operations)
    }

    @Test
    fun privateDriveAiAndUnknownSessionsAreRefusedBeforeEitherViewIsTouched() {
        val personal = tab("personal")
        tabs.open(personal)
        operations.clear()

        for (kind in TabSessionKind.entries.filter { it != TabSessionKind.PERSONAL }) {
            val rejected = tab(kind.name, kind)
            assertEquals(kind, tabs.sessionKind(rejected))
            assertEquals(MiniTabOpenResult.Refused(kind), tabs.open(rejected))
            assertSame(rejected.session, rejected.fullView.session)
            assertFalse(tabs.hasWindowBadge(rejected.id))
        }

        assertTrue(operations.isEmpty())
        assertEquals(listOf(personal), tabs.tabs)
        assertSame(personal.session, mini.session)
    }

    @Test
    fun anInterruptedAttachRestoresBothTabsAndTheirSelection() {
        val first = tab("first")
        val second = tab("second")
        tabs.open(first)
        mini.failNextAttach = true

        assertThrows(IllegalStateException::class.java) { tabs.open(second) }

        assertSame(first, tabs.selected)
        assertSame(first.session, mini.session)
        assertNull(first.fullView.session)
        assertSame(second.session, second.fullView.session)
        assertEquals(listOf(first), tabs.tabs)
        assertTrue(tabs.open(second) is MiniTabOpenResult.Opened<*>)
    }

    @Test
    fun disposingTheWindowReturnsAllLiveSessionsAndClearsTheirBadges() {
        val first = tab("first")
        val second = tab("second")
        tabs.open(first)
        tabs.open(second)
        operations.clear()

        assertEquals(listOf(first, second), tabs.returnAllToFull())

        assertNull(tabs.selected)
        assertNull(mini.session)
        assertEquals(listOf("mini release second", "second set second"), operations)
        for (tab in listOf(first, second)) {
            assertSame(tab.session, tab.fullView.session)
            assertFalse(tabs.hasWindowBadge(tab.id))
        }
    }

    private fun tab(id: String, kind: TabSessionKind = TabSessionKind.PERSONAL): MiniPersonalTab<Session> {
        val session = Session(id, kind)
        return MiniPersonalTab(id, session, RecordingView(id, session))
    }

    private class Session(val id: String, val kind: TabSessionKind)

    private inner class RecordingView(private val name: String, initialSession: Session? = null) : TabSessionView<Session> {
        private var attached = initialSession
        override val session: Session? get() = attached
        var failNextAttach = false

        override fun releaseSession(): Session? = session?.also {
            operations += "$name release ${it.id}"
            attached = null
        }

        override fun setSession(session: Session) {
            check(attached == null)
            operations += "$name set ${session.id}"
            attached = session
            if (failNextAttach) {
                failNextAttach = false
                error("Display was interrupted during attachment")
            }
        }
    }
}
