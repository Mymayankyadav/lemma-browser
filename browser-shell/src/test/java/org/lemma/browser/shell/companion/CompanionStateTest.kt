// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.CompanionOutline
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

class CompanionStateTest {
    private val now = Instant.parse("2026-12-08T10:00:00Z")
    private val page = CompanionTab("lesson-tab", "lesson-group", "https://reference.fixture.invalid/lesson")
    private val attachment = CompanionAttachment(UUID.fromString("7a9ea152-5f94-4351-a50d-bd83a5430471"), 7, now.plusSeconds(720))

    @Test fun settingsChooseOnlyTheirExpectedDefault() {
        assertNull(defaultChip(CompanionDefault.NOTHING, true))
        assertNull(defaultChip(CompanionDefault.SELECTION, false))
        assertEquals(CompanionChip.SELECTION, defaultChip(CompanionDefault.SELECTION, true))
        assertEquals(CompanionChip.VISIBLE_TEXT, defaultChip(CompanionDefault.VISIBLE_TEXT, false))
        assertEquals(CompanionChip.WHOLE_PAGE, defaultChip(CompanionDefault.PAGE_MAP, true))
    }

    @Test fun attachmentTruthExpiryAndRevocation() {
        val state = CompanionPresenceState()
        assertEquals(CompanionPresence.HandOff, state.current(now))
        state.confirmed(attachment, now)
        assertEquals(CompanionPresence.Listening(attachment), state.current(now.plusSeconds(719)))
        assertEquals(CompanionPresence.Lapsed(attachment.expiresAt), state.current(attachment.expiresAt))
        assertEquals(attachment, state.deactivate(now.plusSeconds(730)))
        state.confirmed(attachment, now.plusSeconds(740))
        assertEquals(CompanionPresence.Lapsed(attachment.expiresAt), state.current(now.plusSeconds(740)))
        val fresh = attachment.copy(version = 8, expiresAt = now.plusSeconds(1200))
        state.confirmed(fresh, now.plusSeconds(750))
        assertEquals(CompanionPresence.Listening(fresh), state.current(now.plusSeconds(751)))
        state.confirmed(null, now.plusSeconds(760))
        assertEquals(CompanionPresence.Lapsed(now.plusSeconds(760)), state.current(now.plusSeconds(760)))
        state.confirmed(fresh, now.plusSeconds(761))
        assertEquals(CompanionPresence.Lapsed(now.plusSeconds(760)), state.current(now.plusSeconds(761)))
    }

    @Test fun s2BundledRulesRefuseNeverAskIncludingSubdomainsAndHttp() {
        val access = CompanionAccess(RuleEngine(RuleDefaults.bundled())::requestable)
        for (address in listOf("https://never-ask.fixture.invalid/payment", "http://login.never-ask.fixture.invalid/",
            "https://NEVER-ASK.FIXTURE.INVALID.:4443/", "https://restricted.fixture.invalid/")) {
            assertEquals("refused:never_ask", access.refusal(page.copy(address = address))?.wire)
        }
        assertEquals(CaptureRefusal.PRIVATE, access.refusal(page, private = true))
        assertNull(access.refusal(page))
    }

    @Test fun s3StagingAndDiscardingNeverStartAWireRequest() {
        val relay = NoWriteRelay()
        val sender = CompanionSender(relay, Executor(Runnable::run)) { now }
        val opened = CompanionThread()
        opened.draft = "What is on this page?"
        val picked = CaptureDraft(page, CaptureKind.ELEMENT, safeUrl = page.address, text = "Plan table")
        val drawn = CaptureDraft(page, CaptureKind.AREA, safeUrl = page.address)
        val context = CompanionDrafts()
        context.openSheet()
        assertTrue(context.stage(CompanionChip.ELEMENT, listOf(picked)))
        assertTrue(context.stage(CompanionChip.AREA, listOf(drawn)))
        sender.forget()
        context.closeSheet()
        assertTrue(context.chips.isEmpty())
        assertFalse(context.stage(CompanionChip.AREA, listOf(drawn)))
        assertEquals(0, relay.authorizations)
        assertEquals(0, relay.writes)

        val noOwnerSend = runCatching {
            sender.send(page, opened.draft, listOf(picked, drawn), null, PageLabel(page.address, "Plans")) { false }
        }
        assertTrue(noOwnerSend.isFailure)
        assertEquals(0, relay.authorizations)
        assertEquals(0, relay.writes)
    }

    @Test fun aNewDraftHasADifferentRevisionFromTheQuestionInFlight() {
        val thread = CompanionThread().apply { draft = "Earlier question" }
        val sent = thread.draftRevision
        thread.draft = "Second draft"
        assertTrue(thread.draftRevision > sent)
        thread.newTopic()
        assertEquals("", thread.draft)
        assertTrue(thread.draftRevision > sent)
    }

