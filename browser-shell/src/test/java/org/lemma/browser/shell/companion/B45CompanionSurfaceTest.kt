// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.R

/** B45 · what the Ask sheet shows when there is nothing to ask about, and the choice surfaces of the Companion. */
class B45CompanionSurfaceTest {
    @Test fun aPageThatCanBeAskedAboutHasNoUnavailableState() {
        assertNull(askUnavailable(null))
    }

    @Test fun neverAskSitesAndOtherRefusalsAreDifferentStates() {
        assertEquals(AskUnavailable.NEVER_ASK, askUnavailable(CaptureRefusal.NEVER_ASK))
        for (refusal in listOf(CaptureRefusal.PRIVATE, CaptureRefusal.UNAVAILABLE, CaptureRefusal.LIMIT)) {
            assertEquals(refusal.name, AskUnavailable.PAGE, askUnavailable(refusal))
        }
    }

    @Test fun everyUnavailableStateHasItsOwnWordsAndNeverAnEmptySheet() {
        val page = AskUnavailable.PAGE.copy()
        val never = AskUnavailable.NEVER_ASK.copy()
        assertEquals(R.string.b45_unavailable_title, page.title)
        assertEquals(R.string.b45_unavailable_page, page.detail)
        assertEquals(R.string.companion_never, never.title)
        assertEquals(R.string.b45_unavailable_never, never.detail)
        assertNotEquals(page, never)
        // A state the panel could not name still explains itself.
        assertEquals(page, (null as AskUnavailable?).copy())
    }

    @Test fun aWaitingCallNobodyCameAndLeftEachHaveTheirOwnWords() {
        val xml = File("src/main/res/values/line_recipient.xml").readText()
        val words = listOf("line_call_waiting", "line_call_nobody", "line_call_left").map { name ->
            Regex("""<string name="$name">(.*?)</string>""").find(xml)?.groupValues?.get(1).orEmpty()
        }
        assertTrue(words.all { it.isNotBlank() })
        assertEquals(3, words.distinct().size)
        assertEquals(R.string.line_call_waiting, CompanionCallPhase.WAITING.callWords())
        assertEquals(R.string.line_call_nobody, CompanionCallPhase.NOBODY.callWords())
        assertEquals(R.string.line_call_left, CompanionCallPhase.LEFT.callWords())
    }

    @Test fun theOverflowOfASheetOffersTheThreeHeightsAndASidePanelDoesNot() {
        assertEquals(listOf(OverflowAction.NEW_TOPIC, OverflowAction.PEEK, OverflowAction.HALF, OverflowAction.FULL, OverflowAction.HIDE),
            overflowActions(side = false))
        assertEquals(listOf(OverflowAction.NEW_TOPIC, OverflowAction.HIDE), overflowActions(side = true))
    }

    @Test fun addContextAndTheOverflowAreV12SheetsOnlyWithTheV12Look() {
        assertTrue(usesV12ChoiceSheet(true))
        assertFalse("The earlier look keeps its dialog", usesV12ChoiceSheet(false))
    }

    @Test fun everyAddContextKindHasALabelAndAnIcon() {
        for (chip in CompanionChip.values()) {
            assertTrue(chip.name, chip.label() != 0)
            chip.v12Icon()
        }
    }

    @Test fun theUnavailableAndFailureWordsAreShippedAndNeverBlank() {
        val xml = File("ask/src/main/res/values/b45_companion.xml").readText()
        for (name in listOf("b45_unavailable_title", "b45_unavailable_page", "b45_unavailable_never", "b45_keep_failed_title",
            "b45_keep_failed_detail", "b45_try_again", "b45_close")) {
            val body = Regex("""<string name="$name">(.*?)</string>""").find(xml)?.groupValues?.get(1)
            assertTrue("$name is missing or blank", !body.isNullOrBlank())
        }
    }
}

