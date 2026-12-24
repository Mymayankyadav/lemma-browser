// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.ReadingTarget
import java.util.UUID
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

class GroupAskTest {
    private val pages = (1..6).map { ReadingTarget("p$it", "https://s$it.example/", "Page $it", true, 1L) }
    private val question = "Which one?"
    private val one = CompanionTab("p1", "study", pages[0].address, pages[0].title)
    private val two = CompanionTab("p2", "study", pages[1].address, pages[1].title)
    private val session = UUID.randomUUID()
    private val listener = CompanionAttachment(session, 1, Instant.MAX)
    private val executor = Executor { it.run() }
    private val events = mutableListOf<String>()
    private val relay = object : CompanionTransport {
        override fun observe(receive: (CompanionEvent) -> Unit) = error("No subscription")
        override fun offerAttachCode(group: String) = error("Never connect")
        override fun stop(group: String, attachment: CompanionAttachment) = Unit
        override fun ownerVisibility(visible: Boolean) = Unit
        override fun sendAuthority(group: String, attachment: CompanionAttachment?) =
            CompletableFuture.completedFuture(CompanionSendAuthority(UUID.randomUUID(), session, UUID.randomUUID(), 1, 1))
        override fun signedUpload(requestJson: String): CompletableFuture<String?> {
            events += requestJson
            return CompletableFuture.completedFuture(null)
        }
        override fun ownerMessage(sessionId: UUID, eventId: UUID, eventJson: String): CompletableFuture<Unit> {
            events += eventJson
            return CompletableFuture.completedFuture(Unit)
        }
    }
    private val sender = CompanionSender(relay, executor, Instant::now)
    private val grant = object : CompanionGroupReadPermit {
        var open = true
        override fun current() = open
        override fun close() { open = false }
    }

    @Test fun aSixthPageIsRefused() {
        val list = GroupAsk(pages)
        assertNull(list.take(question, pages))
        assertTrue(list.leaveOut(pages.first()))
        assertEquals(pages.drop(1), list.take(question, pages.drop(1)))
    }
    @Test fun aPrivatePageIsNeverSent() {
        val private = pages.last().copy(personal = false)
        val list = GroupAsk(pages.take(2) + private)
        assertEquals(1, list.privateCount)
        assertFalse(private in list.named)
        assertNull(list.take(question, list.chosen + private))
    }
    @Test fun nothingGoesBeforeTheTap() {
        val list = GroupAsk(pages)
        assertTrue(list.leaveOut(pages.first()))
        assertNull(list.take(" ", list.chosen))
        assertTrue(events.isEmpty())
    }
    @Test fun eachPageIsNamedFirst() {
        val list = GroupAsk(pages)
        val shown = list.chosen
        assertNull(list.take(question, shown.reversed()))
        assertNull(list.take(question, shown.drop(1) + shown.first().copy(title = "Other")))
        assertNull(list.take(question, shown.dropLast(1) + shown.last().copy(document = 2L)))
    }
    @Test fun readingOnly() {
        val send = GroupSend()
        val order = mutableListOf<String>()
        val docs = listOf(one, two).map { page ->
            GroupDocument(page, { true }) {
                order += page.id
                CompletableFuture.completedFuture(CaptureDraft(page, CaptureKind.PAGE, page.address, page.title,
                    text = "untrusted", elementIds = listOf("pm:${page.id}")))
            }
        }
        var route: CompanionAnswerRoute? = null
        send.start(one, listener, 0, question, docs, { _, _, done -> done(grant) }, sender, executor, { true }) {
            route = it
            send.close()
        }
        assertEquals(listOf("p1", "p2"), order)
        assertEquals(3, events.size)
        assertTrue(events.last().contains("owner_message"))
        assertFalse(grant.open)
        assertEquals(listOf(one, two), route?.tabs)
        val answer = CompanionSay("First\nSecond", listOf(CompanionReference(1, "pm:p1"), CompanionReference(2, "pm:p2")))
        assertEquals(listOf(1 to "First", 2 to "Second"), groupSentences(answer, checkNotNull(route).sources, listOf(one, two)))
    }
    @Test fun onceOnly() {
        val list = GroupAsk(pages)
        assertNotNull(list.take(question, list.chosen))
        assertNull(list.take(question, list.chosen))
    }
    @Test fun stopDuringAuthorizationPreventsEvenALocalRead() {
        val send = GroupSend()
        val doc = GroupDocument(one, { true }) { error("Retired") }
        send.start(one, listener, 0, question, listOf(doc), { _, _, done ->
            send.close()
            done(grant)
        }, sender, executor, { true }) { fail() }
        assertFalse(grant.open)
        assertTrue(events.isEmpty())
    }
}
