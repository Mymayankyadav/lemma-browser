// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

class CompanionHandoffTest {
    private val now = Instant.parse("2026-12-10T10:00:00Z")
    private val page = CompanionTab("shared-tab", "shared-group", "https://reference.fixture.invalid/lesson")
    private val attachment = CompanionAttachment(UUID.fromString("7a9ea152-5f94-4351-a50d-bd83a5430471"), 7, now.plusSeconds(720))
    // The JVM tests isolate the entry from Android's image decoder. Actual JPEG decode, metadata
    // stripping and preview/upload identity are checked by testB41SharedPhotoHandoffWaitsForSend.
    private val encodedInput = byteArrayOf(-1, -40, 1, 2, 3, -1, -39)
    private val sanitized = CompanionJpeg(byteArrayOf(-1, -40, 4, 5, 6, -1, -39), 16, 12, emptyList())

    @Test fun missingCompanionRefusesBeforeStagingOrSending() {
        val h = Harness()
        assertFalse(CompanionHandoff.open(null, false, "Shared question", encodedInput))
        h.assertUnchanged()
        assertEquals(0, h.decodes)
    }

    @Test fun privateTabRefusesEvenIfAnEntryIsSupplied() {
        val h = Harness()
        assertFalse(CompanionHandoff.open(h.entry, true, "Shared question", encodedInput))
        h.assertUnchanged()
        assertEquals(0, h.pageReads)
        assertEquals(0, h.decodes)
    }

    @Test fun hostAskOffRefusesBeforeDecodingOrChangingTheDraft() {
        val h = Harness().apply { askOff = true }
        assertFalse(h.open())
        h.assertUnchanged()
        assertEquals(0, h.decodes)
    }

    @Test fun bundledNeverAskPolicyRefusesTheSharedPhoto() {
        val h = Harness().apply { current = page.copy(address = "https://never-ask.fixture.invalid/account") }
        assertFalse(h.open())
        h.assertUnchanged()
        assertEquals(0, h.decodes)
    }

    @Test fun absentOrIneligibleCurrentPageRetainsTheExistingPhotoPickerRules() {
        for (current in listOf(null, page.copy(address = "http://reference.fixture.invalid/lesson"))) {
            val h = Harness().apply { this.current = current }
            assertFalse(h.open())
            h.assertUnchanged()
            assertEquals(0, h.decodes)
        }
    }

    @Test fun overLimitBlankAndControlTextAreRefusedWithoutTrimmingOrTruncation() {
        for (text in listOf("🌿".repeat(QUESTION_LIMIT + 1), "a".repeat(QUESTION_LIMIT) + " ", " \n\t", "a\u0000b")) {
            val h = Harness()
            assertFalse(h.open(text = text))
            h.assertUnchanged()
            assertEquals(0, h.decodes)
        }
    }

    @Test fun exactCodePointLimitAndOriginalWhitespaceSurviveStaging() {
        for (text in listOf("🌿".repeat(QUESTION_LIMIT), "  Explain this photo\nwith its caption.\t  ")) {
            val h = Harness()
            assertTrue(h.open(text = text))
            assertEquals(text, h.thread.draft)
            assertEquals(text, h.drafts.question(h.thread.draft))
            h.assertLocal()
        }
    }

    @Test fun emptyNonJpegAndTruncatedInputAreRefusedBeforeDecode() {
        for (bytes in listOf(byteArrayOf(), "not a JPEG".toByteArray(), byteArrayOf(-119, 80, 78, 71),
            encodedInput.copyOf(encodedInput.size - 1), byteArrayOf(-1, -40))) {
            val h = Harness()
            assertFalse(h.open(jpeg = bytes))
            h.assertUnchanged()
            assertEquals(0, h.decodes)
        }
    }

    @Test fun photoInputLimitIsInclusiveAndOversizeNeverReachesTheDecoder() {
        val exact = ByteArray(MAX_FILE_BYTES).apply {
            this[0] = -1; this[1] = -40; this[lastIndex - 1] = -1; this[lastIndex] = -39
        }
        val h = Harness()
        assertTrue(h.open(jpeg = exact))
        assertEquals(MAX_FILE_BYTES, h.received?.size)
        h.assertLocal()
        val refused = Harness()
        val oversized = exact.copyOf(MAX_FILE_BYTES + 1).apply { this[lastIndex - 1] = -1; this[lastIndex] = -39 }
        assertFalse(refused.open(jpeg = oversized))
        refused.assertUnchanged()
        assertEquals(0, refused.decodes)
    }

