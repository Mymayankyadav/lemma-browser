// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.approvals.look.PageEvents
import org.lemma.browser.approvals.look.PageRef
import org.lemma.browser.approvals.look.Way
import org.lemma.browser.shell.chrome.LinePageEvents
import org.lemma.browser.shell.omnibox.LineWays

class LinePageTest {
    @Test fun privateAndOrdinaryInputNeverAskForPlaces() {
        var calls = 0
        val places = { calls++; emptyList<Way>() }
        assertNull(LineWays.provider("/project", true, places))
        assertNull(LineWays.provider("/project", false, null))
        for (line in listOf("example.org/a", " /a", "text /a", "")) {
            assertNull(LineWays.provider(line, false, places))
        }
        assertEquals(0, calls)
        val unknown = checkNotNull(LineWays.provider("/absent", false, places))
        assertTrue(checkNotNull(LineWays.find(unknown(), "/absent")).rows.isEmpty())
        assertEquals(1, calls)
    }

    @Test fun aMissingProviderHasNoRowOrEmptyMoreMenu() {
        val menu = MenuRegistry()
        val personal = MenuContext(MenuTarget.PAGE, false)
        val secure = personal.copy(isPrivate = true)
        var active = true
        var calls = 0
        fun offer(context: MenuContext) =
            LineMenu.rows(menu.actions(context).mapTo(mutableSetOf()) { it.id }).map { it.id }
        menu.register(MenuIds.FindInPage) { }
        menu.register(MenuIds.Forward) { }
        assertEquals(listOf(MenuIds.Forward, MenuIds.FindInPage), offer(personal))
        menu.register(MenuTarget.PAGE, MenuAction(MenuIds.Follow, MenuGroup.THIS_PAGE, "Updates", { active }) { calls++ })
        assertEquals(listOf(MenuIds.Forward, MenuIds.FindInPage, MenuIds.MoreTools, MenuIds.Follow), offer(personal))
        assertEquals(listOf(MenuIds.Forward, MenuIds.FindInPage), offer(secure))
        assertFalse(menu.perform(MenuIds.Follow, secure))
        assertTrue(menu.perform(MenuIds.Follow, personal))
        active = false
        assertFalse(menu.perform(MenuIds.Follow, personal))
        assertEquals(listOf(MenuIds.Forward, MenuIds.FindInPage), offer(personal))
        assertEquals(1, calls)
    }

    @Test fun listenersAreIsolatedAndTransitionsAreOrdered() {
        val events = LinePageEvents()
        val log = mutableListOf<String>()
        val a = PageRef("a", "", "", false, null, null)
        val b = PageRef("b", "", "", false, null, null)
        events.add(object : PageEvents.Listener {
            override fun shown(page: PageRef) { error("observer stopped") }
        })
        val listener = object : PageEvents.Listener {
            override fun shown(page: PageRef) { log += "show " + page.id }
            override fun hidden(page: PageRef) { log += "hide " + page.id }
            override fun loaded(page: PageRef) { log += "load " + page.id }
            override fun closed(page: PageRef) { log += "close " + page.id }
        }
        events.add(listener)
        events.add(listener)
        events.display(a)
        events.display(a)
        events.loaded(a)
        events.display(b)
        events.closed(a)
        events.closed(b)
        events.remove(listener)
        events.display(a)
        events.clear()
        assertEquals(listOf("show a", "load a", "hide a", "show b", "close a", "hide b", "close b"), log)
    }
}
