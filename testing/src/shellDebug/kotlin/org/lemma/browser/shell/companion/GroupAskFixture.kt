// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.json.JSONObject
import org.lemma.browser.agent.watch.ViewStepWire
import org.lemma.browser.agent.watch.ViewStepDecode
import org.lemma.browser.shell.ReadingTarget
import java.util.UUID
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

class GroupAskFixture {
    private fun assertEquals(expected: Any?, actual: Any?) = check(expected == actual)
    private fun assertTrue(value: Boolean) = check(value)
    private fun assertFalse(value: Boolean) = check(!value)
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

    fun readingOnly() {
        val wire = JSONObject("""{"kind":"guide","boxes":[{"element_id":"pm:p1","from":"lemma","title":"Name","text":"As shown","words":"Orchid"}]}""")
        check(ViewStepWire.decode(wire) is ViewStepDecode.Valid)
        wire.getJSONArray("boxes").getJSONObject(0).put("from", "you")
        check(ViewStepWire.decode(wire) is ViewStepDecode.Refused)

        val send = GroupSend()
        val order = mutableListOf<String>()
        val docs = listOf(one, two).map { page ->
            GroupDocument(page, { true }) {
                order += page.id
                CompletableFuture.completedFuture(CaptureDraft(page, CaptureKind.PAGE, page.address, "[redacted]",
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
        assertEquals(listOf("1. [redacted]", "2. [redacted]"), events.take(2).map {
            JSONObject(it).getJSONObject("capture").getString("title")
        })
        assertFalse(events.any { one.title in it || two.title in it })
        assertTrue(events.last().contains("owner_message"))
        assertFalse(grant.open)
        assertEquals(listOf(one, two), route?.tabs)
        val answer = CompanionSay("First\nSecond", listOf(CompanionReference(1, "pm:p1"), CompanionReference(2, "pm:p2")))
        assertEquals(listOf(1 to "First", 2 to "Second"), groupSentences(answer, checkNotNull(route).sources, listOf(one, two)))
    }
}