    @Test fun decoderRefusalOfAnEnvelopeCorrectButInvalidJpegLeavesTheDraftUntouched() {
        val h = Harness().apply { decodeFailure = CaptureRefused(CaptureRefusal.UNAVAILABLE) }
        assertFalse(h.open(jpeg = byteArrayOf(-1, -40, 0, 0, -1, -39)))
        assertEquals(1, h.decodes)
        h.assertUnchanged()
    }

    @Test fun encoderSizeRefusalLeavesTheDraftUntouched() {
        val h = Harness().apply { decodeFailure = CaptureRefused(CaptureRefusal.LIMIT) }
        assertFalse(h.open())
        h.assertUnchanged()
    }

    @Test fun pageAndAskPolicyAreRecheckedAfterDecoding() {
        for (change in listOf<(Harness) -> Unit>({ it.askOff = true }, { it.current = page.copy(id = "other-tab") }, { it.current = null })) {
            val h = Harness()
            h.afterDecode = { change(h) }
            assertFalse(h.open())
            assertEquals(1, h.decodes)
            h.assertUnchanged()
        }
    }

    @Test fun newDraftReplacesOnlyUnsentContentAndRetainsCommittedConversationAndRoutes() {
        val h = Harness()
        val route = CompanionAnswerRoute(h.thread.topic, page, emptyMap())
        val previousTurn = CompanionWire.Turn("QX7-K2P", "Previous sent question", emptyList(),
            PageLabel(page.address, "Lesson"), "open", now.plusSeconds(900))
        h.thread.pendingLaunches[page] = previousTurn
        h.thread.liveReply = route
        h.thread.rememberHandOff(previousTurn.code, route)
        h.thread.presence.confirmed(attachment, now)
        val source = encodedInput.copyOf()
        assertTrue(h.open(text = "  A fresh question\n🌿  ", jpeg = source))
        assertEquals("  A fresh question\n🌿  ", h.thread.draft)
        assertEquals(0L, h.thread.topic)
        assertEquals(listOf(h.oldMessage), h.thread.messages)
        assertEquals(previousTurn, h.thread.pendingLaunches[page])
        assertEquals(route, h.thread.liveReply)
        assertEquals(CompanionPresence.Listening(attachment), h.thread.presence.current(now))
        assertTrue(h.drafts.open && h.drafts.handOff)
        assertNull(h.drafts.attachment(h.thread.presence.current(now)))
        assertEquals(setOf(CompanionChip.FILE), h.drafts.chips.keys)
        val photo = h.drafts.chips.values.flatten().single()
        assertEquals(page, photo.page)
        assertEquals(CaptureKind.FILE, photo.kind)
        assertEquals("Photo", photo.safeTitle)
        assertEquals("", photo.safeUrl)
        assertNull(photo.text)
        assertNull(photo.outline)
        assertTrue(photo.elementIds.isEmpty())
        assertSame(sanitized, photo.jpeg)
        assertNotSame(source, h.received)
        source.fill(0)
        assertArrayEquals(encodedInput, h.received)
        assertArrayEquals(sanitized.bytes, photo.jpeg!!.bytes)
        assertEquals(page, h.thread.receiveHandOff(previousTurn.code, CompanionSay("Earlier answer", emptyList())) { true })
        h.assertLocal()
    }

    @Test fun repeatedHandoffsReplaceTheSinglePhotoAndOnlyExplicitSendRequestsAuthority() {
        val h = Harness()
        assertTrue(h.open("First share"))
        assertTrue(h.open("Second share"))
        assertEquals("Second share", h.thread.draft)
        assertEquals(1, h.drafts.chips.values.flatten().size)
        h.assertLocal()
        val send = h.drafts.send(page, h.drafts.question(h.thread.draft), attachment, PageLabel("", "")) { true }
        assertTrue(send.toCompletableFuture().isCompletedExceptionally)
        assertEquals(listOf<CompanionAttachment?>(null), h.relay.authorizations)
        assertEquals(0, h.relay.writes)
    }