    @Test fun startingANewTopicKeepsThePageForAGatewayAnswerToAnEarlierTurn() {
        val thread = CompanionThread()
        val topic = thread.topic
        val route = CompanionAnswerRoute(topic, page, emptyMap())
        thread.turns["QX7-K2P"] = route
        thread.newTopic()
        assertTrue(thread.topic > topic)
        assertEquals(route, thread.turns["QX7-K2P"])
        assertTrue(thread.messages.isEmpty())
    }

    @Test fun citationSourcesFollowTheCapturedTabAcrossBothReplyModes() {
        val other = page.copy(id = "other-tab", address = "https://general.fixture.invalid/other")
        val draft = CaptureDraft(other, CaptureKind.PAGE, safeUrl = other.address, elementIds = listOf("pm:other:heading"))
        val route = CompanionAnswerRoute(0, page, emptyMap()).from(listOf(draft))
        val thread = CompanionThread()
        thread.liveReply = route
        thread.turns["QX7-K2P"] = route
        val answer = CompanionSay("Other tab [1]", listOf(CompanionReference(1, "pm:other:heading", "")))
        thread.receive(answer, requireNotNull(thread.liveReply))
        thread.receive(answer, requireNotNull(thread.turns["QX7-K2P"]))
        assertTrue(thread.messages.all { it.page == page && it.referenceSources["pm:other:heading"] == other })
    }

    @Test fun unicodeSelectionQuestionAndOutlineLimitsPreserveWholeCharacters() {
        val exact = "🌿".repeat(8_000)
        assertEquals(SelectionText(exact, false), selectionText(exact))
        assertEquals(SelectionText(exact, true), selectionText(exact + "x"))
        assertTrue(validQuestion("🌿".repeat(2_000)))
        assertFalse(validQuestion("🌿".repeat(2_001)))
        assertFalse(validQuestion("a\u0000b"))
        val limited = CompanionOutline.render(listOf(CompanionOutline.Node.Element("table",
            listOf(CompanionOutline.Node.Element("td", listOf(CompanionOutline.Node.Text(exact)))))))
        assertTrue(limited.toByteArray().size <= 16 * 1024)
        assertTrue(limited.endsWith("</td></table>"))
        assertTrue(CompanionOutline.isClean(limited))
        assertFalse(limited.contains('\uFFFD'))
    }

    @Test fun s5OutlineDropsHiddenAndControlsAndEscapesRenderedText() {
        fun text(value: String) = CompanionOutline.Node.Text(value)
        fun element(tag: String, value: String) = CompanionOutline.Node.Element(tag, listOf(text(value)))
        val outline = CompanionOutline.render(listOf(
            element("h2", "Plans & pricing"),
            element("script", "script data"),
            element("style", "style data"),
            element("input", "input value"),
            element("p", "hidden").copy(hidden = true),
            element("div", "editable").copy(editable = true),
            element("label", "Password"),
            element("a", "Terms").copy(href = "https://reference.fixture.invalid/book"),
            element("a", "Unsafe").copy(href = "javascript:alert(1)"),
            element("img", "ignored").copy(alt = "\"Fire & water\""),
            element("pre", "<script> is prose"),
        ))
        assertEquals("<h2>Plans &amp; pricing</h2>Password<a href=\"https://reference.fixture.invalid/book\">Terms</a>" +
            "<a>Unsafe</a><img alt=\"&quot;Fire &amp; water&quot;\"><pre>&lt;script&gt; is prose</pre>", outline)
        assertTrue(CompanionOutline.isClean(outline))
        assertFalse(CompanionOutline.isClean("<p onmouseover=\"bad\">text</p>"))
        assertFalse(CompanionOutline.isClean("<a href=\"//fixture.invalid/browser\">text</a>"))
    }

    private class NoWriteRelay : CompanionTransport {
        var authorizations = 0
        var writes = 0
        override fun observe(receive: (CompanionEvent) -> Unit) = AutoCloseable { }
        override fun offerAttachCode(group: String) = error("Unexpected attach offer")
        override fun stop(group: String, attachment: CompanionAttachment) = Unit
        override fun ownerVisibility(visible: Boolean) = Unit
        override fun sendAuthority(group: String, attachment: CompanionAttachment?): CompletableFuture<CompanionSendAuthority> {
            authorizations++
            error("Unexpected Send authority")
        }
        override fun signedUpload(requestJson: String): CompletableFuture<String?> {
            writes++
            error("Unexpected upload")
        }
        override fun ownerMessage(sessionId: UUID, eventId: UUID, eventJson: String): CompletableFuture<Unit> {
            writes++
            error("Unexpected event")
        }
    }
}
