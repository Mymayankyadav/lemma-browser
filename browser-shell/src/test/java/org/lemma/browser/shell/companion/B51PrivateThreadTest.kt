// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuHost
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuRegistry
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.PrivateCompanionEvent
import org.lemma.browser.shell.PrivateCompanionEventKind
import org.lemma.browser.shell.PrivateCompanionLease
import org.lemma.browser.shell.PrivateCompanionTab

class B51PrivateThreadTest {
    @Test fun privateEventsOnlyEnterTheLiveThread() {
        // This unit case covers lease admission and erasure. The actual Personal
        // transport and saved-answer boundary is observed through production UI
        // and Binder routing by B51PrivateCleanupFixture's page/selection case.
        val personal = CompanionThread()
        val tab = PrivateCompanionTab("tab-1", 1)
        val lease = PrivateCompanionLease(42, tab)
        val message = PrivateCompanionEvent(PrivateCompanionEventKind.MESSAGE, "private synthetic question", true)
        val page = PrivateCompanionEvent(PrivateCompanionEventKind.ASK_PAGE, "page question", true,
            "redacted context", "https://example.test")
        val selection = PrivateCompanionEvent(PrivateCompanionEventKind.SELECTION, "selection question", true,
            "redacted selection", "https://example.test")
        val answer = PrivateCompanionEvent(PrivateCompanionEventKind.ANSWER, "synthetic answer", true)
        for (event in listOf(message, page, selection, answer)) assertTrue(lease.append(42, tab, event))
        assertEquals(listOf(message, page, selection, answer), lease.snapshot(42, tab))
        assertTrue("Private events must not enter Personal messages", personal.messages.isEmpty())
        lease.revoke()
        assertNull(lease.snapshot(42, tab))
        assertFalse(lease.append(42, tab, answer))
        assertTrue(PrivateCompanionLease(42, tab).snapshot(42, tab)!!.isEmpty())
        assertTrue(personal.messages.isEmpty())
    }

    @Test fun pageContextMustBeTransientAndComplete() {
        val thread = PrivateThread()
        assertFalse(thread.append(PrivateCompanionEvent(PrivateCompanionEventKind.MESSAGE, "q", false)))
        assertFalse(thread.append(PrivateCompanionEvent(PrivateCompanionEventKind.SELECTION, "q", true)))
        assertFalse(thread.append(PrivateCompanionEvent(PrivateCompanionEventKind.ASK_PAGE, "q", true, "page")))
        assertFalse(thread.append(PrivateCompanionEvent(PrivateCompanionEventKind.MESSAGE, "q", true,
            "unexpected context", "https://example.test")))
        assertTrue(thread.snapshot().isEmpty())
        assertTrue(thread.append(PrivateCompanionEvent(PrivateCompanionEventKind.MESSAGE, "q", true)))
        thread.clear()
        assertTrue(thread.snapshot().isEmpty())
    }

    @Test fun privateHeaderStatesTheLocalAndExternalRetentionBoundary() {
        assertEquals("Private · Not saved in Lemma", PrivateCompanionHeader.TITLE)
        assertEquals("Private tab 3 · Live chat only", PrivateCompanionHeader.tabLine(3))
        assertEquals("Like any external chat, Claude may retain information it processes under its own settings.",
            PrivateCompanionHeader.DISCLOSURE)
    }

    @Test fun newTaskCarriesOnlyTheTransientSetupAction() {
        val thread = PrivateThread()
        val setup = PrivateCompanionEventKind.NEW_TASK
        assertFalse(thread.append(PrivateCompanionEvent(setup, "unsent private draft", true)))
        assertFalse(thread.append(PrivateCompanionEvent(setup, "New task", false)))
        assertFalse(thread.append(PrivateCompanionEvent(setup, "New task", true, "page", "https://example.test")))
        assertTrue(thread.snapshot().isEmpty())
        val action = PrivateCompanionEvent(setup, "New task", true)
        assertTrue(thread.append(action))
        assertEquals(listOf(action), thread.snapshot())
        thread.clear()
        assertTrue(thread.snapshot().isEmpty())
    }

    @Test fun onlyExplicitPrivateAskActionsAreAdmitted() {
        val host = MenuHost()
        val registry = MenuRegistry(host)
        var personal = 0
        var privateCount = 0
        host.askAbout = { personal++ }
        host.watchWithClaude = {}
        host.saveToLemma = {}
        host.findImageSource = {}
        val page = MenuContext(MenuTarget.PAGE, true, url = "https://example.test")
        val selection = page.copy(target = MenuTarget.SELECTION, quote = "selection")
        assertFalse(registry.isAvailable(MenuIds.AskAboutPage, page))
        assertFalse(registry.isAvailable(MenuIds.SelectionAsk, selection))
        host.privateCompanionCanAsk = { true }
        host.privateCompanionAsk = { privateCount++ }
        assertTrue(registry.perform(MenuIds.AskAboutPage, page))
        assertTrue(registry.perform(MenuIds.SelectionAsk, selection))
        assertEquals(2, privateCount)
        assertEquals(0, personal)
        assertFalse(registry.isAvailable(MenuIds.WatchWithClaude, page))
        assertFalse(registry.isAvailable(MenuIds.ReadingList, page))
        host.privateCompanionCanAsk = { false }
        assertFalse(registry.perform(MenuIds.SelectionAsk, selection))
        assertEquals(2, privateCount)
    }
}
