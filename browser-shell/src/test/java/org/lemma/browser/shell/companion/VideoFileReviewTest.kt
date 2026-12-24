// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.approvals.look.Assistant

/** Image decoding is exercised by the mounted fixture. This peer tags each distinct decoded image. */
class VideoFileReviewTest {
    private val page = CompanionTab("page", "study", "https://reference.fixture.invalid/lesson")
    private val question = "What is on the board?"
    private fun frame(mark: Int) = byteArrayOf(-1, -40, mark.toByte(), -1, -39)
    private fun encode(bytes: ByteArray) = CompanionJpeg(frame(bytes[2].toInt() + 32), 48, 48, emptyList())

    @Test fun onlyTheNineShownFileObjectsInTheSameOrderCanBeSubmitted() {
        val chosen = listOf(0, 1, 3, 4, 5, 7, 9, 12, 15)
        val inputs = chosen.map(::frame)
        val handedToDecoder = mutableListOf<ByteArray>()
        var drops = 0
        val batch = checkNotNull(VideoFileReview.take(page, inputs, question, { true }, { drops++ }))
        inputs.forEach { it.fill(0) }
        val files = checkNotNull(batch.prepare { raw ->
            handedToDecoder.add(raw)
            encode(raw)
        })
        assertEquals(page, batch.page)
        assertEquals(question, batch.question)
        assertEquals(chosen, files.map { checkNotNull(it.jpeg).bytes[2].toInt() - 32 })
        assertTrue(handedToDecoder.all { raw -> raw.all { it == 0.toByte() } })
        assertNull(batch.prepare { error("No second decode") })
        for (file in files) {
            assertEquals(CaptureKind.FILE, file.kind)
            assertEquals(page, file.page)
            assertTrue(file.safeUrl.isEmpty() && file.elementIds.isEmpty())
            assertNull(file.text)
            assertNull(file.video)
            assertNull(file.outline)
        }
        val composer = CompanionDrafts(null)
        composer.openSheet()
        assertTrue(composer.stage(CompanionChip.FILE, files))
        assertTrue(batch.accepts(page, composer.chips.values.flatten()))
        assertFalse(batch.accepts(page, files.drop(1)))
        assertFalse(batch.accepts(page, files.reversed()))
        assertFalse(batch.accepts(page, listOf(files.first().copy()) + files.drop(1)))
        assertTrue(composer.stage(CompanionChip.WHOLE_PAGE, listOf(CaptureDraft(page, CaptureKind.PAGE))))
        assertFalse(batch.accepts(page, composer.chips.values.flatten()))
        composer.closeSheet()
        batch.close()
        batch.close()
        assertEquals(1, drops)
        assertFalse(batch.accepts(page, files))
        assertTrue(files.all { file -> checkNotNull(file.jpeg).bytes.all { it == 0.toByte() } })
    }

    @Test fun aChosenAssistantIsNotAWatchAndTheSameConfirmedListenerMustStillBeCurrent() {
        val composer = CompanionDrafts(null)
        val expires = Instant.parse("2026-12-25T12:00:00Z")
        var now = expires.minusSeconds(30)
        val bound = CompanionAttachment(UUID.randomUUID(), 7, expires, ViewSessionMode.LIVE)
        var presence: CompanionPresence = CompanionPresence.Joined(Assistant.CLAUDE)
        var privateTab = false
        val access = CompanionAccess({ true })
        fun allowed() = composer.attachment(presence) == bound && now < expires &&
            access.captureRefusal(page, privateTab) == null
        fun take() = VideoFileReview.take(page, listOf(frame(4)), question, ::allowed, {})
        assertNull(composer.attachment(presence))
        assertNull(take())
        presence = CompanionPresence.Listening(bound)
        privateTab = true
        assertNull(take())
        privateTab = false
        val batch = checkNotNull(take())
        val files = checkNotNull(batch.prepare(::encode))
        assertTrue(batch.accepts(page, files))
        assertFalse(batch.accepts(page.copy(id = "another"), files))
        assertFalse(batch.accepts(page.copy(group = "changed"), files))
        assertFalse(batch.accepts(page.copy(address = page.address + "/new"), files))
        privateTab = true
        assertFalse(batch.accepts(page, files))
        privateTab = false
        presence = CompanionPresence.Listening(bound.copy(version = bound.version + 1))
        assertFalse(batch.accepts(page, files))
        presence = CompanionPresence.Listening(bound)
        now = expires
        assertFalse(batch.current())
        assertFalse(batch.accepts(page, files))
        batch.close()
    }

    @Test fun cancelBeforeOrDuringDecodeRetiresEverythingWithoutPublishingAPartialList() {
        val selection = listOf(frame(1), frame(4), frame(12))
        val unopened = checkNotNull(VideoFileReview.take(page, selection, question, { true }, {}))
        unopened.close()
        assertNull(unopened.prepare { error("Cancelled before decoder") })
        for (cancel in listOf(false, true)) {
            var count = 0
            var dropped = 0
            val decoded = mutableListOf<CompanionJpeg>()
            val batch = checkNotNull(VideoFileReview.take(page, selection, question, { true }, { dropped++ }))
            val result = batch.prepare { raw ->
                if (++count == 2) {
                    if (!cancel) return@prepare null
                    batch.close()
                    assertArrayEquals(frame(4), raw)
                }
                encode(raw).also { decoded.add(it) }
            }
            assertNull(result)
            assertEquals(2, count)
            assertTrue(decoded.isNotEmpty() && decoded.all { image -> image.bytes.all { it == 0.toByte() } })
            batch.close()
            assertEquals(1, dropped)
        }
    }

    @Test fun rawVideoMalformedOversizeAndAnExtraBoardFrameNeverEnterTheReview() {
        fun take(images: List<ByteArray>, text: String = question) =
            VideoFileReview.take(page, images, text, { true }, {})
        assertNull(take(emptyList()))
        assertNull(take(List(10, ::frame)))
        assertNull(take(listOf(frame(0), byteArrayOf(0, 0, 0, 16, 102, 116, 121, 112))))
        assertNull(take(listOf(frame(0), frame(1).dropLast(1).toByteArray())))
        val large = ByteArray(MAX_FILE_BYTES / 2 + 1).apply {
            this[0] = -1
            this[1] = -40
            this[lastIndex - 1] = -1
            this[lastIndex] = -39
        }
        assertNull(take(listOf(large, large)))
        for (text in listOf(" ", "x".repeat(QUESTION_LIMIT + 1), "a\u0000b")) assertNull(take(listOf(frame(1)), text))
        val emptyDraft = checkNotNull(take(List(4, ::frame), ""))
        assertFalse(validQuestion(emptyDraft.question))
        emptyDraft.close()
    }
}