    @Test fun discardRemovesTheSharedTextPhotoAndModeTogetherButOrdinaryTextSurvives() {
        val h = Harness()
        assertTrue(h.open())
        h.drafts.closeSheet()
        assertEquals("", h.thread.draft)
        assertTrue(h.drafts.chips.isEmpty())
        assertFalse(h.drafts.open || h.drafts.handOff)
        h.drafts.openSheet()
        assertEquals(attachment, h.drafts.attachment(CompanionPresence.Listening(attachment)))
        h.thread.draft = "Ordinary draft"
        h.drafts.closeSheet()
        assertEquals("Ordinary draft", h.thread.draft)
        h.assertLocal()
    }

    @Test fun navigationClearsTheOriginalShareOwnerEvenWhenAnotherThreadIsSelected() {
        val h = Harness()
        assertTrue(h.open())
        val other = CompanionThread().apply { draft = "Another group's draft" }
        h.drafts.clear()
        assertEquals("", h.thread.draft)
        assertEquals("Another group's draft", other.draft)
        assertFalse(h.drafts.handOff)
        h.assertLocal()
    }

    @Test fun successfulSendCleanupPreservesANewerQuestionRevision() {
        val h = Harness()
        assertTrue(h.open("Question being sent"))
        val sentRevision = h.thread.draftRevision
        h.thread.draft = "A newer question opened while Send was pending"
        assertTrue(h.thread.draftRevision > sentRevision)
        h.drafts.clear(discardQuestion = false)
        assertEquals("A newer question opened while Send was pending", h.thread.draft)
        assertTrue(h.drafts.chips.isEmpty())
        assertFalse(h.drafts.handOff)
        h.assertLocal()
    }

    private inner class Harness {
        var current: CompanionTab? = page
        var askOff = false
        var decodes = 0
        var pageReads = 0
        var received: ByteArray? = null
        var decodeFailure: Exception? = null
        var afterDecode: () -> Unit = { }
        val relay = RecordingRelay()
        val drafts = CompanionDrafts(CompanionSender(relay, Executor(Runnable::run)) { now })
        val oldMessage = CompanionMessage(question = "Already sent", page = page)
        val thread = CompanionThread().apply { draft = "Existing draft"; messages.add(oldMessage) }
        val oldChip = CaptureDraft(page, CaptureKind.PAGE, safeUrl = page.address, text = "Existing page context")
        init { drafts.openSheet(); check(drafts.stage(CompanionChip.WHOLE_PAGE, listOf(oldChip))) }
        private val policy = CompanionAccess(RuleEngine(RuleDefaults.bundled())::requestable) { askOff }
        val entry = CompanionHandoff(
            currentPage = { pageReads++; current }, access = policy,
            preparePhoto = { tab, bytes ->
                decodes++
                received = bytes
                decodeFailure?.let { throw it }
                afterDecode()
                CaptureDraft(tab, CaptureKind.FILE, safeTitle = "Photo", jpeg = sanitized)
            },
            present = { it.install(thread, drafts); true },
        )
        fun open(text: String = "Shared question", jpeg: ByteArray = encodedInput) =
            CompanionHandoff.open(entry, false, text, jpeg)
        fun assertLocal() { assertTrue(relay.authorizations.isEmpty()); assertEquals(0, relay.writes) }
        fun assertUnchanged() {
            assertEquals("Existing draft", thread.draft)
            assertEquals(0L, thread.topic)
            assertEquals(listOf(oldMessage), thread.messages)
            assertEquals(mapOf(CompanionChip.WHOLE_PAGE to listOf(oldChip)), drafts.chips)
            assertFalse(drafts.handOff)
            assertLocal()
        }
    }

    private class RecordingRelay : CompanionTransport {
        val authorizations = mutableListOf<CompanionAttachment?>()
        var writes = 0
        override fun observe(receive: (CompanionEvent) -> Unit) = AutoCloseable { }
        override fun offerAttachCode(group: String) = error("Unexpected attach offer")
        override fun stop(group: String, attachment: CompanionAttachment) = error("Unexpected Stop")
        override fun ownerVisibility(visible: Boolean) = error("Unexpected visibility request")
        override fun sendAuthority(group: String, attachment: CompanionAttachment?): CompletableFuture<CompanionSendAuthority> {
            authorizations.add(attachment)
            return CompletableFuture<CompanionSendAuthority>().apply { completeExceptionally(IllegalStateException("Offline fixture")) }
        }
        override fun signedUpload(requestJson: String): CompletableFuture<String?> { writes++; error("Unexpected upload") }
        override fun ownerMessage(sessionId: UUID, eventId: UUID, eventJson: String): CompletableFuture<Unit> {
            writes++; error("Unexpected owner message")
        }
    }
}