/** B45 · Send to Claude always reaches Claude: the hand-off prompt and when it is used. */
class B45HandoffFallbackTest {
    private val page = CompanionTab("t", "g", "https://reference.fixture.invalid/lesson", "Lesson")
    private val label = PageLabel("https://reference.fixture.invalid/lesson", "Lesson 4: Orchids")

    @Test fun thePromptCarriesTheQuestionThePageTitleAndAddressAndTheAttachmentText() {
        val selection = CaptureDraft(page, CaptureKind.SELECTION, safeUrl = label.url, safeTitle = label.title, text = "Orchids need indirect light.")
        val prompt = handoffPrompt("Why is this?", label, listOf(selection))
        assertTrue(prompt.startsWith("Why is this?"))
        assertTrue(prompt, "About this page: Lesson 4: Orchids (https://reference.fixture.invalid/lesson)" in prompt)
        assertTrue(prompt, "Selected text" in prompt && "Orchids need indirect light." in prompt)
    }

    @Test fun aQuestionWithNoPageStillGoesAlone() {
        assertEquals("Why?", handoffPrompt("Why?", PageLabel("", ""), emptyList()))
    }

    @Test fun anAddressThatIsNotAWebPageNeverEntersThePrompt() {
        val prompt = handoffPrompt("Why?", PageLabel("https://user:secret@host.invalid/x", "T"), emptyList())
        assertFalse(prompt, "secret" in prompt)
        assertEquals("Why?\n\nAbout this page: T", prompt)
    }

    @Test fun picturesAreNamedAsNotIncludedInsteadOfDroppedSilently() {
        val image = CaptureDraft(page, CaptureKind.IMAGE, safeUrl = label.url)
        val prompt = handoffPrompt("What is this?", label, listOf(image, image))
        assertTrue(prompt, prompt.endsWith("Not included (paste in the chat): Image"))
    }

    @Test fun longAttachmentsAreCutButTheQuestionIsNeverTrimmed() {
        val question = "q".repeat(QUESTION_LIMIT)
        val big = CaptureDraft(page, CaptureKind.PAGE, safeUrl = label.url, text = "x".repeat(50_000))
        val prompt = handoffPrompt(question, label, listOf(big, big, big, big))
        assertTrue(prompt.startsWith(question))
        assertTrue(prompt.codePointCount(0, prompt.length) <= HANDOFF_PROMPT_LIMIT + 1)
        assertTrue("…" in prompt)
    }

    @Test fun everyFailureExceptTheOwnersRefusalsFallsBackToTheLink() {
        assertFalse(handoffFallbackApplies(null))
        assertTrue(handoffFallbackApplies(IllegalStateException("Could not send")))
        assertTrue(handoffFallbackApplies(java.util.concurrent.CompletionException(RuntimeException("relay down"))))
        assertFalse(handoffFallbackApplies(CaptureRefused(CaptureRefusal.NEVER_ASK)))
        assertFalse(handoffFallbackApplies(java.util.concurrent.CompletionException(CaptureRefused(CaptureRefusal.LIMIT))))
    }

    @Test fun theHostLinkIsTriedFirstThenTheProviderLinkThenItFails() {
        val seen = mutableListOf<String>()
        assertEquals(HandoffOutcome.HOST, openHandoff("p", { seen.add("host:$it"); true }, { seen.add("link:$it"); true }) { "L$it" })
        assertEquals(listOf("host:p"), seen)
        seen.clear()
        assertEquals(HandoffOutcome.LINK, openHandoff("p", { false }, { seen.add(it); true }) { "https://claude.ai/new?q=$it" })
        assertEquals(listOf("https://claude.ai/new?q=p"), seen)
        assertEquals(HandoffOutcome.LINK, openHandoff("p", { error("host gone") }, { true }) { it })
        assertEquals(HandoffOutcome.FAILED, openHandoff("p", { false }, { error("no browser") }) { it })
    }
}

/** B45 · Add context on a real page: nothing selected guides, and every other failure says why. */
class B45PrepareFailureTest {
    private fun refused(stage: String?) = CaptureRefused(CaptureRefusal.UNAVAILABLE, stage)

