// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.approvals.look.Assistant
import java.util.UUID

/** Stand-in for the owner channel. The separate server suite owns place and database checks. */
class CompanionCallSessionTest {
    private val page = CompanionTab("first", "group", "https://reader.example/chapter")
    private val listener = CompanionRecipient(Assistant.CHATGPT, UUID.randomUUID())
    private val cloud = CompanionRecipient(Assistant.CLAUDE, null)
    private val id = UUID.randomUUID()
    private val available = CompanionCallStatus(CompanionCallPhase.NONE, offers = listOf(listener, cloud))
    private val waiting = CompanionCallStatus(CompanionCallPhase.WAITING, id, selected = true)
    private val joined = CompanionCallStatus(CompanionCallPhase.JOINED, id, Assistant.CHATGPT, selected = true)
    private var visible = true
    private var changes = 0
    private val session = CompanionCallSession { changes++ }

    private class Host : CompanionCalls {
        val calls = mutableListOf<CompanionRecipient>()
        val stops = mutableListOf<UUID>()
        val words = mutableListOf<String>()
        val watchers = mutableListOf<(CompanionCallStatus) -> Unit>()
        val callbacks = mutableListOf<(Boolean) -> Unit>()
        var codes = 0
        var closed = 0
        override fun observe(tab: String, group: String, receive: (CompanionCallStatus) -> Unit): AutoCloseable {
            watchers.add(receive)
            return AutoCloseable { closed++ }
        }
        override fun call(tab: String, group: String, recipient: CompanionRecipient) = calls.add(recipient)
        override fun cancel(tab: String, group: String, id: UUID) = stops.add(id)
        override fun send(tab: String, group: String, words: String, done: (Boolean) -> Unit) {
            this.words.add(words)
            callbacks.add(done)
        }
        override fun useCode() { codes++ }
    }
    private val host = Host()
    private fun observe(tab: CompanionTab = page) = session.watch(host, tab) { visible }
    private fun publish(state: CompanionCallStatus) = host.watchers.last()(state)

    @Test fun setupAndWakeAreSeparateChoicesAndAnExpiredSetupNeedsReplacement() {
        val empty = CompanionCallStatus(CompanionCallPhase.NONE)
        assertTrue(empty.canConfigure)
        assertFalse(available.canConfigure)
        assertFalse(empty.copy(configured = true).canConfigure)
        assertFalse(empty.copy(limited = true).canConfigure)
        assertTrue(empty.copy(phase = CompanionCallPhase.REPLACE, configured = true).canConfigure)
        assertFalse(waiting.canConfigure)
        assertFalse(joined.canConfigure)
        observe()
        publish(empty)
        assertFalse(session.choose(empty, cloud))
        val configured = available.copy(configured = true)
        publish(configured)
        assertTrue(host.calls.isEmpty() && host.codes == 0)
        assertTrue(session.choose(configured, cloud))
        assertEquals(listOf(cloud), host.calls)
    }

    @Test fun noCallWithoutAChoice() {
        val thread = CompanionThread()
        observe()
        repeat(4) { observe(); publish(available.copy()); thread.draft += "More words" }
        assertEquals(1, changes)
        assertEquals(1, host.watchers.size)
        assertTrue(host.calls.isEmpty() && host.words.isEmpty() && host.codes == 0)
        val seen = checkNotNull(session.state)
        assertFalse(session.choose(seen.copy(), listener))
        assertFalse(session.choose(seen, listener.copy(listener = UUID.randomUUID())))
        assertFalse(session.send(seen, thread.draft) { fail() })
        assertTrue(session.choose(seen, listener))
        assertFalse(session.choose(seen, listener))
        publish(waiting)
        assertFalse(session.send(waiting, thread.draft) { fail() })
        assertFalse(session.useCode(waiting))
        publish(joined)
        assertEquals(listOf(listener), host.calls)
        assertTrue(host.words.isEmpty() && thread.draft.isNotEmpty())
        assertEquals(0, host.codes)
    }

    @Test fun cloudUsesOneExplicitWakeAndOnlyServerStatusEndsTheWait() {
        observe()
        val limited = available.copy(limited = true)
        publish(limited)
        assertFalse(session.choose(limited, cloud))
        publish(available)
        assertTrue(session.choose(available, cloud))
        publish(waiting)
        val uncertain = waiting.copy(phase = CompanionCallPhase.UNCERTAIN)
        publish(uncertain)
        assertFalse(session.choose(uncertain, cloud))
        assertFalse(session.useCode(uncertain))
        repeat(4) { publish(waiting) }
        assertEquals(waiting, session.state)
        val terminal = CompanionCallStatus(CompanionCallPhase.NOBODY, id, offers = listOf(cloud))
        publish(terminal)
        assertEquals(listOf(cloud), host.calls)
        assertTrue(session.useCode(terminal))
        assertFalse(session.useCode(terminal))
        assertEquals(1, host.codes)
        assertNull(session.state)
    }

    @Test fun aNameOnAnotherDeviceDoesNotGrantSendOrStop() {
        observe()
        val elsewhere = joined.copy(selected = false)
        publish(elsewhere)
        assertFalse(session.send(elsewhere, "hello") { fail() })
        assertFalse(session.cancel(elsewhere))
        assertFalse(session.choose(elsewhere, cloud))
        assertTrue(host.stops.isEmpty() && host.calls.isEmpty() && host.words.isEmpty())
    }

    @Test fun cancelFencesLateSendsAndNeverReplaysUnknownOutcomes() {
        observe()
        publish(joined)
        val answers = mutableListOf<Boolean>()
        for (bad in listOf("", "   ", "x".repeat(2001), "bad\u0000")) {
            assertFalse(session.send(joined, bad, answers::add))
        }
        val words = "  What next?\nExact words only.  "
        assertTrue(session.send(joined, words, answers::add))
        assertFalse(session.send(joined, words, answers::add))
        assertTrue(session.cancel(joined))
        assertFalse(session.cancel(joined))
        publish(CompanionCallStatus(CompanionCallPhase.CANCELLED, id))
        host.callbacks.single()(true)
        host.callbacks.single()(true)
        assertEquals(listOf(false), answers)
        assertEquals(listOf(words), host.words)
        assertEquals(listOf(id), host.stops)
        assertTrue(host.codes == 0 && host.calls.isEmpty())
    }

    @Test fun aFreshPageReadsStatusAgainAndNoPreviousGestureOrReplyCanFollowIt() {
        observe()
        publish(joined)
        assertTrue(session.send(joined, "ask") { fail() })
        visible = false
        assertNull(session.state)
        assertFalse(session.cancel(joined))
        session.close()
        visible = true
        observe(page.copy(id = "second", group = "new"))
        host.watchers.first()(joined)
        host.callbacks.single()(true)
        assertNull(session.state)
        assertEquals(1, host.closed)
        val fresh = joined.copy()
        publish(fresh)
        assertFalse(session.send(joined, "old") { fail() })
        val results = mutableListOf<Boolean>()
        assertTrue(session.send(fresh, "new", results::add))
        publish(fresh.copy(busy = true))
        host.callbacks.first()(false)
        host.callbacks.last()(true)
        assertEquals(listOf(true), results)
        assertEquals(listOf("ask", "new"), host.words)
        publish(CompanionCallStatus(CompanionCallPhase.LEFT, id))
        assertFalse(session.send(fresh, "again") { fail() })
        assertTrue(host.calls.isEmpty())
    }
}
