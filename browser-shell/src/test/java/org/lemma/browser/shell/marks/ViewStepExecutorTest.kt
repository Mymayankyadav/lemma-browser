// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.watch.CaptureRect
import org.lemma.browser.agent.watch.FrozenCapture
import org.lemma.browser.agent.watch.MarkTarget
import org.lemma.browser.agent.watch.MarkType
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.PageMark
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewRefusal
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.ViewStep
import org.lemma.browser.agent.watch.ViewStepExecutor
import org.lemma.browser.agent.watch.WatchItemAnchor
import org.lemma.browser.agent.watch.WatchInputState
import org.lemma.browser.agent.watch.WatchOperation
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class ViewStepExecutorTest {
    private val viewport = PageBox(0.0, 50.0, 400.0, 500.0)
    private val target = PageBox(20.0, 125.0, 100.0, 145.0)
    private val secure = PageBox(20.0, 220.0, 100.0, 260.0)
    private val page = ViewPageGeometry("active-document", viewport, mapOf(
        "pm:answer" to ViewPageElement(target, watchItem = WatchItemAnchor("123456:1", "e1")),
        "pm:password" to ViewPageElement(secure, secure = true),
        "pm:overlap" to ViewPageElement(secure.inset(-2.0)),
        "pm:toolbar" to ViewPageElement(PageBox(20.0, 0.0, 100.0, 20.0)),
        "pm:switch" to ViewPageElement(PageBox(120.0, 125.0, 145.0, 145.0)),
    ), protectedRegions = listOf(PageBox(120.0, 110.0, 180.0, 155.0)), layoutId = "first-layout")
    private var state = ViewPageState(page, ViewSessionMode.WATCH, "attached", viewAllowed = true)
    private var scrolls = 0
    private var overlays = 0
    private var time = 0L
    private val executor = ViewStepExecutor({ state }, { window, box ->
        assertEquals(viewport, window)
        assertEquals(target, box)
        scrolls++
        true
    }, { command, authorized ->
        assertEquals("e1", command.items.single().ref)
        assertTrue(authorized())
        overlays++
        CompletableFuture.completedFuture(true)
    }, {}, { time })
    private val box = PageMark(MarkType.BOX, MarkTarget.Element("pm:answer"))
    private val captureId = "72051b5e-5095-4ae3-a60d-21ebb68d0427"
    private val frozen = FrozenCapture(page.documentId, PageBox(10.0, 80.0, 160.0, 180.0), 300, 200,
        listOf(PageBox(150.0, 10.0, 180.0, 40.0)), page.layoutId)
    private val capturedBox = box.copy(target = MarkTarget.Capture(captureId, CaptureRect(10, 20, 30, 50)))
    private val capturedBounds = PageBox(15.0, 90.0, 30.0, 115.0)

    @Test fun s6RejectsUnsafeLabelsAndMarkBatchesAtomically() {
        for (label in listOf("https://example.invalid", "<b>Read this</b>", "one.example", "[Click](#item)",
            "&lt;Close&gt;", "a".repeat(81), "http:localhost", "**Next**", "例え.テスト", "παράδειγμα。ελ")) {
            val mark = PageMark(MarkType.LABEL, box.target, label = label)
            assertEquals(ViewRefusal.LABEL, apply(ViewStep.Annotate(listOf(box, mark))))
            assertEquals(0, executor.presentation().count)
        }
        assertEquals(ViewRefusal.TOO_MANY_MARKS, apply(ViewStep.Annotate(List(13) { box })))
        assertEquals(null, apply(ViewStep.Annotate(List(12) { box })))
        assertEquals(ViewRefusal.TOO_MANY_MARKS, apply(ViewStep.Annotate(listOf(box))))
        assertEquals(12, executor.presentation().count)
    }

    @Test fun s6RejectsToolbarSecureFieldAndSheetWithNoVisibleMark() {
        assertEquals(ViewRefusal.REGION, annotate("pm:toolbar"))
        assertEquals(ViewRefusal.REGION, annotate("pm:switch"))
        assertEquals(ViewRefusal.SECURE_FIELD, annotate("pm:password"))
        assertEquals(ViewRefusal.SECURE_FIELD, annotate("pm:overlap"))
        assertEquals(ViewRefusal.REGION, annotate("pm:absent"))
        assertEquals(0, executor.presentation().count)
        assertEquals(null, annotate("pm:answer"))
        state = state.copy(sheetOpen = true)
        assertEquals(ViewRefusal.REGION, annotate("pm:answer"))
        assertEquals(1, executor.presentation().count)
        assertTrue(executor.presentation().visible.isEmpty())
        state = state.copy(sheetOpen = false)
        assertEquals(1, executor.presentation().visible.size)
    }

    @Test fun s6DeniesLookupApprovalAndNeverAskBeforeAnyEffect() {
        val step = ViewStep.Annotate(listOf(box))
        for (mode in listOf(ViewSessionMode.LOOKUP, ViewSessionMode.DRIVE, ViewSessionMode.NONE)) {
            state = state.copy(mode = mode)
            assertEquals(ViewRefusal.DENIED, apply(step))
            assertEquals(ViewRefusal.DENIED, apply(ViewStep.ScrollTo("pm:answer")))
        }
        state = state.copy(mode = ViewSessionMode.LIVE, approvalWaiting = true)
        assertEquals(ViewRefusal.DENIED, apply(step))
        assertEquals(ViewRefusal.DENIED, apply(ViewStep.ScrollTo("pm:answer")))
        state = state.copy(approvalWaiting = false, attachmentId = null)
        assertEquals(ViewRefusal.DENIED, apply(step))
        state = state.copy(attachmentId = "attached", neverAsk = true)
        assertEquals(ViewRefusal.NEVER_ASK, apply(step))
        state = state.copy(neverAsk = false, privateTab = true)
        assertEquals(ViewRefusal.DENIED, apply(step))
        assertEquals(0, scrolls)
        assertEquals(0, executor.presentation().count)
    }

    @Test fun liveReplyKeepsMarksOnExposedTargetsUntilTheCompanionPanelCloses() {
        state = state.copy(mode = ViewSessionMode.LIVE, sheetOpen = true, onlyCompanionPanelOpen = true)
        assertEquals(null, annotate("pm:answer"))
        assertEquals(ViewRefusal.REGION, annotate("pm:switch"))
        assertEquals(ViewRefusal.SECURE_FIELD, annotate("pm:password"))
        assertEquals(ViewRefusal.REGION, apply(ViewStep.ScrollTo("pm:answer")))
        assertEquals(1, executor.presentation().count)
        assertTrue(executor.presentation().visible.isEmpty())

        state = state.copy(sheetOpen = false, onlyCompanionPanelOpen = false)
        assertEquals(target, executor.presentation().visible.single().bounds)
    }

    @Test fun s6ClearCountTracksNavigationAttachmentAndGeometry() {
        assertEquals(null, annotate("pm:answer"))
        assertEquals(target, executor.presentation().visible.single().bounds)
        val moving = PageBox(40.0, 140.0, 115.0, 160.0)
        state = state.copy(page = page.copy(elements = page.elements + ("pm:answer" to ViewPageElement(moving))))
        assertEquals(moving, executor.presentation().visible.single().bounds)
        state = state.copy(page = page.copy(secureRegions = listOf(target)))
        assertTrue(executor.presentation().visible.isEmpty())
        assertEquals(1, executor.presentation().count)
        state = state.copy(page = null)
        assertEquals(null, apply(ViewStep.ClearMarks))
        assertEquals(0, executor.presentation().count)
        state = state.copy(page = page)
        assertEquals(null, annotate("pm:answer"))
        state = state.copy(page = page.copy(documentId = "next-document"))
        assertEquals(0, executor.presentation().count)
        assertEquals(null, annotate("pm:answer"))
        state = state.copy(attachmentId = "new-attach")
        assertEquals(0, executor.presentation().count)
    }

    @Test fun frozenMarksResolveOnlyInsideTheRightCaptureAndOutsideMasks() {
        state = state.copy(captures = mapOf(captureId to frozen))
        fun captured(x: Int, y: Int, w: Int, h: Int) = apply(ViewStep.Annotate(listOf(
            box.copy(target = MarkTarget.Capture(captureId, CaptureRect(x, y, w, h))),
        )))
        assertEquals(null, captured(10, 20, 30, 50))
        assertEquals(capturedBounds, executor.presentation().visible.single().bounds)
        assertEquals(ViewRefusal.SECURE_FIELD, captured(150, 15, 10, 10))
        assertEquals(ViewRefusal.REGION, captured(295, 20, 20, 10))
        assertEquals(ViewRefusal.REGION, captured(10, 20, 0, 10))
        state = state.copy(page = page.copy(layoutId = "reflowed"))
        assertEquals(1, executor.presentation().count)
        assertTrue(executor.presentation().visible.isEmpty())
        state = state.copy(page = page.copy(documentId = "other"))
        assertEquals(ViewRefusal.REGION, captured(10, 20, 30, 50))
        assertEquals(0, executor.presentation().count)
    }

    @Test fun captureWaitsForItsLayoutAcrossDockingToolbarResizesAndMissingGeometry() {
        val input = WatchInputState()
        val resized = page.copy(layoutId = "resized", secureRegions = listOf(capturedBounds),
            protectedRegions = listOf(capturedBounds))
        for (withPanel in listOf(true, false)) {
            state = state.copy(page = resized, mode = ViewSessionMode.LIVE, sheetOpen = withPanel,
                onlyCompanionPanelOpen = withPanel, inputPermit = input.permit, captures = mapOf(captureId to frozen))
            val reply = executor.execute(ViewStep.Annotate(listOf(capturedBox)))
            assertEquals(1, executor.presentation().count)
            assertTrue(executor.presentation().visible.isEmpty())
            assertFalse(reply.isDone)
            // The Hide popup temporarily takes focus, and Gecko invalidates the map while resizing.
            state = state.copy(page = null, sheetOpen = true, onlyCompanionPanelOpen = false, inputPermit = null)
            assertTrue(executor.presentation().visible.isEmpty())
            assertFalse(reply.isDone)
            state = state.copy(page = page, sheetOpen = false, inputPermit = input.permit)
            assertEquals(capturedBounds, executor.presentation().visible.single().bounds)
            assertEquals("applied", reply.get(1, TimeUnit.SECONDS).wireResult)
            executor.clear()
        }
        state = state.copy(page = null)
        val reply = executor.execute(ViewStep.Annotate(listOf(capturedBox)))
        assertFalse(reply.isDone)
        state = state.copy(page = page)
        assertEquals(capturedBounds, executor.presentation().visible.single().bounds)
        assertEquals("applied", reply.join().wireResult)
    }

    @Test fun frozenEvidenceIsCheckedAtReceiptAndFailedRestoreCannotPaintLater() {
        val resized = page.copy(layoutId = "other-size")
        state = state.copy(page = resized, captures = mapOf(captureId to frozen))
        fun capture(rect: CaptureRect) = apply(ViewStep.Annotate(listOf(box.copy(target = MarkTarget.Capture(captureId, rect)))))
        assertEquals(ViewRefusal.SECURE_FIELD, capture(CaptureRect(150, 15, 10, 10)))
        assertEquals(ViewRefusal.REGION, capture(CaptureRect(295, 20, 20, 10)))
        for ((restored, reason) in listOf(
            page.copy(secureRegions = listOf(capturedBounds)) to ViewRefusal.SECURE_FIELD,
            page.copy(protectedRegions = listOf(capturedBounds)) to ViewRefusal.REGION,
            page.copy(viewport = viewport.copy(top = 130.0)) to ViewRefusal.REGION,
            page.copy(documentId = "navigated") to ViewRefusal.REGION,
        )) {
            state = state.copy(page = resized)
            val reply = executor.execute(ViewStep.Annotate(listOf(capturedBox)))
            assertFalse(reply.isDone)
            state = state.copy(page = restored)
            assertEquals(0, executor.presentation().count)
            assertEquals(reason, reply.get(1, TimeUnit.SECONDS).refusal)
            state = state.copy(page = page)
            assertTrue(executor.presentation().visible.isEmpty())
        }
    }

    @Test fun heldReplyRechecksOwnerConsentWhenItsRestoredLayoutCanFirstPaint() {
        val input = WatchInputState()
        val resized = page.copy(layoutId = "resized")
        for (touchBeforeHide in listOf(false, true)) {
            state = state.copy(page = resized, sheetOpen = true, onlyCompanionPanelOpen = true,
                inputPermit = input.permit, captures = mapOf(captureId to frozen))
            val reply = executor.execute(ViewStep.Annotate(listOf(capturedBox, box)))
            state = state.copy(page = page)
            assertTrue(executor.presentation().visible.isEmpty())
            assertFalse(reply.isDone)
            if (touchBeforeHide) {
                input.pause()
                input.resumeFromOwner()
            }
            state = state.copy(page = resized, sheetOpen = false, onlyCompanionPanelOpen = false, inputPermit = input.permit)
            assertTrue(executor.presentation().visible.isEmpty())
            state = state.copy(page = page)
            if (touchBeforeHide) {
                assertEquals(0, executor.presentation().count)
                assertEquals(ViewRefusal.DENIED, reply.get(1, TimeUnit.SECONDS).refusal)
            } else {
                assertFalse(reply.isDone)
                assertEquals(listOf(capturedBounds, target), executor.presentation().visible.map { it.bounds })
                assertEquals("applied", reply.get(1, TimeUnit.SECONDS).wireResult)
            }
            executor.clear()
        }
    }

    @Test fun heldAnnotationsReserveCapacityAndClearOrNewConsentRetiresThem() {
        val input = WatchInputState()
        state = state.copy(page = page.copy(layoutId = "resized"), inputPermit = input.permit, captures = mapOf(captureId to frozen))
        val full = executor.execute(ViewStep.Annotate(List(12) { capturedBox }))
        assertEquals(12, executor.presentation().count)
        assertEquals(ViewRefusal.TOO_MANY_MARKS, apply(ViewStep.Annotate(listOf(capturedBox))))
        assertEquals(null, apply(ViewStep.ClearMarks))
        assertEquals(ViewRefusal.REGION, full.get(1, TimeUnit.SECONDS).refusal)
        assertEquals(0, executor.presentation().count)

        val waiting = executor.execute(ViewStep.Annotate(listOf(capturedBox)))
        input.pause()
        input.resumeFromOwner()
        state = state.copy(page = page, inputPermit = input.permit)
        assertTrue(executor.presentation().visible.isEmpty())
        assertEquals(ViewRefusal.DENIED, waiting.get(1, TimeUnit.SECONDS).refusal)
        assertEquals(0, executor.presentation().count)
    }

    @Test fun oneAnnotationCanVerifyTwoCaptureLayoutsWithoutPartialEffects() {
        val secondId = "72051b5e-5095-4ae3-a60d-21ebb68d0428"
        val second = frozen.copy(layoutId = "second")
        val batch = ViewStep.Annotate(listOf(capturedBox, box.copy(target = MarkTarget.Capture(secondId, CaptureRect(2, 2, 10, 10)))))
        state = state.copy(page = page.copy(layoutId = "third"), captures = mapOf(captureId to frozen, secondId to second))
        val reply = executor.execute(batch)
        state = state.copy(page = page)
        assertTrue(executor.presentation().visible.isEmpty())
        assertFalse(reply.isDone)
        state = state.copy(page = page.copy(layoutId = "second"))
        assertEquals(batch.marks.last(), executor.presentation().visible.single().mark)
        assertEquals("applied", reply.get(1, TimeUnit.SECONDS).wireResult)
        state = state.copy(page = page)
        assertEquals(capturedBox, executor.presentation().visible.single().mark)
    }

    @Test fun onlyLiveRoutesAnApprovedViewOverlayToTheWatchPath() {
        val step = ViewStep.Overlay(WatchOperation.HIGHLIGHT, listOf("pm:answer"), null)
        assertEquals(ViewRefusal.DENIED, apply(step))
        state = state.copy(mode = ViewSessionMode.LIVE)
        assertEquals(null, apply(step))
        assertEquals(ViewRefusal.DENIED, apply(step.copy(operation = WatchOperation.REORDER)))
        assertEquals(ViewRefusal.SECURE_FIELD, apply(step.copy(elementIds = listOf("pm:password"))))
        assertEquals(null, apply(ViewStep.ScrollTo("pm:answer")))
        assertEquals(ViewRefusal.SECURE_FIELD, apply(ViewStep.ScrollTo("pm:password")))
        assertEquals(1, overlays)
        assertEquals(1, scrolls)
    }

    @Test fun scrollShowsOneSecondOutlineAndStopClearsItEarly() {
        assertEquals(null, apply(ViewStep.ScrollTo("pm:answer")))
        assertEquals(target, executor.presentation().outline?.bounds)
        time = 999L
        assertEquals(target, executor.presentation().outline?.bounds)
        time = 1_000L
        assertEquals(null, executor.presentation().outline)
        assertEquals(null, apply(ViewStep.ScrollTo("pm:answer")))
        assertEquals(target, executor.presentation().outline?.bounds)
        executor.clear()
        assertEquals(null, executor.presentation().outline)
    }

    @Test fun visibilityProbesBeforeTheFirstScrollFrameDoNotSpendItsDisplayTime() {
        assertEquals(null, apply(ViewStep.ScrollTo("pm:answer")))
        assertEquals(target, executor.presentation(drawing = false).outline?.bounds)
        state = state.copy(page = null)
        time = 900L
        assertEquals(null, executor.presentation().outline)
        state = state.copy(page = page.copy(viewport = PageBox(0.0, 100.0, 400.0, 550.0)))
        time = 1_250L
        assertEquals(target, executor.presentation(drawing = true).outline?.bounds)
        time = 2_249L
        assertEquals(target, executor.presentation(drawing = false).outline?.bounds)
        time = 2_250L
        assertEquals(null, executor.presentation().outline)
    }

    @Test fun aScrollNeverPaintedWithinThreeSecondsStillExpires() {
        assertEquals(null, apply(ViewStep.ScrollTo("pm:answer")))
        time = 2_999L
        assertEquals(target, executor.presentation(drawing = false).outline?.bounds)
        time = 3_000L
        assertEquals(null, executor.presentation().outline)
    }

    @Test fun delayedLiveDispatchRechecksTheApprovalAndLayout() {
        state = state.copy(mode = ViewSessionMode.LIVE)
        val pending = CompletableFuture<Boolean>()
        var authorize: (() -> Boolean)? = null
        val deferred = ViewStepExecutor({ state }, { _, _ -> false }, { _, canDispatch ->
            authorize = canDispatch
            pending
        }, {})
        val result = deferred.execute(ViewStep.Overlay(WatchOperation.HIDE, listOf("pm:answer"), null))
        val guard = requireNotNull(authorize)
        assertTrue(guard())
        state = state.copy(approvalWaiting = true)
        assertEquals(false, guard())
        state = state.copy(approvalWaiting = false, page = page.copy(secureRegions = listOf(target)))
        assertEquals(false, guard())
        pending.complete(false)
        assertEquals(ViewRefusal.REGION, result.join().refusal)
    }

    private fun annotate(id: String) = apply(ViewStep.Annotate(listOf(box.copy(target = MarkTarget.Element(id)))))
    private fun apply(step: ViewStep) = executor.execute(step).get(1, TimeUnit.SECONDS).refusal
}