    @Test fun selectionWithNothingSelectedGuidesInsteadOfEndingInAGenericLine() {
        val why = prepareFailure(refused("selection"), CompanionChip.SELECTION)
        assertEquals(PrepareFailure.NO_SELECTION, why)
        assertEquals(R.string.b45_no_selection_title, why.title)
        assertEquals(R.string.b45_no_selection, why.message)
    }

    @Test fun theGuidanceNamesTheWayOnAndTheWholePageChoice() {
        val xml = File("ask/src/main/res/values/b45_companion.xml").readText()
        val body = Regex("""<string name="b45_no_selection">(.*?)</string>""").find(xml)!!.groupValues[1]
        assertTrue(body, "Touch and hold" in body && "Selection" in body && "whole page" in body)
    }

    @Test fun aPageThatIsNotReadYetIsNotReportedAsNoSelection() {
        assertEquals(PrepareFailure.NOT_READY, prepareFailure(refused(STAGE_NOT_READY), CompanionChip.SELECTION))
        assertEquals(PrepareFailure.NOT_READY, prepareFailure(refused(STAGE_NOT_READY), CompanionChip.WHOLE_PAGE))
    }

    @Test fun aBusyPageTimingOutAndAnOversizedReplyEachHaveTheirOwnReason() {
        assertEquals(PrepareFailure.TOO_SLOW, prepareFailure(refused(STAGE_TIMEOUT), CompanionChip.WHOLE_PAGE))
        assertEquals(PrepareFailure.TOO_LARGE, prepareFailure(refused(STAGE_TOO_LARGE), CompanionChip.WHOLE_PAGE))
        assertEquals(PrepareFailure.TOO_SLOW, prepareFailure(refused(STAGE_TIMEOUT), CompanionChip.SELECTION))
    }

    @Test fun aFailedPictureOnAVideoPageNamesTheVideo() {
        assertEquals(PrepareFailure.VIDEO, prepareFailure(refused("paint-pending"), CompanionChip.VIDEO_MOMENT))
        assertEquals(PrepareFailure.PICTURE, prepareFailure(refused("paint-pending"), CompanionChip.AREA))
        assertEquals(PrepareFailure.PICTURE, prepareFailure(refused("mask-coverage"), CompanionChip.ELEMENT))
    }

    @Test fun aReplyForAnotherDocumentSaysThePageChanged() {
        assertEquals(PrepareFailure.PAGE_CHANGED, prepareFailure(refused("page"), CompanionChip.WHOLE_PAGE))
        assertEquals(PrepareFailure.PAGE_CHANGED, prepareFailure(refused("picker"), CompanionChip.IMAGE))
    }

    @Test fun theFailureIsFoundInsideWrappedExceptions() {
        val wrapped = java.util.concurrent.CompletionException(java.util.concurrent.CompletionException(refused(STAGE_TIMEOUT)))
        assertEquals(PrepareFailure.TOO_SLOW, prepareFailure(wrapped, CompanionChip.WHOLE_PAGE))
    }

    @Test fun anythingElseKeepsTheGenericWordsAndEveryReasonHasWords() {
        assertEquals(PrepareFailure.GENERIC, prepareFailure(IllegalStateException("x"), CompanionChip.WHOLE_PAGE))
        assertEquals("A selection that cannot be read means nothing is selected", PrepareFailure.NO_SELECTION,
            prepareFailure(IllegalStateException("no text"), CompanionChip.SELECTION))
        assertEquals(R.string.companion_pick_failed, PrepareFailure.GENERIC.message)
        assertEquals(PrepareFailure.values().size, PrepareFailure.values().map { it.message }.toSet().size)
    }

    @Test fun aBusyPageGetsLongerToBeReadThanALabel() {
        assertTrue(requestTimeoutMs("page") > requestTimeoutMs("label"))
        assertTrue(requestTimeoutMs("picker") >= 8_000)
        assertEquals(3_200L, requestTimeoutMs("end"))
    }
}
