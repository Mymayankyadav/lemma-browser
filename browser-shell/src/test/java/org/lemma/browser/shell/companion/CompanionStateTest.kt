// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.CompanionOutline
import org.lemma.browser.approvals.look.Assistant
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

    @Test fun askValidationAndExpiryKeepTheReplyBoundToTheQuestion() {
        val ask = checkNotNull(CompanionAsk.validated("ask-1", "Which lecture?", listOf("One", "Two"), false, now.plusSeconds(60)))
        assertTrue(ask.accepts("One", now))
        assertFalse(ask.accepts("Other", now))
        assertTrue(ask.copy(allowText = true).accepts("Other", now))
        assertFalse(ask.accepts("One", ask.expiresAt))
        assertTrue(ask.expired(ask.expiresAt))
        assertNull(CompanionAsk.validated("ask-1", " ", emptyList(), true, now))
        assertNull(CompanionAsk.validated("ask-1", "Which?", listOf("1", "2", "3", "4"), false, now))
        val thread = CompanionThread()
        val route = CompanionAnswerRoute(thread.topic, page, emptyMap())
        val answer = CompanionSay("", emptyList(), ask = ask)
        thread.receive(answer, route, askAttachment = attachment)
        thread.receive(answer, route, askAttachment = attachment)
        assertEquals(1, thread.messages.size)
        assertEquals(attachment, thread.pendingAsk(now)?.askAttachment)
        assertNull(thread.pendingAsk(ask.expiresAt))
        thread.answeredAsks.add(ask.id)
        assertNull(thread.pendingAsk(now))
    }

    @Test fun expiredReplyDoesNotRequestAuthorizationOrSend() {
        val relay = NoWriteRelay()
        val sender = CompanionSender(relay, Executor(Runnable::run)) { now }
        val ask = CompanionAsk("ask-1", "Which?", listOf("One"), false, now)
        assertTrue(sender.answer(page, ask, "One", attachment, emptyList()) { true }.toCompletableFuture().isCompletedExceptionally)
        assertEquals(0, relay.authorizations)
        assertEquals(0, relay.requests)
    }

    @Test fun conversationLinksAreRevalidatedAgainstSentAndCurrentTabs() {
        val access = CompanionAccess({ true }) { it.contains("never-ask.fixture.invalid") }
        val other = page.copy(id = "lecture-2", address = "https://reference.fixture.invalid/lecture")
        val link = CompanionLink("Tab 2", tabRef = other.id)
        val sent = listOf(page, other)
        fun resolve(current: List<CompanionTab>, reopen: Boolean = false, seek: Boolean = false,
                    target: CompanionLink = link, advertised: List<CompanionTab> = sent) =
            resolveConversationLink(target, page.group, advertised, current, access, { reopen }, seek)
        assertEquals(CompanionLinkTarget(other, closed = false, outside = false), resolve(sent))
        assertNull(resolve(sent, advertised = listOf(page)))
        assertNull(resolve(sent + other))
        assertNull(resolve(listOf(page)))
        assertEquals(CompanionLinkTarget(other, closed = true, outside = false), resolve(listOf(page), reopen = true))
        val moved = other.copy(group = "elsewhere")
        assertEquals(CompanionLinkTarget(moved, closed = false, outside = true), resolve(listOf(page, moved)))
        assertNull(resolve(listOf(page, other.copy(address = "https://never-ask.fixture.invalid/pay"))))
        assertNull(resolve(sent, target = link.copy(seekSeconds = 751.0)))
        assertEquals(other, resolve(sent, seek = true, target = link.copy(seekSeconds = 751.0))?.tab)
    }

    @Test fun answerLinksOnlyResolveToUniqueEligibleTabsInTheCurrentGroup() {
        val access = CompanionAccess({ true }) { it.contains("never-ask.fixture.invalid") }
        val lecture = page.copy(id = "lecture-2", address = "https://reference.fixture.invalid/lecture")
        val outside = lecture.copy(id = "outside", group = "other-group")
        val refused = lecture.copy(id = "refused", address = "https://never-ask.fixture.invalid/pay")
        val tabs = listOf(page, lecture, outside, refused)
        val byRef = CompanionLink("Tab 2 · Lecture 7", tabRef = lecture.id)
        assertEquals(lecture, byRef.openTab(page.group, tabs, access))
        assertEquals(lecture, CompanionLink("Lecture", url = lecture.address).openTab(page.group, tabs, access))
        assertNull(byRef.openTab(page.group, tabs - lecture, access))
        assertNull(byRef.openTab(page.group, tabs + lecture.copy(id = lecture.id), access))
        assertNull(byRef.openTab(page.group, tabs.map { if (it.id == lecture.id) it.copy(group = "other") else it }, access))
        assertNull(byRef.openTab(page.group, tabs.map { if (it.id == lecture.id) it.copy(address = refused.address) else it }, access))
        assertNull(CompanionLink("Outside", tabRef = outside.id).openTab(page.group, tabs, access))
        assertNull(CompanionLink("Refused", tabRef = refused.id).openTab(page.group, tabs, access))
        assertNull(CompanionLink("Refused URL", url = refused.address).openTab(page.group, tabs, access))
        assertNull(byRef.copy(seekSeconds = 751.0).openTab(page.group, tabs, access))
    }

    @Test fun answerLinkShapeRejectsMalformedTargetsAndTimes() {
        val valid = CompanionLink("📚".repeat(40), tabRef = "lecture-2")
        assertTrue(valid.valid())
        assertTrue(valid.copy(seekSeconds = 751.0).valid())
        assertFalse(valid.copy(label = "📚".repeat(41)).valid())
        assertFalse(valid.copy(label = "").valid())
        assertFalse(valid.copy(label = "Go\u202eto tab").valid())
        assertFalse(valid.copy(tabRef = null).valid())
        assertFalse(valid.copy(url = page.address).valid())
        assertFalse(valid.copy(tabRef = "../other").valid())
        assertFalse(CompanionLink("Bad", url = "javascript:alert(1)").valid())
        assertFalse(CompanionLink("Bad", url = "https://user:pass@reference.fixture.invalid/").valid())
        assertFalse(valid.copy(seekSeconds = -1.0).valid())
        assertFalse(valid.copy(seekSeconds = Double.NaN).valid())
        assertFalse(valid.copy(seekSeconds = Double.POSITIVE_INFINITY).valid())
    }

    @Test fun turnTabListContainsOnlyEligibleGroupOriginsAndExactlyOneActiveTab() {
        val access = CompanionAccess({ true }) { it.contains("never-ask.fixture.invalid") }
        val active = page.copy(address = page.address + "?token=local#chapter")
        val other = page.copy(id = "other", address = "https://reference.fixture.invalid:8443/a?x=y", title = "Other\u0000 tab")
        val blocked = other.copy(id = "blocked", address = "https://never-ask.fixture.invalid/login")
        val outside = other.copy(id = "outside", group = "another-group")
        val list = turnTabs(active, listOf(other, active.copy(title = "Lecture 7"), blocked, outside), access)
        assertEquals(listOf(
            CompanionTurnTab("other", "Other tab", "https://reference.fixture.invalid:8443", false),
            CompanionTurnTab(active.id, "Lecture 7", "https://reference.fixture.invalid", true)
        ), list)
        assertTrue(turnTabs(blocked, listOf(blocked, active), access).isEmpty())
        assertEquals(listOf(CompanionTurnTab(active.id, "", "https://reference.fixture.invalid", true)),
            turnTabs(active, emptyList(), access))
        assertFalse(turnTabs(active, listOf(active, active), access).any(CompanionTurnTab::active))
    }

    @Test fun settingsChooseOnlyTheirExpectedDefault() {
        assertNull(defaultChip(CompanionDefault.NOTHING, true))
        assertNull(defaultChip(CompanionDefault.SELECTION, false))
        assertEquals(CompanionChip.SELECTION, defaultChip(CompanionDefault.SELECTION, true))
        assertEquals(CompanionChip.VISIBLE_TEXT, defaultChip(CompanionDefault.VISIBLE_TEXT, false))
        assertEquals(CompanionChip.WHOLE_PAGE, defaultChip(CompanionDefault.PAGE_MAP, true))
    }

    @Test fun callsFollowPersonalGroupsButOnlyTheOriginalCodeGrantsAWatch() {
        val first = CompanionPresenceState().apply { confirmed(attachment, now) }
        val second = CompanionPresenceState()
        val call = UUID.randomUUID()
        for (who in Assistant.entries) {
            val joined = CompanionCallStatus(CompanionCallPhase.JOINED, call, who, selected = true)
            for (group in listOf(first, second)) {
                val display = joined.presence(group.current(now))
                assertEquals(CompanionPresence.Joined(who), display)
                assertEquals(who, lineRecipient(display, now, true, true, true))
                assertNull(lineRecipient(display, now, false, true, true))
                assertNull(lineRecipient(display, now, true, false, true))
                assertNull(lineRecipient(display, now, true, true, false))
            }
        }
        assertEquals(CompanionPresence.Listening(attachment), first.current(now))
        assertEquals(CompanionPresence.HandOff, second.current(now))
        for (phase in listOf(CompanionCallPhase.WAITING, CompanionCallPhase.NOBODY, CompanionCallPhase.LEFT)) {
            val display = CompanionCallStatus(phase, call).presence(first.current(now))
            assertNull(lineRecipient(display, now, true, true, true))
        }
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
            assertEquals("refused:never_ask", access.captureRefusal(page.copy(address = address))?.wire)
        }
        assertEquals(CaptureRefusal.PRIVATE, access.refusal(page, private = true))
        assertNull(access.refusal(page))
    }

    @Test fun onlyEligibleHttpsDocumentsCanSupplyPageCaptures() {
        val access = CompanionAccess({ true })
        val http = page.copy(address = page.address.replaceFirst("https:", "http:"))
        assertNull(access.refusal(http))
        assertEquals(CaptureRefusal.UNAVAILABLE, access.captureRefusal(http))
        assertNull(access.captureRefusal(page))
        assertEquals(CaptureRefusal.PRIVATE, access.captureRefusal(page, private = true))
        assertNull(CompanionWire.captureUrl(CaptureKind.PAGE, ""))
        assertEquals("", CompanionWire.captureUrl(CaptureKind.FILE, ""))
    }

    @Test fun localPinsKeepEncodedPagePathsWithoutQueryOrFragment() {
        val uri = checkNotNull(webUri("http://reference.fixture.invalid/plans%2Fannual?local=query#view"))
        assertEquals("http://reference.fixture.invalid/plans%2Fannual", localPageAddress(uri))
    }

    @Test fun s3StagingAndDiscardingNeverStartAWireRequest() {
        val relay = NoWriteRelay()
        val sender = CompanionSender(relay, Executor(Runnable::run)) { now }
        val question = "What is on this page?"
        val picked = CaptureDraft(page, CaptureKind.ELEMENT, safeUrl = page.address, text = "Plan table")
        val drawn = CaptureDraft(page, CaptureKind.AREA, safeUrl = page.address)
        fun assertLocal() {
            assertEquals(0, relay.authorizations)
            assertEquals(0, relay.requests)
            assertEquals(0, relay.captureRows)
        }
        val context = CompanionDrafts(sender)
        context.openSheet()
        assertLocal()
        assertTrue(context.stage(CompanionChip.ELEMENT, listOf(picked)))
        assertLocal()
        assertTrue(context.stage(CompanionChip.AREA, listOf(drawn)))
        assertEquals(listOf(picked, drawn), context.chips.values.flatten())
        assertLocal()
        context.closeSheet()
        assertTrue(context.chips.isEmpty())
        assertFalse(context.stage(CompanionChip.AREA, listOf(drawn)))
        assertLocal()

        fun send() = context.send(page, question, null, PageLabel(page.address, "Plans")) { true }
        assertTrue(runCatching { send() }.isFailure)
        assertLocal()
        context.openSheet()
        assertTrue(send().toCompletableFuture().isCompletedExceptionally)
        assertEquals(1, relay.authorizations)
        assertEquals(0, relay.requests)
    }

    @Test fun handOffAnswersRetainTheirPageAcrossTopicsAndAreConsumedOnce() {
        val thread = CompanionThread()
        val answer = CompanionSay("The annual plan is cheaper.", emptyList())
        thread.rememberHandOff("QX7-K2P", CompanionAnswerRoute(thread.topic, page, emptyMap()))
        thread.newTopic()
        thread.draft = "A different question"
        assertEquals(page, thread.receiveHandOff("QX7-K2P", answer) { true })
        assertTrue(thread.messages.isEmpty())
        assertEquals("A different question", thread.draft)
        assertNull(thread.receiveHandOff("QX7-K2P", answer) { true })

        val otherPage = page.copy(id = "another-tab")
        thread.rememberHandOff("QX8-K2P", CompanionAnswerRoute(thread.topic, otherPage, emptyMap()))
        assertEquals(otherPage, thread.receiveHandOff("QX8-K2P", answer) { true })
        assertEquals(CompanionMessage(answer = answer, page = otherPage), thread.messages.single())
        thread.rememberHandOff("QX9-K2P", CompanionAnswerRoute(thread.topic, page, emptyMap()))
        assertNull(thread.receiveHandOff("QX9-K2P", answer) { false })
        assertEquals(1, thread.messages.size)
    }

    @Test fun recreatedHandOffRestoresTheReplyAndReferenceOnTheOriginalPage() {
        val thread = CompanionThread()
        val saved = page.copy(title = "Compare plans")
        val answer = CompanionSay("The annual plan costs less [1].", listOf(CompanionReference(1, "pm:plans")))
        assertEquals(saved, thread.receiveHandOff("QX7-K2P", answer, saved) { true })
        val otherPage = page.copy(address = "https://reference.fixture.invalid/book")
        assertTrue(thread.messagesFor(otherPage).isEmpty())
        assertTrue(thread.messagesFor(page.copy(group = "other-group")).isEmpty())

        val returned = page.copy(id = "restored-tab", address = page.address + "#plans")
        val message = thread.messagesFor(returned).single()
        assertEquals(answer, message.answer)
        assertEquals(returned, message.page)
        assertEquals(saved, message.pinPage)
        assertTrue(thread.messagesFor(otherPage).isEmpty())

        thread.newTopic()
        assertTrue(thread.messagesFor(returned).isEmpty())
        thread.receiveHandOff("QX8-K2P", answer, saved) { true }
        assertTrue(thread.messagesFor(returned).isEmpty())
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

    @Test fun citationSourcesFollowTheCapturedTabAcrossBothReplyModes() {
        val other = page.copy(id = "other-tab", address = "https://general.fixture.invalid/other")
        val draft = CaptureDraft(other, CaptureKind.PAGE, safeUrl = other.address, elementIds = listOf("pm:other:heading"))
        val route = CompanionAnswerRoute(0, page, emptyMap()).from(listOf(draft))
        val thread = CompanionThread()
        thread.liveReply = route
        thread.rememberHandOff("QX7-K2P", route)
        val answer = CompanionSay("Other tab [1]", listOf(CompanionReference(1, "pm:other:heading", "")))
        thread.receive(answer, requireNotNull(thread.liveReply))
        assertEquals(page, thread.receiveHandOff("QX7-K2P", answer) { true })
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
        var requests = 0
        var captureRows = 0
        override fun observe(receive: (CompanionEvent) -> Unit) = AutoCloseable { }
        override fun offerAttachCode(group: String) = error("Unexpected attach offer")
        override fun stop(group: String, attachment: CompanionAttachment) = Unit
        override fun ownerVisibility(visible: Boolean) = Unit
        override fun sendAuthority(group: String, attachment: CompanionAttachment?): CompletableFuture<CompanionSendAuthority> {
            authorizations++
            return CompletableFuture<CompanionSendAuthority>().apply { completeExceptionally(IllegalStateException("Offline relay")) }
        }
        override fun signedUpload(requestJson: String): CompletableFuture<String?> {
            requests++
            captureRows++
            error("Unexpected upload")
        }
        override fun ownerMessage(sessionId: UUID, eventId: UUID, eventJson: String): CompletableFuture<Unit> {
            requests++
            error("Unexpected event")
        }
    }
}
