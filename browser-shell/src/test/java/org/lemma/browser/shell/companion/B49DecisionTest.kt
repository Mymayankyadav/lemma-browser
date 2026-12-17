// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.chrome.requestProfileSwitch
import org.lemma.browser.shell.profiles.ProfileSwitchHost
import org.lemma.browser.shell.profiles.TabProfileKind

class B49DecisionTest {
    private val now = Instant.parse("2026-12-16T00:00:00Z")
    private val owner = CompanionTab("tab-1", "notes", "https://fixture.invalid/first")
    private val peer = owner.copy(id = "tab-2", address = "https://fixture.invalid/second")
    private val attachment = CompanionAttachment(UUID(0, 1), 4, now.plusSeconds(120))
    private val question = CompanionAsk("ask-7", "Which note?", listOf("First", "Second"), false, now.plusSeconds(60))
    private val answer = CompanionSay("The first note lists the options.",
        listOf(CompanionReference(1, "e1", "Options")), listOf(CompanionLink("Second note", peer.id)), question)
    private val thread = CompanionThread()
    private val route = CompanionAnswerRoute(thread.topic, owner, mapOf("e1" to owner), listOf(owner, peer))

    @Test fun stayKeepsTheQuestionAndSwitchOnlyRetiresTheDecision() {
        thread.receive(answer.copy(text = "Peer history", ask = null), route.copy(page = peer))
        val peerMessage = thread.messages.single()
        thread.messages.add(CompanionMessage(question = "Compare them", page = owner,
            chips = listOf(CompanionChip.FILE, CompanionChip.DRAWING), drawingPreview = byteArrayOf(1, 2),
            attachmentLabels = mapOf(CompanionChip.FILE to "notes.pdf")))
        val prompt = thread.messages.last()
        thread.receive(answer, route, pinPage = owner, askAttachment = attachment)
        val card = checkNotNull(thread.pendingAsk(now))
        val host = object : ProfileSwitchHost {
            override fun currentProfile() = TabProfileKind.PERSONAL
            override fun hasPendingWork() = thread.hasPendingDecision(owner.id, now)
            override fun switchProfile() = thread.cancelPendingDecision(owner.id, now)
        }

        // Stay dismisses the confirmation without invoking its positive action.
        var offered = false
        requestProfileSwitch(host) { offered = true }
        assertTrue(offered)
        assertSame(card, thread.pendingAsk(now))
        assertSame(attachment, card.askAttachment)
        assertFalse(thread.hasPendingDecision(peer.id, now))

        requestProfileSwitch(host) { switch -> switch() }
        assertNull(thread.pendingAsk(now))
        assertFalse(host.hasPendingWork())
        val history = thread.messagesFor(peer)
        assertEquals(3, history.size)
        assertSame(peerMessage, history[0])
        assertSame(prompt, history[1])
        assertSame(card.referenceSources, history[2].referenceSources)
        assertSame(card.linkTabs, history[2].linkTabs)
        assertEquals(card.copy(answer = answer.copy(ask = null), askAttachment = null,
            cancelledAsk = CancelledAsk(question.id, question.question)), history[2])
        assertFalse(question.id in thread.answeredAsks)

        // Neither an attachment renewal nor a returned hand-off can recreate the cancelled control.
        thread.receive(answer, route.copy(page = peer), askAttachment = attachment.copy(version = 5))
        thread.receiveHandOff("ignored", answer, peer) { true }
        assertEquals(history, thread.messagesFor(peer))
        assertNull(thread.pendingAsk(now))
    }

    @Test fun delayedCompletionCannotAnswerACancelledQuestionOrAffectAnOpenPeerQuestion() {
        val other = question.copy(id = "ask-8")
        thread.receive(answer.copy(ask = other), route.copy(page = peer), askAttachment = attachment)
        val otherCard = thread.messages.single()
        thread.receive(answer, route, askAttachment = attachment)
        thread.liveReply = route
        thread.answeringAsks.add(question.id)
        thread.cancelPendingDecision(owner.id, now)
        assertNull(thread.liveReply)
        assertFalse(thread.finishReply(question.id, owner, "First"))
        assertFalse(question.id in thread.answeredAsks)
        assertEquals(2, thread.messages.size)
        assertSame(otherCard, thread.pendingAsk(now))
        assertSame(attachment, otherCard.askAttachment)
        thread.answeringAsks.add(other.id)
        assertTrue(thread.finishReply(other.id, peer, "Second"))
        assertEquals("Second", thread.messages.last().question)
        assertNull(thread.pendingAsk(now))
    }

    @Test fun closedQuestionsAndAnotherTabsReplyStayUnchanged() {
        thread.receive(answer, route, askAttachment = attachment)
        thread.answeredAsks.add(question.id)
        thread.receive(answer.copy(ask = question.copy(id = "expired", expiresAt = now)), route)
        val history = thread.messages.toList()
        val other = route.copy(page = peer)
        thread.liveReply = other
        assertFalse(thread.hasPendingDecision(owner.id, now))
        thread.cancelPendingDecision(owner.id, now)
        assertSame(other, thread.liveReply)
        assertEquals(history, thread.messages)
    }
}
