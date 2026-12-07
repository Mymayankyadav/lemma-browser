// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.agent.*
import org.lemma.browser.core.PasskeyReleaseFixture
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

class StepRunnerTest {
    private class Clock : DriveScheduler {
        private class Task(val at: Long, val action: () -> Unit) {
            var cancelled = false
        }
        private var now = 0L
        private val tasks = mutableListOf<Task>()
        override fun nowMillis() = now
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val task = Task(now + delayMillis, action)
            tasks.add(task)
            return AutoCloseable { task.cancelled = true }
        }
        fun advance(ms: Long) {
            val until = now + ms
            while (true) {
                val next = tasks.filter { !it.cancelled && it.at <= until }.minByOrNull { it.at } ?: break
                tasks.remove(next)
                now = next.at
                next.action()
            }
            now = until
        }
    }

    private class Browser(val uri: URI = URI("https://example.test")) : DriveBrowser {
        val applied = mutableListOf<StepKind>()
        var mode = DriveMode.YOU_ARE_DRIVING
        var available = true
        var target: StepTarget? = null
        var tabCount = 1
        var canceled = 0
        var refusesEditor = false
        var screenTarget: () -> CompletionStage<Boolean> = { CompletableFuture.completedFuture(true) }
        var auditedOrigin: (StepContext) -> String? = { it.displaySourceOrigin }
        var screenOrigin: (StepContext) -> CompletionStage<String?> = { CompletableFuture.completedFuture(auditedOrigin(it)) }
        override fun isAvailable() = available
        override fun onDriveModeChanged(mode: DriveMode) { this.mode = mode }
        override fun tabs() = List(tabCount) { DriveTab("t$it", "", it > 0, it == 0) }
        override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
            CompletableFuture.completedFuture(object : PreparedBrowserStep {
                override val context = StepContext(step, "t1", uri, target?.destination, target)
                override fun screenPresentation() = screenTarget()
                override val auditOrigin: String? get() = auditedOrigin(context)
                override fun screenAuditOrigin(): CompletionStage<String?> = screenOrigin(context)
            })
        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
            if (refusesEditor && step.context.step is DriveStep.Type) {
                return CompletableFuture.failedFuture(CompletionException(SensitiveEditorRefusal()))
            }
            return CompletableFuture.completedFuture(stillAuthorized().also { if (it) applied.add(step.context.step.kind) })
        }
        override fun cancelInput() { canceled++ }
    }

    private class Fixture {
        val browser = Browser()
        val time = Clock()
        var permission: StepPermission = StepPermission.Allow
        var allowedByGuard = true
        var passesNetwork = true
        var guardCalls = 0
        var revoked = 0
        val audit = mutableListOf<DriveAuditEvent>()
        val blocks = mutableListOf<StepKind>()
        val runner = StepRunner(browser, { permission }, {
            guardCalls++
            CompletableFuture.completedFuture(if (!allowedByGuard) null else object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(passesNetwork)
                override fun cancel() { revoked++ }
            })
        }, { audit.add(it) }, time, onBlocked = { blocks.add(it) })
        init { assertTrue(runner.giveBack()) }
    }

    @Test fun ownerTouchPausesBeforeTheNextStepAndIsAudited() {
        val fixture = Fixture()
        val result = fixture.runner.run(listOf(DriveStep.Reload, DriveStep.Back))
        assertEquals(listOf(StepKind.RELOAD), fixture.browser.applied)
        assertFalse(result.isDone)
        fixture.runner.pause(PauseReason.TOUCH)
        fixture.time.advance(0)
        assertEquals(listOf(StepOutcome.APPLIED, StepOutcome.PAUSED), result.get(1, TimeUnit.SECONDS).map { it.outcome })
        assertEquals(listOf(StepKind.RELOAD), fixture.browser.applied)
        assertEquals(2, fixture.audit.size)
        assertEquals(PauseReason.TOUCH, fixture.runner.state.pauseReason)
        assertEquals(DriveMode.YOU_ARE_DRIVING, fixture.runner.state.mode)
    }

    @Test fun keyboardKeyLeavingLockAndPipAllCancelTheBatch() {
        for (reason in listOf(PauseReason.KEYBOARD, PauseReason.KEY, PauseReason.LEFT, PauseReason.LOCKED, PauseReason.PICTURE_IN_PICTURE)) {
            val fixture = Fixture()
            val result = fixture.runner.run(listOf(DriveStep.Reload, DriveStep.Back))
            fixture.runner.pause(reason)
            fixture.time.advance(0)
            assertEquals(StepOutcome.PAUSED, result.get(1, TimeUnit.SECONDS).last().outcome)
            assertEquals(reason, fixture.runner.state.pauseReason)
            assertEquals(1, fixture.browser.applied.size)
        }
    }

    @Test fun pageKeyboardOwnershipFollowsTheSeatBetweenStepsAndThroughHandoff() {
        val fixture = Fixture()
        val edit = DriveStep.Type(ElementRef("123-456-789:1", "e1"), "Science")
        assertEquals(StepOutcome.APPLIED, fixture.runner.run(listOf(edit)).get().single().outcome)
        assertEquals(DriveMode.DRIVING, fixture.browser.mode)
        fixture.runner.pause(PauseReason.TOUCH)
        assertEquals(DriveMode.YOU_ARE_DRIVING, fixture.browser.mode)
        assertTrue(fixture.runner.giveBack())
        fixture.browser.refusesEditor = true
        assertEquals(StepOutcome.YOUR_TURN, fixture.runner.run(listOf(edit)).get().single().outcome)
        assertEquals(DriveMode.YOUR_TURN, fixture.browser.mode)
        assertTrue(fixture.runner.giveBack())
        fixture.permission = StepPermission.Ask()
        val pending = fixture.runner.run(listOf(DriveStep.Reload))
        assertEquals(DriveMode.WAITING_FOR_YOU, fixture.browser.mode)
        fixture.runner.stop()
        assertEquals(DriveMode.STOPPED, fixture.browser.mode)
        assertEquals(StepOutcome.BLOCKED, pending.get().single().outcome)
    }

    @Test fun sensitiveTypingHandsOffBeforeGuardOrNativeInput() {
        val fixture = Fixture()
        val ref = ElementRef("123-456-789:1", "e1")
        fixture.browser.target = StepTarget(ref, "textbox", "Password", "password", true, null, null,
            emptyList(), true, TargetRect(0f, 0f, 20f, 20f))
        val result = fixture.runner.run(listOf(DriveStep.Type(ref, "synthetic")))
        assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(DriveMode.YOUR_TURN, fixture.runner.state.mode)
        assertEquals(0, fixture.guardCalls)
        assertTrue(fixture.browser.applied.isEmpty())
        fixture.runner.pause(PauseReason.TOUCH)
        assertEquals(DriveMode.YOUR_TURN, fixture.runner.state.mode)
        fixture.browser.available = false
        assertFalse(fixture.runner.giveBack())
    }

    @Test fun cardTextInAnOrdinaryEditorIsHandedOffBeforeTheSheetOrInput() {
        val fixture = Fixture()
        fixture.permission = StepPermission.Ask()
        val ref = ElementRef("123-456-789:1", "e1")
        fixture.browser.target = StepTarget(ref, "textbox", "Shelf", "text", false, null, null,
            emptyList(), true, TargetRect(0f, 0f, 20f, 20f))
        val result = fixture.runner.run(listOf(DriveStep.Type(ref, "fixture 0000-0000-0000-0000")))
        assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertNull(fixture.runner.state.approval)
        assertFalse(fixture.runner.state.toString().contains("0000"))
        assertEquals(0, fixture.guardCalls)
        assertTrue(fixture.browser.applied.isEmpty())

        assertTrue(fixture.runner.giveBack())
        val ordinary = fixture.runner.run(listOf(DriveStep.Type(ref, "shelf 123456")))
        val approval = checkNotNull(fixture.runner.state.approval)
        assertEquals("shelf 123456", approval.textToEnter)
        fixture.time.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
        assertTrue(fixture.runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
        assertEquals(StepOutcome.APPLIED, ordinary.get(1, TimeUnit.SECONDS).single().outcome)
    }

    @Test fun genericUnicodeCardTextHandsOffBeforeTheApprovalAndKeepsOrdinaryLengths() {
        val fixture = Fixture()
        fixture.permission = StepPermission.Ask()
        val ref = ElementRef("123-456-789:1", "e1")
        fixture.browser.target = StepTarget(ref, "textbox", "Shelf", "text", false, null, null,
            emptyList(), true, TargetRect(0f, 0f, 20f, 20f))

        val supplementaryZero = String(Character.toChars(0x1e950))
        for (card in listOf("0000\u20110000\u20110000\u20110000", "００００－００００－００００－００００",
            "0000\u202F0000\u22120000\u20090000", "𝟘".repeat(16), "０".repeat(19), "0".repeat(13),
            "0000 \u2011 0000 \u2011 0000 \u2011 0000", supplementaryZero.repeat(16),
            "4111111111111111 2026", "2026 4111111111111111", "4111 1111 1111 1111 2026")) {
            val result = fixture.runner.run(listOf(DriveStep.Type(ref, "Fixture $card")))
            assertTrue("A card must reach Your turn without waiting for approval", result.isDone)
            assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
            assertEquals(DriveMode.YOUR_TURN, fixture.runner.state.mode)
            assertNull(fixture.runner.state.approval)
            assertFalse(fixture.runner.state.toString().contains(card))
            assertEquals(0, fixture.guardCalls)
            assertTrue(fixture.browser.applied.isEmpty())
            assertTrue(fixture.runner.giveBack())
        }

        for (digits in listOf("１".repeat(12), "１".repeat(20), supplementaryZero.repeat(20), "12345678901234567890 2026")) {
            val text = "Shelf $digits"
            val result = fixture.runner.run(listOf(DriveStep.Type(ref, text)))
            val approval = checkNotNull(fixture.runner.state.approval)
            assertEquals(text, approval.textToEnter)
            fixture.time.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
            assertTrue(fixture.runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
            assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
        }
    }

    @Test fun liveSensitiveRefusalWaitsForTheGuardAndHandsOffWithoutTheOldLabel() {
        val browser = Browser()
        val time = Clock()
        val audit = mutableListOf<DriveAuditEvent>()
        val postCheck = CompletableFuture<Boolean>()
        val ref = ElementRef("123-456-789:1", "e1")
        browser.target = StepTarget(ref, "textbox", "Previously public fixture label", "text", false, null, null,
            emptyList(), true, TargetRect(0f, 0f, 20f, 20f), displaySourceOrigin = "https://example.test")
        browser.refusesEditor = true
        val runner = StepRunner(browser, { StepPermission.Allow }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = postCheck
                override fun cancel() = Unit
            })
        }, { audit.add(it) }, time)
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(DriveStep.Type(ref, "Synthetic text"), DriveStep.Reload))
        assertFalse(result.isDone)
        assertTrue(audit.isEmpty())
        postCheck.complete(true)
        time.advance(0)
        assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(StepOutcome.YOUR_TURN, audit.single().outcome)
        assertEquals(DriveMode.YOUR_TURN, runner.state.mode)
        assertEquals(ref, runner.state.handOff?.target?.ref)
        assertEquals("Sensitive field", runner.state.handOff?.target?.name)
        assertNull(runner.state.handOff?.target?.displaySourceOrigin)
        assertTrue(browser.applied.isEmpty())
    }

    @Test fun cardBearingOriginStaysOutOfNavigationApprovalSessionConsentAndAudit() {
        val page = URI("https://0000-0000-0000-0000.example.test/catalogue")
        val browser = Browser(page)
        val clock = Clock()
        val audit = mutableListOf<DriveAuditEvent>()
        val guarded = mutableListOf<URI>()
        val runner = StepRunner(browser, { context ->
            assertEquals(page, context.page)
            StepPermission.Ask("fixture-consent", listOf("https://" + page.host))
        }, { context ->
            guarded.add(context.page)
            CompletableFuture.completedFuture(allowNetwork())
        }, audit::add, clock)
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(DriveStep.Reload))
        val approval = checkNotNull(runner.state.approval)
        assertNull(approval.displayAddress)
        assertTrue(approval.sessionOrigins.isEmpty())
        assertFalse(approval.allowForSession)
        clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
        assertFalse(runner.decide(approval.id, ApprovalChoice.ALLOW_FOR_SESSION))
        assertTrue(runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
        assertEquals(listOf(page), guarded)
        assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(StepOutcome.APPLIED, audit.single().outcome)
        assertNull(audit.single().origin)
    }

    @Test fun auditRescreensTheSourceAfterThePostCheckInsteadOfUsingItsCachedOrigin() {
        val source = URI("https://books.example.test/catalogue")
        val origin = "https://books.example.test"
        val ref = ElementRef("123-456-789:1", "e1")
        for (allowed in listOf(true, false)) for (visible in listOf(true, false)) {
            val browser = Browser(source)
            val guard = CompletableFuture<Boolean>()
            val audit = mutableListOf<DriveAuditEvent>()
            val screening = CompletableFuture<Unit>()
            var screens = 0
            var current: String? = origin
            browser.target = StepTarget(ref, "button", "Inspect catalogue", "button", false, null, null,
                emptyList(), true, TargetRect(0f, 0f, 20f, 20f), displaySourceOrigin = origin)
            browser.auditedOrigin = { origin }
            browser.screenOrigin = {
                require(guard.isDone)
                screens++
                val sampled = current
                screening.thenApply { sampled }
            }
            val runner = StepRunner(browser, { StepPermission.Allow }, { context ->
                assertEquals(source, context.page)
                CompletableFuture.completedFuture(object : GuardLease {
                    override fun finish() = guard
                    override fun cancel() = Unit
                })
            }, audit::add, Clock())
            assertTrue(runner.giveBack())
            val result = runner.run(listOf(DriveStep.Click(ref)))
            assertFalse(result.isDone)
            assertTrue(audit.isEmpty())
            assertEquals(0, screens)
            current = origin.takeIf { visible }
            val outcome = if (allowed) StepOutcome.APPLIED else StepOutcome.BLOCKED
            val auditedResult = result.thenApply {
                assertEquals(DriveAuditEvent(StepKind.CLICK, "t1", current.takeIf { allowed }, outcome), audit.single())
                it.single().outcome
            }
            guard.complete(allowed)
            assertEquals(if (allowed) 1 else 0, screens)
            if (allowed) {
                assertFalse(result.isDone)
                assertTrue(audit.isEmpty())
            }
            screening.complete(Unit)
            assertEquals(outcome, auditedResult.get(1, TimeUnit.SECONDS))
        }
    }

    @Test fun aFailedOrInterruptedAuditScreenKeepsTheCheckedActionAndNeverPublishesTheCachedOrigin() {
        for (scenario in listOf("exception", "throw", "deadline", "stop")) {
            val browser = Browser()
            val clock = Clock()
            val screening = CompletableFuture<String?>()
            val audit = mutableListOf<DriveAuditEvent>()
            browser.screenOrigin = {
                if (scenario == "throw") throw IllegalStateException("fixture screen unavailable")
                screening
            }
            val runner = StepRunner(browser, { StepPermission.Allow }, {
                CompletableFuture.completedFuture(allowNetwork())
            }, audit::add, clock)
            assertTrue(runner.giveBack())
            val steps = if (scenario == "stop") listOf(DriveStep.Reload, DriveStep.Back) else listOf(DriveStep.Reload)
            val result = runner.run(steps)
            if (scenario != "throw") assertFalse(result.isDone)
            when (scenario) {
                "exception" -> screening.completeExceptionally(IllegalStateException("fixture screen unavailable"))
                "deadline" -> clock.advance(15_000)
                "stop" -> runner.stop()
            }
            assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
            screening.complete("https://example.test")
            assertEquals(listOf(StepKind.RELOAD), browser.applied)
            assertEquals(DriveAuditEvent(StepKind.RELOAD, "t1", null, StepOutcome.APPLIED), audit.single())
            if (scenario == "stop") assertEquals(DriveMode.STOPPED, runner.state.mode)
        }
    }

    @Test fun guardDenialAndPostcheckBothStopTheBatch() {
        val denial = Fixture()
        denial.allowedByGuard = false
        val blocked = denial.runner.run(listOf(DriveStep.Reload)).get(1, TimeUnit.SECONDS)
        assertEquals(StepOutcome.BLOCKED, blocked.single().outcome)
        assertTrue(denial.browser.applied.isEmpty())
        val postcheck = Fixture()
        postcheck.passesNetwork = false
        val result = postcheck.runner.run(listOf(DriveStep.Reload, DriveStep.Back)).get(1, TimeUnit.SECONDS)
        assertEquals(StepOutcome.BLOCKED, result.single().outcome)
        assertEquals(listOf(StepKind.RELOAD), postcheck.browser.applied)
        assertEquals(1, postcheck.revoked)
        assertEquals(1, postcheck.audit.size)
    }

    @Test fun rejectsNinthTabAndRequiresNativeOwnerResumeAfterStop() {
        val fixture = Fixture()
        fixture.browser.tabCount = 8
        assertEquals(StepOutcome.BLOCKED, fixture.runner.run(listOf(DriveStep.OpenTab(fixture.browser.uri)))
            .get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(0, fixture.guardCalls)
        fixture.runner.stop()
        assertFalse(fixture.runner.giveBack())
        assertEquals(DriveMode.STOPPED, fixture.runner.state.mode)
    }
    @Test fun nativeApprovalRejectsEarlyAndStaleDecisions() {
        val fixture = Fixture()
        fixture.permission = StepPermission.Ask("fixture-scope")
        val result = fixture.runner.run(listOf(DriveStep.Reload))
        val id = checkNotNull(fixture.runner.state.approval).id
        fixture.time.advance(399)
        assertFalse(fixture.runner.decide(id, ApprovalChoice.ALLOW_ONCE))
        assertFalse(fixture.runner.decide(id, ApprovalChoice.BLOCK))
        assertTrue(fixture.browser.applied.isEmpty())
        fixture.time.advance(1)
        assertFalse(fixture.runner.decide(id + 1, ApprovalChoice.ALLOW_ONCE))
        assertTrue(fixture.runner.decide(id, ApprovalChoice.ALLOW_ONCE))
        assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertFalse(fixture.runner.decide(id, ApprovalChoice.ALLOW_ONCE))

        val another = fixture.runner.run(listOf(DriveStep.Reload))
        val blockId = checkNotNull(fixture.runner.state.approval).id
        fixture.time.advance(399)
        assertFalse(fixture.runner.decide(blockId, ApprovalChoice.BLOCK))
        fixture.time.advance(1)
        assertTrue(fixture.runner.decide(blockId, ApprovalChoice.BLOCK))
        assertEquals(StepOutcome.BLOCKED, another.get(1, TimeUnit.SECONDS).single().outcome)
    }

    @Test fun approvalExpiresAtTwoMinutesAndIsAuditedAsBlock() {
        val fixture = Fixture()
        fixture.permission = StepPermission.Ask()
        val result = fixture.runner.run(listOf(DriveStep.Reload, DriveStep.Back))
        val id = checkNotNull(fixture.runner.state.approval).id
        fixture.time.advance(119_999)
        assertEquals(DriveMode.WAITING_FOR_YOU, fixture.runner.state.mode)
        assertFalse(result.isDone)
        fixture.time.advance(1)
        assertEquals(listOf(StepOutcome.BLOCKED), result.get(1, TimeUnit.SECONDS).map { it.outcome })
        assertEquals(StepOutcome.BLOCKED, fixture.audit.single().outcome)
        assertEquals(StepKind.RELOAD, fixture.blocks.single())
        assertEquals(0, fixture.guardCalls)
        assertEquals(DriveMode.DRIVING, fixture.runner.state.mode)
        assertFalse(fixture.runner.decide(id, ApprovalChoice.ALLOW_ONCE))
    }

    @Test fun policyRevisionChangeCannotReuseAVisibleApproval() {
        val fixture = Fixture()
        fixture.permission = StepPermission.Ask("first revision")
        val result = fixture.runner.run(listOf(DriveStep.Reload))
        val id = checkNotNull(fixture.runner.state.approval).id
        fixture.time.advance(400)
        fixture.permission = StepPermission.Ask("second revision")
        assertTrue(fixture.runner.decide(id, ApprovalChoice.ALLOW_FOR_SESSION))
        assertEquals(StepOutcome.BLOCKED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(0, fixture.guardCalls)
    }
    @Test fun stopCancelsAnOwnedBrowserOperationEvenAfterItsBatchFinishes() {
        val fixture = Fixture()
        assertEquals(StepOutcome.APPLIED, fixture.runner.run(listOf(DriveStep.Reload))
            .get(1, TimeUnit.SECONDS).single().outcome)
        fixture.runner.stop()
        assertEquals(1, fixture.browser.canceled)
        assertEquals(DriveMode.STOPPED, fixture.runner.state.mode)
    }
    @Test fun stopRevokesInputAndTheLeaseBeforeAFailingHostCallback() {
        val browser = Browser()
        val pending = CompletableFuture<Boolean>()
        var revoked = 0
        val runner = StepRunner(browser, { StepPermission.Allow }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = pending
                override fun cancel() { revoked++ }
            })
        }, {}, Clock(), onState = {
            if (it.mode == DriveMode.STOPPED) {
                assertEquals(1, revoked)
                assertEquals(1, browser.canceled)
                throw IllegalStateException("fixture host callback")
            }
        })
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(DriveStep.Reload, DriveStep.Back))
        assertFalse(result.isDone)
        assertEquals("fixture host callback", runCatching { runner.stop() }.exceptionOrNull()?.message)
        pending.complete(true)
        runner.stop()
        assertEquals(listOf(StepOutcome.PAUSED), result.get(1, TimeUnit.SECONDS).map { it.outcome })
        assertEquals(listOf(StepKind.RELOAD), browser.applied)
        assertEquals(1, revoked)
    }

    @Test fun aFailingHighlightObserverCompletesTheBatchAndPausesQueuedInput() {
        for (queueNext in listOf(false, true)) {
            val browser = Browser()
            val time = Clock()
            val ref = ElementRef("123-456-789:1", "e1")
            browser.target = StepTarget(ref, "button", "Compare", "button", false, null, null, emptyList(),
                true, TargetRect(0f, 0f, 40f, 40f))
            val audit = mutableListOf<DriveAuditEvent>()
            var showedTarget = false
            val runner = StepRunner(browser, { StepPermission.Allow }, {
                CompletableFuture.completedFuture(allowNetwork())
            }, { audit.add(it) }, time, onState = {
                if (it.activeTarget != null) showedTarget = true
                if (it.mode == DriveMode.DRIVING && it.activeTarget == null && showedTarget) {
                    throw IllegalStateException("fixture highlight observer")
                }
            })
            assertTrue(runner.giveBack())
            val steps = if (queueNext) listOf(DriveStep.Click(ref), DriveStep.Back) else listOf(DriveStep.Click(ref))
            val result = runner.run(steps)
            time.advance(0)
            val expected = if (queueNext) listOf(StepOutcome.APPLIED, StepOutcome.PAUSED) else listOf(StepOutcome.APPLIED)
            assertEquals(expected, result.get(1, TimeUnit.SECONDS).map { it.outcome })
            assertEquals(expected, audit.map { it.outcome })
            assertEquals(listOf(StepKind.CLICK), browser.applied)
            if (queueNext) assertEquals(DriveMode.YOU_ARE_DRIVING, runner.state.mode)
        }
    }

    @Test fun nonHeldApprovalOnlyPublishesTheCaptionAfterTheGuardAndLiveScreening() {
        for (choice in listOf(ApprovalChoice.ALLOW_ONCE, ApprovalChoice.ALLOW_FOR_SESSION)) {
            for (publicCaption in listOf(true, false)) {
                val browser = Browser()
                val time = Clock()
                val ref = ElementRef("123-456-789:1", "e1")
                browser.target = StepTarget(ref, "button", "Compare", "button", false, null, null, emptyList(),
                    true, TargetRect(0f, 0f, 40f, 40f), displaySourceOrigin = "https://example.test")
                val armed = CompletableFuture<GuardLease?>()
                val screened = CompletableFuture<Boolean>()
                val states = mutableListOf<DriveState>()
                var screens = 0
                browser.screenTarget = { if (++screens == 1) CompletableFuture.completedFuture(true) else screened }
                val runner = StepRunner(browser, { StepPermission.Ask("session") }, { armed }, {}, time, states::add)
                assertTrue(runner.giveBack())
                val result = runner.run(listOf(DriveStep.Click(ref)))
                val approval = checkNotNull(runner.state.approval)
                assertEquals("Compare", approval.target?.name)
                val stateCount = states.size
                time.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
                assertTrue(runner.decide(approval.id, choice))
                assertEquals(DriveMode.DRIVING, runner.state.mode)
                assertNull(runner.state.activeTarget)
                assertEquals(1, screens)
                armed.complete(allowNetwork())
                assertEquals(2, screens)
                assertTrue(browser.applied.isEmpty())
                assertTrue(states.drop(stateCount).none { it.activeTarget != null })
                screened.complete(publicCaption)
                assertEquals(publicCaption, states.drop(stateCount).any { it.activeTarget?.name == "Compare" })
                assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
            }
        }
    }

    @Test fun aFailedFreshScreenDoesNotPublishAnOrdinaryApproval() {
        val fixture = Fixture()
        val ref = ElementRef("123-456-789:1", "e1")
        fixture.browser.target = StepTarget(ref, "button", "Compare", "button", false, null, null, emptyList(),
            true, TargetRect(0f, 0f, 40f, 40f))
        fixture.browser.screenTarget = { CompletableFuture.completedFuture(false) }
        fixture.permission = StepPermission.Ask()
        val result = fixture.runner.run(listOf(DriveStep.Click(ref)))
        assertEquals(StepOutcome.BLOCKED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertNull(fixture.runner.state.approval)
        assertEquals(0, fixture.guardCalls)
        assertTrue(fixture.browser.applied.isEmpty())
    }

    @Test fun supersededApprovalProofsCannotReopenOrCancelTheCurrentOffer() {
        for (supersededProof in listOf(true, false)) {
            val fixture = Fixture()
            val ref = ElementRef("123-456-789:1", "e1")
            fixture.browser.target = StepTarget(ref, "button", "Compare", "button", false, null, null, emptyList(),
                true, TargetRect(0f, 0f, 40f, 40f))
            fixture.permission = StepPermission.Ask()
            val result = fixture.runner.run(listOf(DriveStep.Click(ref)))
            val approval = checkNotNull(fixture.runner.state.approval)
            val old = CompletableFuture<Boolean>()
            fixture.browser.screenTarget = { old }
            val first = fixture.runner.refreshApproval(approval)
            val fresh = CompletableFuture<Boolean>()
            fixture.browser.screenTarget = { fresh }
            val latest = fixture.runner.refreshApproval(approval)

            old.complete(supersededProof)
            assertFalse(first.get(1, TimeUnit.SECONDS))
            assertFalse(latest.isDone)
            assertSame(approval, fixture.runner.state.approval)
            assertTrue(fixture.audit.isEmpty())
            fresh.complete(true)
            assertTrue(latest.get(1, TimeUnit.SECONDS))
            assertSame(approval, fixture.runner.state.approval)
            assertFalse(fixture.runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
            fixture.time.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
            assertTrue(fixture.runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
            assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
        }
    }

    @Test fun aPositiveApprovalProofAtItsDeadlineCannotRestoreTheOffer() {
        val fixture = Fixture()
        val ref = ElementRef("123-456-789:1", "e1")
        fixture.browser.target = StepTarget(ref, "button", "Compare", "button", false, null, null, emptyList(),
            true, TargetRect(0f, 0f, 40f, 40f))
        fixture.permission = StepPermission.Ask()
        val result = fixture.runner.run(listOf(DriveStep.Click(ref)))
        val approval = checkNotNull(fixture.runner.state.approval)
        val pending = CompletableFuture<Boolean>()
        fixture.browser.screenTarget = { pending }
        val refresh = fixture.runner.refreshApproval(approval)

        fixture.time.advance(4_000)
        assertTrue(fixture.time.nowMillis() < approval.expiresAt)
        assertSame(approval, fixture.runner.state.approval)
        assertFalse(result.isDone)
        pending.complete(true)
        assertFalse(refresh.get(1, TimeUnit.SECONDS))
        assertNull(fixture.runner.state.approval)
        assertEquals(StepOutcome.BLOCKED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertTrue(fixture.browser.applied.isEmpty())
    }

    private fun Browser.form(method: String = "get"): DriveStep.Click {
        val ref = ElementRef("123-456-789:1", "e1")
        target = StepTarget(ref, "button", "Search catalogue", "submit", false, uri.resolve("/catalogue"),
            method, listOf(PreviewField("query", "fiction", false)), true, TargetRect(0f, 0f, 40f, 40f))
        return DriveStep.Click(ref)
    }

    @Test fun formApprovalShowsTheHeldRequestAndReleasesOnlyThatRequest() {
        val browser = Browser()
        val click = browser.form()
        val clock = Clock()
        lateinit var lease: RequestApprovalLease
        val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
            RequestApprovalLease(context, allowNetwork()).also { lease = it }.let { CompletableFuture.completedFuture(it) }
        }, {}, clock)
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(click))
        assertEquals(listOf(StepKind.CLICK), browser.applied)
        assertNull(runner.state.approval)

        val uri = browser.uri.resolve("/catalogue?query=fiction&sort=price&sort=rating")
        assertFalse(lease.hold("foreign-tab", "GET", uri).toCompletableFuture().get())
        assertFalse(lease.hold("t1", "GET", browser.uri.resolve("/other?query=fiction")).toCompletableFuture().get())
        val held = lease.hold("t1", "GET", uri).toCompletableFuture()
        assertFalse(held.isDone)
        val approval = checkNotNull(runner.state.approval)
        val fields = checkNotNull(approval.target).fields
        assertEquals(listOf(PreviewField("query", "fiction", false), PreviewField("sort", "price", false),
            PreviewField("sort", "rating", false)), fields)
        assertFalse(lease.hold("t1", "GET", uri).toCompletableFuture().get())
        clock.advance(399)
        assertFalse(runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
        assertFalse(held.isDone)
        clock.advance(1)
        assertTrue(runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
        assertTrue(held.get(1, TimeUnit.SECONDS))
        assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertFalse(lease.hold("t1", "GET", uri).toCompletableFuture().get())
    }

    @Test fun heldRequestUsesOnlyTheFinalAndCurrentSourceForApprovalAndAudit() {
        val page = URI("https://books.example.test/catalogue")
        val source = "https://books.example.test"
        val crossOrigin = URI("https://orders.example.test/submit")
        val proofs = listOf(Triple(false, true, true), Triple(true, false, false),
            Triple(true, true, true), Triple(true, true, false))
        for ((sourceVisible, liveAtPreview, liveAtDecision) in proofs) {
            for (destination in listOf(page.resolve("/submit"), crossOrigin)) {
                val browser = Browser(page)
                val click = browser.form("post")
                browser.target = browser.target?.copy(destination = destination, displaySourceOrigin = source)
                var live = liveAtPreview
                browser.auditedOrigin = { source.takeIf { live } }
                val clock = Clock()
                val audit = mutableListOf<DriveAuditEvent>()
                val states = mutableListOf<DriveState>()
                val reviewed = mutableListOf<StepContext>()
                val origins = listOf(source, "https://${destination.host}").distinct()
                lateinit var lease: RequestApprovalLease
                val runner = StepRunner(browser, { context ->
                    if (context.target?.requestMethod == "POST") reviewed.add(context)
                    StepPermission.Ask("fixture-consent", origins)
                }, { context ->
                    CompletableFuture.completedFuture(RequestApprovalLease(context, allowNetwork()).also { lease = it })
                }, audit::add, clock, onState = { states.add(it) })
                assertTrue(runner.giveBack())

                val result = runner.run(listOf(click))
                val fields = listOf(RequestField("query", "fiction"))
                val held = lease.hold("t1", "POST", destination, fields, displayAddress = destination,
                    sourceVisible = sourceVisible).toCompletableFuture()
                val approval = checkNotNull(runner.state.approval)
                val publicSource = source.takeIf { sourceVisible && liveAtPreview }
                assertEquals(publicSource, reviewed.single().displaySourceOrigin)
                assertEquals(publicSource, approval.target?.displaySourceOrigin)
                assertEquals(listOf(PreviewField("query", "fiction", false)), approval.target?.fields)
                assertEquals(destination.toASCIIString().takeIf { publicSource != null || destination == crossOrigin },
                    approval.displayAddress)
                val consentVisible = publicSource != null
                assertEquals(consentVisible, approval.allowForSession)
                assertEquals(origins.takeIf { consentVisible }.orEmpty(), approval.sessionOrigins)

                clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
                live = liveAtDecision
                val statesBeforeDecision = states.size
                if (consentVisible && liveAtDecision) {
                    assertTrue(runner.decide(approval.id, ApprovalChoice.ALLOW_FOR_SESSION))
                } else {
                    assertFalse(runner.decide(approval.id, ApprovalChoice.ALLOW_FOR_SESSION))
                    assertTrue(runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
                }
                assertTrue(held.get(1, TimeUnit.SECONDS))
                assertEquals(destination, reviewed.last().destination)
                assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
                val publicAtDecision = publicSource.takeIf { liveAtDecision }
                assertTrue(states.drop(statesBeforeDecision).all { it.activeTarget == null })
                assertEquals(publicAtDecision, audit.single().origin)
            }
        }
    }

    @Test fun anExplicitGetWithoutItsExactPreparedLinkNeverPromptsOrDispatches() {
        val cases = listOf<Pair<String, (ExactGetFixture) -> Unit>>(
            "no endpoint" to { it.permission = StepPermission.Ask(awaitRequest = true) },
            "no hold" to { it.permission = StepPermission.Ask(expectedWrite = it.endpoint) },
            "different path" to { it.redirectTarget("/cart/remove?item=one&item=two") },
            "different query" to { it.redirectTarget("/cart/add?item=two&item=one") },
            "different method" to { it.changeTarget { copy(requestMethod = "POST") } },
            "different ref" to { it.changeTarget { copy(ref = ref.copy(ref = "e2")) } },
            "different snapshot" to { it.changeTarget { copy(ref = ref.copy(snapshotId = "100-200-300:2")) } },
            "script button" to { it.changeTarget { copy(role = "button", type = "button") } },
            "incomplete preview" to { it.changeTarget { copy(previewComplete = false) } },
            "failed live screening" to { it.browser.screenTarget = { CompletableFuture.completedFuture(false) } },
        )
        for ((name, mutate) in cases) {
            val fixture = ExactGetFixture().also(mutate)
            val result = fixture.runner.run(listOf(fixture.click))
            assertEquals(name, StepOutcome.BLOCKED, result.get(1, TimeUnit.SECONDS).single().outcome)
            assertTrue(name, fixture.browser.applied.isEmpty())
            assertTrue(name, fixture.approvals.isEmpty())
            assertEquals(name, StepOutcome.BLOCKED, fixture.audit.single().outcome)
        }
    }

    @Test fun aHeldGetCannotPresentAnUnprovedCropSourceOrLocator() {
        val cases = listOf(Triple(false, true, "/cart/add"), Triple(true, false, "/cart/add"),
            Triple(true, true, "/cart/remove"))
        for ((bindCrop, visible, locator) in cases) {
            val fixture = ExactGetFixture()
            val result = fixture.runner.run(listOf(fixture.click))
            if (bindCrop) assertTrue(fixture.lease.bindPreviewCrop(fixture.crop))
            val held = fixture.hold(display = fixture.browser.uri.resolve(locator), sourceVisible = visible,
                cropProof = fixture.crop.takeIf { bindCrop })
            assertFalse(held.get(1, TimeUnit.SECONDS))
            assertEquals(StepOutcome.BLOCKED, result.get(1, TimeUnit.SECONDS).single().outcome)
            assertTrue(fixture.approvals.isEmpty())
        }
    }

    @Test fun anExactHeldGetShowsItsOrderedQueryAndWaitsForGuardAndAudit() {
        val fixture = ExactGetFixture()
        val result = fixture.runner.run(listOf(fixture.click))
        assertTrue(fixture.approvals.isEmpty())
        assertTrue(fixture.lease.bindPreviewCrop(fixture.crop))
        // The browser can retire its page-map proof after it stages the top-level GET.
        fixture.browser.auditedOrigin = { null }
        val wrongPath = fixture.browser.uri.resolve("/cart/remove?item=one&item=two")
        val wrongQuery = fixture.browser.uri.resolve("/cart/add?item=two&item=one")
        assertFalse(fixture.hold(destination = wrongPath).get(1, TimeUnit.SECONDS))
        assertFalse(fixture.hold(destination = wrongQuery).get(1, TimeUnit.SECONDS))
        assertFalse(fixture.hold(method = "POST").get(1, TimeUnit.SECONDS))
        assertFalse(fixture.hold(cropProof = "100-200-999").get(1, TimeUnit.SECONDS))
        assertTrue(fixture.approvals.isEmpty())

        val held = fixture.hold()
        val approval = fixture.approvals.single()
        assertEquals(fixture.display.toASCIIString(), approval.displayAddress)
        assertEquals(listOf(PreviewField("item", "one", false), PreviewField("item", "two", false)), approval.target?.fields)
        assertNull(approval.target?.displaySourceOrigin)
        assertFalse(held.isDone)
        fixture.clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
        assertTrue(fixture.runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
        assertTrue(held.get(1, TimeUnit.SECONDS))
        assertFalse(result.isDone)
        assertTrue(fixture.audit.isEmpty())

        val observed = result.thenApply {
            assertEquals(StepOutcome.APPLIED, fixture.audit.single().outcome)
            assertNull(fixture.audit.single().origin)
            it.single().outcome
        }
        fixture.checked.complete(true)
        assertEquals(StepOutcome.APPLIED, observed.get(1, TimeUnit.SECONDS))
    }

    private class ExactGetFixture {
        val browser = Browser()
        val clock = Clock()
        val display = browser.uri.resolve("/cart/add")
        val endpoint = RequestEndpoint("GET", browser.uri.resolve("/cart/add?item=one&item=two"))
        val crop = "100-200-300"
        val click = DriveStep.Click(ElementRef("100-200-300:1", "e1"))
        val approvals = mutableListOf<DriveApproval>()
        val audit = mutableListOf<DriveAuditEvent>()
        val checked = CompletableFuture<Boolean>()
        var permission = StepPermission.Ask(awaitRequest = true, expectedWrite = endpoint)
        lateinit var lease: RequestApprovalLease
        val runner = StepRunner(browser, { permission }, { context ->
            val network = object : GuardLease {
                override fun finish() = checked
                override fun cancel() = Unit
            }
            lease = RequestApprovalLease(context, network, endpoint)
            CompletableFuture.completedFuture(lease)
        }, audit::add, clock, onState = { state -> state.approval?.let(approvals::add) })

        init {
            browser.target = StepTarget(click.target, "link", "Add to cart", "a", false, endpoint.uri, null, emptyList(),
                true, TargetRect(0f, 0f, 20f, 20f), displayAddress = display, displaySourceOrigin = browser.uri.toASCIIString())
            assertTrue(runner.giveBack())
        }

        fun changeTarget(update: StepTarget.() -> StepTarget) {
            browser.target = checkNotNull(browser.target).update()
        }

        fun redirectTarget(path: String) = changeTarget { copy(destination = browser.uri.resolve(path)) }

        fun hold(
            method: String = endpoint.method,
            destination: URI = endpoint.uri,
            display: URI = this.display,
            sourceVisible: Boolean = true,
            cropProof: String? = crop,
        ) = lease.hold("t1", method, destination, displayAddress = display,
            sourceVisible = sourceVisible, cropProof = cropProof).toCompletableFuture()
    }

    @Test fun onlyTheBoundCropCanOpenAHeldApprovalAndTheCaptionIsNotRepublishedOnAllow() {
        val browser = Browser()
        val click = browser.form("post")
        val destination = checkNotNull(browser.target?.destination)
        val clock = Clock()
        val audit = mutableListOf<DriveAuditEvent>()
        val states = mutableListOf<DriveState>()
        val receipt = CompletableFuture<Boolean>()
        val network = object : GuardLease {
            override fun finish() = receipt
            override fun cancel() = Unit
        }
        lateinit var lease: RequestApprovalLease
        val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
            lease = RequestApprovalLease(context, network, delivery = receipt)
            CompletableFuture.completedFuture(lease)
        }, audit::add, clock, onState = { states.add(it) })
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(click))
        val proof = "111-222-333-444"
        assertTrue(lease.bindPreviewCrop(proof))
        assertFalse(lease.bindPreviewCrop("555-666-777-888"))
        val fields = listOf(RequestField("query", "fiction"))
        for (wrong in listOf(null, "555-666-777-888")) {
            assertFalse(lease.hold("t1", "POST", destination, fields, cropProof = wrong).toCompletableFuture()
                .get(1, TimeUnit.SECONDS))
            assertTrue(states.none { it.approval != null })
        }
        val requestId = "ordinary-fixture-request"
        assertTrue(PasskeyReleaseFixture.bind(lease, requestId))
        val held = lease.hold("t1", "POST", destination, fields, cropProof = proof).toCompletableFuture()
        val approval = checkNotNull(runner.state.approval)
        assertEquals("Search catalogue", approval.target?.name)
        assertEquals(listOf(PreviewField("query", "fiction", false)), approval.target?.fields)
        val statesBeforeDecision = states.size
        clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
        assertTrue(runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
        assertTrue(held.get(1, TimeUnit.SECONDS))
        assertTrue(PasskeyReleaseFixture.wasAuthorized(lease))
        assertNull(PasskeyReleaseFixture.authorize(lease, requestId, false, proof))
        assertTrue(lease.recordReleaseSource(false))
        assertTrue(states.drop(statesBeforeDecision).all { it.activeTarget == null })
        assertFalse(result.isDone)
        receipt.complete(true)
        assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(StepOutcome.APPLIED, audit.single().outcome)
    }

    @Test fun releaseSourceVisibilityControlsAuditAndRememberedConsent() {
        for (sourceVisibleAtRelease in listOf(true, false)) {
            val browser = Browser()
            val click = browser.form("post")
            val source = "https://example.test"
            val destination = URI("https://write.example.test/catalogue")
            browser.target = browser.target?.copy(destination = destination, displaySourceOrigin = source)
            val clock = Clock()
            val audit = mutableListOf<DriveAuditEvent>()
            lateinit var lease: RequestApprovalLease
            lateinit var receipt: CompletableFuture<Boolean>
            val runner = StepRunner(browser, { StepPermission.Ask("fixture-source", listOf(source)) }, { context ->
                val delivered = CompletableFuture<Boolean>()
                receipt = delivered
                val network = object : GuardLease {
                    override fun finish() = delivered
                    override fun cancel() = Unit
                }
                lease = RequestApprovalLease(context, network, delivery = delivered)
                CompletableFuture.completedFuture(lease)
            }, audit::add, clock)
            assertTrue(runner.giveBack())

            val result = runner.run(listOf(click))
            val fields = listOf(RequestField("query", "fiction"))
            val held = lease.hold("t1", "POST", destination, fields, displayAddress = destination,
                sourceVisible = true).toCompletableFuture()
            val approval = checkNotNull(runner.state.approval)
            assertTrue(approval.allowForSession)
            clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
            assertTrue(runner.decide(approval.id, ApprovalChoice.ALLOW_FOR_SESSION))
            assertTrue(held.get(1, TimeUnit.SECONDS))
            assertTrue(lease.recordReleaseSource(sourceVisibleAtRelease))
            receipt.complete(true)
            assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
            assertEquals(source.takeIf { sourceVisibleAtRelease }, audit.single().origin)

            val next = runner.run(listOf(click))
            val nextHeld = lease.hold("t1", "POST", destination, fields, displayAddress = destination,
                sourceVisible = true).toCompletableFuture()
            if (sourceVisibleAtRelease) {
                assertNull(runner.state.approval)
                assertTrue(nextHeld.get(1, TimeUnit.SECONDS))
                receipt.complete(true)
                assertEquals(StepOutcome.APPLIED, next.get(1, TimeUnit.SECONDS).single().outcome)
            } else {
                assertNotNull(runner.state.approval)
                assertFalse(nextHeld.isDone)
                runner.pause(PauseReason.TOUCH)
                assertFalse(nextHeld.get(1, TimeUnit.SECONDS))
                assertEquals(StepOutcome.BLOCKED, next.get(1, TimeUnit.SECONDS).single().outcome)
            }
        }
    }

    @Test fun missingHeldSourceProofCannotFallBackToThePreparedOrigin() {
        val browser = Browser()
        val click = browser.form()
        browser.target = browser.target?.copy(displaySourceOrigin = "https://example.test")
        val audit = mutableListOf<DriveAuditEvent>()
        lateinit var lease: RequestApprovalLease
        val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
            CompletableFuture.completedFuture(RequestApprovalLease(context, allowNetwork()).also { lease = it })
        }, audit::add, Clock())
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(click))
        assertNull(runner.state.approval)

        lease.cancel()

        assertEquals(StepOutcome.BLOCKED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(StepOutcome.BLOCKED, audit.single().outcome)
        assertNull(audit.single().origin)
    }

    @Test fun heldApprovalRedisplayPreservesTheOriginalOfferOnlyWithFreshProof() {
        for (stillPublic in listOf(true, false)) {
            val browser = Browser()
            val click = browser.form("post")
            val clock = Clock()
            val fresh = CompletableFuture<Boolean>()
            val audit = mutableListOf<DriveAuditEvent>()
            lateinit var lease: RequestApprovalLease
            val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
                CompletableFuture.completedFuture(RequestApprovalLease(context, allowNetwork(),
                    previewScreen = { fresh }).also { lease = it })
            }, audit::add, clock)
            assertTrue(runner.giveBack())
            val result = runner.run(listOf(click, DriveStep.Reload))
            val proof = "123-456-789"
            assertTrue(lease.bindPreviewCrop(proof))
            val held = lease.hold("t1", "POST", browser.uri.resolve("/catalogue"),
                listOf(RequestField("query", "fiction")), cropProof = proof).toCompletableFuture()
            val initial = checkNotNull(runner.state.approval)
            val refresh = runner.refreshApproval(initial)
            assertFalse(refresh.isDone)
            assertFalse(held.isDone)
            fresh.complete(stillPublic)
            assertEquals(stillPublic, refresh.get(1, TimeUnit.SECONDS))
            if (stillPublic) {
                assertSame(initial, runner.state.approval)
                assertFalse(runner.decide(initial.id, ApprovalChoice.BLOCK))
                clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
                assertTrue(runner.decide(initial.id, ApprovalChoice.BLOCK))
            } else {
                assertNull(runner.state.approval)
                assertFalse(runner.decide(initial.id, ApprovalChoice.ALLOW_ONCE))
            }
            assertFalse(held.get(1, TimeUnit.SECONDS))
            assertEquals(listOf(StepResult(StepKind.CLICK, StepOutcome.BLOCKED)), result.get(1, TimeUnit.SECONDS))
            assertEquals(StepOutcome.BLOCKED, audit.single().outcome)
            assertEquals(listOf(StepKind.CLICK), browser.applied)
        }
    }

    @Test fun heldPostMasksPrivateFieldsAndTimeoutDeniesTheActualRequest() {
        val browser = Browser()
        val click = browser.form("post")
        val clock = Clock()
        lateinit var lease: RequestApprovalLease
        var canceled = 0
        val audit = mutableListOf<DriveAuditEvent>()
        val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
            RequestApprovalLease(context, allowNetwork { canceled++ }).also { lease = it }.let { CompletableFuture.completedFuture(it) }
        }, { audit.add(it) }, clock)
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(click))
        val url = browser.uri.resolve("/catalogue")
        assertFalse(lease.hold("t1", "POST", url).toCompletableFuture().get())
        val held = lease.hold("t1", "POST", url, listOf(
            RequestField("query", "fiction"), RequestField("sort", "price"), RequestField("nonce", "fixture-nonce"),
        )).toCompletableFuture()
        assertEquals(listOf("fiction", "price", "••••"), runner.state.approval?.target?.fields?.map { it.value })
        clock.advance(119_999)
        assertFalse(held.isDone)
        clock.advance(1)
        assertFalse(held.get(1, TimeUnit.SECONDS))
        assertEquals(StepOutcome.BLOCKED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(StepOutcome.BLOCKED, audit.single().outcome)
        assertEquals(1, canceled)
    }

    @Test fun confirmedSubmissionIsAuditedAtDeadlineAndLateCheckStillGatesInput() {
        for (method in listOf("POST", "GET")) for (passes in listOf(true, false)) {
            val browser = Browser()
            val click = browser.form(method.lowercase())
            browser.target = browser.target?.copy(displaySourceOrigin = "https://example.test")
            val clock = Clock()
            val receipt = CompletableFuture<Boolean>()
            val checked = CompletableFuture<Boolean>()
            val audit = mutableListOf<DriveAuditEvent>()
            var checks = 0
            var canceled = 0
            lateinit var lease: RequestApprovalLease
            val runner = StepRunner(browser, { context ->
                if (context.step is DriveStep.Click) StepPermission.Ask() else StepPermission.Allow
            }, { context ->
                val guard = object : GuardLease {
                    override fun finish(): CompletionStage<Boolean> = checked.also { checks++ }
                    override fun cancel() { canceled++ }
                }
                CompletableFuture.completedFuture(RequestApprovalLease(context, guard, delivery = receipt).also { lease = it })
            }, { audit.add(it) }, clock)
            assertTrue(runner.giveBack())
            val result = runner.run(listOf(click, DriveStep.Reload))
            val destination = browser.uri.resolve(if (method == "GET") "/catalogue?query=fiction" else "/catalogue")
            val held = lease.hold("t1", method, destination, listOf(RequestField("query", "fiction")), sourceVisible = true)
            clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
            assertTrue(runner.decide(checkNotNull(runner.state.approval).id, ApprovalChoice.ALLOW_ONCE))
            assertTrue(held.toCompletableFuture().get(1, TimeUnit.SECONDS))
            receipt.complete(true)
            clock.advance(15_000)
            assertEquals(listOf(StepOutcome.APPLIED), result.get(1, TimeUnit.SECONDS).map(StepResult::outcome))
            assertEquals(StepOutcome.APPLIED, audit.single().outcome)
            assertNull(audit.single().origin)
            assertEquals(1, checks)
            assertEquals(0, canceled)
            assertEquals(DriveMode.YOU_ARE_DRIVING, runner.state.mode)
            assertFalse(runner.giveBack())
            assertTrue(runner.run(listOf(DriveStep.Reload)).isCompletedExceptionally)
            assertEquals(0, browser.canceled)
            assertEquals(0, canceled)
            assertEquals(listOf(StepKind.CLICK), browser.applied)
            checked.complete(passes)
            assertEquals(passes, runner.giveBack())
            assertEquals(if (passes) 0 else 1, canceled)
            assertEquals(StepOutcome.APPLIED, audit.single().outcome)
            assertEquals(listOf(StepKind.CLICK), browser.applied)
        }
    }

    @Test fun anInterruptedBatchWaitsForTheExactReceiptAndKeepsQueuedInputRevoked() {
        for (termination in listOf("Stop", "pause", "deadline")) for (sent in listOf(false, true)) {
            val browser = Browser()
            val click = browser.form("post")
            val clock = Clock()
            val receipt = CompletableFuture<Boolean>()
            val checked = CompletableFuture<Boolean>()
            val audit = mutableListOf<DriveAuditEvent>()
            var retirements = 0
            lateinit var lease: RequestApprovalLease
            val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
                val network = object : GuardLease {
                    override fun finish(): CompletionStage<Boolean> =
                        receipt.thenCompose { if (it) checked else CompletableFuture.completedFuture(false) }
                    override fun cancel() { retirements++ }
                }
                CompletableFuture.completedFuture(RequestApprovalLease(context, network, delivery = receipt,
                    settleCancellation = true).also { lease = it })
            }, audit::add, clock)
            assertTrue(runner.giveBack())
            val result = runner.run(listOf(click, DriveStep.Reload))
            val held = lease.hold("t1", "POST", browser.uri.resolve("/catalogue"), listOf(RequestField("query", "fiction")))
            clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
            assertTrue(runner.decide(checkNotNull(runner.state.approval).id, ApprovalChoice.ALLOW_ONCE))
            assertTrue(held.toCompletableFuture().get(1, TimeUnit.SECONDS))

            when (termination) {
                "Stop" -> runner.stop()
                "pause" -> runner.pause(PauseReason.TOUCH)
                else -> clock.advance(15_000)
            }
            assertEquals(when (termination) {
                "Stop" -> DriveMode.STOPPED
                "pause" -> DriveMode.YOU_ARE_DRIVING
                else -> DriveMode.DRIVING
            }, runner.state.mode)
            assertEquals(1, retirements)
            assertEquals(1, browser.canceled)
            assertFalse(result.isDone)
            assertTrue(audit.isEmpty())
            assertFalse(runner.giveBack())
            assertTrue(runner.run(listOf(DriveStep.Reload)).isCompletedExceptionally)

            receipt.complete(sent)
            val expected = when {
                sent -> StepOutcome.APPLIED
                termination == "deadline" -> StepOutcome.FAILED
                else -> StepOutcome.PAUSED
            }
            assertEquals(listOf(StepResult(StepKind.CLICK, expected)), result.get(1, TimeUnit.SECONDS))
            assertEquals(expected, audit.single().outcome)
            assertEquals(1, retirements)
            assertEquals(1, browser.canceled)
            if (sent) {
                assertFalse(runner.giveBack())
                if (termination != "Stop") assertTrue(runner.run(listOf(DriveStep.Reload)).isCompletedExceptionally)
                checked.complete(true)
                assertEquals(termination != "Stop", runner.giveBack())
            }
            clock.advance(0)
            assertEquals(listOf(StepKind.CLICK), browser.applied)
        }
    }

    @Test fun deliveredGetFormKeepsItsReceiptAfterDenialButUnsentAndUnapprovedFormsDoNot() {
        for (scenario in listOf("delivered", "unsent", "unapproved")) {
            val browser = Browser()
            val click = browser.form("get")
            val clock = Clock()
            val receipt = CompletableFuture<Boolean>()
            val checked = CompletableFuture<Boolean>()
            val audit = mutableListOf<DriveAuditEvent>()
            lateinit var lease: RequestApprovalLease
            val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
                val network = object : GuardLease {
                    override fun finish(): CompletionStage<Boolean> = checked
                    override fun cancel() = Unit
                }
                CompletableFuture.completedFuture(RequestApprovalLease(context, network, delivery = receipt).also { lease = it })
            }, { audit.add(it) }, clock)
            assertTrue(runner.giveBack())
            val result = runner.run(listOf(click, DriveStep.Reload))
            val held = lease.hold("t1", "GET", browser.uri.resolve("/catalogue?query=fiction")).toCompletableFuture()
            clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
            if (scenario == "unapproved") receipt.complete(true)
            val choice = if (scenario == "unapproved") ApprovalChoice.BLOCK else ApprovalChoice.ALLOW_ONCE
            assertTrue(runner.decide(checkNotNull(runner.state.approval).id, choice))
            assertEquals(scenario != "unapproved", held.get(1, TimeUnit.SECONDS))
            if (scenario == "delivered") receipt.complete(true)
            if (scenario != "unapproved") checked.complete(false)
            val outcome = if (scenario == "delivered") StepOutcome.APPLIED else StepOutcome.BLOCKED
            assertEquals(listOf(outcome), result.get(1, TimeUnit.SECONDS).map(StepResult::outcome))
            assertEquals(outcome, audit.single().outcome)
            assertEquals(listOf(StepKind.CLICK), browser.applied)
            if (scenario == "delivered") {
                assertEquals(DriveMode.YOU_ARE_DRIVING, runner.state.mode)
                assertFalse(runner.giveBack())
            }
        }
    }

    @Test fun linkApprovalKeepsTheExactAddressInTheGuard() {
        val browser = Browser()
        val clock = Clock()
        val exact = browser.uri.resolve("/Fixture%20Credential?mode=owner#result")
        val ref = ElementRef("123-456-789:1", "e1")
        browser.target = StepTarget(ref, "link", "Open fixture", "a", false, exact, null, emptyList(),
            true, TargetRect(0f, 0f, 40f, 20f), displaySourceOrigin = browser.uri.toString())
        val guarded = mutableListOf<URI?>()
        val runner = StepRunner(browser, { context ->
            assertEquals(exact, context.destination)
            StepPermission.Ask()
        }, { context ->
            guarded.add(context.destination)
            CompletableFuture.completedFuture(allowNetwork())
        }, {}, clock)
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(DriveStep.Click(ref)))
        val approval = checkNotNull(runner.state.approval)
        assertNull(approval.displayAddress)
        assertNull(approval.target?.destination)
        assertFalse(approval.toString().contains("Fixture%20Credential"))
        clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
        assertTrue(runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
        assertEquals(StepOutcome.APPLIED, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(listOf(exact), guarded)
    }

    @Test fun aDeliveredWriteDoesNotExtendRedirectAuthorityPastOwnerPause() {
        val browser = Browser()
        val click = browser.form("post")
        val clock = Clock()
        lateinit var lease: RequestApprovalLease
        lateinit var armRead: (URI, URI) -> CompletionStage<GuardLease?>
        val readGuard = allowNetwork()
        var redirectGuard = CompletableFuture.completedFuture<GuardLease?>(readGuard)
        val guarded = object : DriveBrowser by browser {
            override fun holdRequest(
                step: PreparedBrowserStep,
                network: GuardLease,
                expected: RequestEndpoint?,
                armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
            ): CompletionStage<RequestApprovalLease?> {
                armRead = armRedirect
                return CompletableFuture.completedFuture(lease)
            }
        }
        val confirmation = browser.uri.resolve("/confirmation")
        val runner = StepRunner(guarded, { context ->
            when (val step = context.step) {
                is DriveStep.Navigate -> if (step.uri == confirmation) StepPermission.Allow else StepPermission.Block
                else -> StepPermission.Ask()
            }
        }, { context ->
            if (context.step is DriveStep.Navigate) redirectGuard
            else {
                lease = RequestApprovalLease(context, allowNetwork())
                CompletableFuture.completedFuture(lease)
            }
        }, {}, clock)
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(click))
        val original = browser.uri.resolve("/catalogue")
        val held = lease.hold("t1", "POST", original, listOf(RequestField("query", "fiction")))
        clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
        assertTrue(runner.decide(checkNotNull(runner.state.approval).id, ApprovalChoice.ALLOW_ONCE))
        assertTrue(held.toCompletableFuture().get())
        assertEquals(StepOutcome.APPLIED, result.get().single().outcome)
        assertSame(readGuard, armRead(original, confirmation).toCompletableFuture().get(1, TimeUnit.SECONDS))
        assertNull(armRead(original, browser.uri.resolve("/other")).toCompletableFuture().get(1, TimeUnit.SECONDS))
        redirectGuard = CompletableFuture()
        val pending = armRead(original, confirmation).toCompletableFuture()
        runner.pause(PauseReason.TOUCH)
        var canceled = false
        redirectGuard.complete(allowNetwork { canceled = true })
        assertNull(pending.get(1, TimeUnit.SECONDS))
        assertTrue(canceled)
        assertNull(armRead(original, confirmation).toCompletableFuture().get(1, TimeUnit.SECONDS))
        assertTrue(runner.giveBack())
        assertNull(armRead(original, confirmation).toCompletableFuture().get(1, TimeUnit.SECONDS))
    }

    @Test fun blockAndExpiryDenyHeldRequestsBeforeAFailingObserver() {
        for (expires in listOf(false, true)) {
            val browser = Browser()
            val click = browser.form()
            val clock = Clock()
            val events = mutableListOf<DriveAuditEvent>()
            var revoked = 0
            lateinit var lease: RequestApprovalLease
            lateinit var held: CompletableFuture<Boolean>
            val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
                CompletableFuture.completedFuture(RequestApprovalLease(context, allowNetwork { revoked++ }).also { lease = it })
            }, { events.add(it) }, clock, onState = {
                if (it.mode == DriveMode.DRIVING && events.isNotEmpty()) {
                    assertFalse(held.get(1, TimeUnit.SECONDS))
                    assertEquals(1, revoked)
                    assertEquals(1, browser.canceled)
                    throw IllegalStateException("fixture observer closes the sheet")
                }
            })
            assertTrue(runner.giveBack())
            val result = runner.run(listOf(click))
            held = lease.hold("t1", "GET", browser.uri.resolve("/catalogue?query=fiction")).toCompletableFuture()
            assertFalse(held.isDone)
            val id = checkNotNull(runner.state.approval).id
            val failure = runCatching {
                if (expires) clock.advance(StepRunner.APPROVAL_TIMEOUT_MS) else {
                    clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
                    runner.decide(id, ApprovalChoice.BLOCK)
                }
            }.exceptionOrNull()
            assertEquals("fixture observer closes the sheet", failure?.message)
            assertNull(runner.state.approval)
            assertEquals(StepOutcome.BLOCKED, events.single().outcome)
            assertEquals(StepOutcome.BLOCKED, result.get(1, TimeUnit.SECONDS).single().outcome)
        }
    }

    @Test fun stopDuringTheTapGuardDeniesTheHeldRequestAndDiscardsTheQueuedStep() {
        val browser = Browser()
        val click = browser.form()
        val clock = Clock()
        val audit = mutableListOf<DriveAuditEvent>()
        var canceled = 0
        lateinit var lease: RequestApprovalLease
        val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
            lease = RequestApprovalLease(context, allowNetwork { canceled++ })
            CompletableFuture.completedFuture(lease)
        }, audit::add, clock)
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(click, DriveStep.Reload))
        val held = lease.hold("t1", "GET", browser.uri.resolve("/catalogue?query=fiction")).toCompletableFuture()
        val approval = checkNotNull(runner.state.approval)
        assertEquals(approval.shownAt, clock.nowMillis())
        assertFalse(runner.decide(approval.id, ApprovalChoice.BLOCK))
        assertFalse(held.isDone)

        runner.stop()

        assertEquals(DriveMode.STOPPED, runner.state.mode)
        assertFalse(runner.giveBack())
        assertFalse(held.get(1, TimeUnit.SECONDS))
        assertEquals(1, canceled)
        clock.advance(StepRunner.APPROVAL_TIMEOUT_MS)
        assertFalse(runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
        assertEquals(listOf(StepKind.CLICK), browser.applied)
        assertEquals(listOf(StepResult(StepKind.CLICK, StepOutcome.BLOCKED)), result.get(1, TimeUnit.SECONDS))
        assertEquals(listOf(StepOutcome.BLOCKED), audit.map { it.outcome })
    }

    @Test fun aPlainGuardCannotDispatchAFormAndDynamicCredentialsHandOff() {
        val browser = Browser()
        val click = browser.form()
        val plain = StepRunner(browser, { StepPermission.Ask() }, {
            CompletableFuture.completedFuture(allowNetwork())
        }, {}, Clock())
        assertTrue(plain.giveBack())
        assertEquals(StepOutcome.BLOCKED, plain.run(listOf(click)).get(1, TimeUnit.SECONDS).single().outcome)
        assertTrue(browser.applied.isEmpty())

        for (field in listOf("otp_code", "OTPCode", "credentials%5Bverification_code%5D")) {
            lateinit var lease: RequestApprovalLease
            val owner = StepRunner(browser, { StepPermission.Ask() }, { context ->
                CompletableFuture.completedFuture(RequestApprovalLease(context, allowNetwork()).also { lease = it })
            }, {}, Clock())
            assertTrue(owner.giveBack())
            val result = owner.run(listOf(click))
            val url = browser.uri.resolve("/catalogue?query=fiction&$field=165479")
            val request = lease.hold("t1", "GET", url).toCompletableFuture()
            assertFalse(request.get(1, TimeUnit.SECONDS))
            assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
            assertNull(owner.state.approval)
            assertTrue(checkNotNull(owner.state.handOff?.target?.fields?.last()).masked)
        }
    }

    @Test fun assembledCardPatternsInANameOrValueMaskTheFieldAndRefuseTheRequest() {
        val samples = listOf(
            RequestField("shelf[0000-0000-0000-0000]", "paper") to "••••",
            RequestField("reference", "0000\u00a00000 0000 0000") to "reference",
        )
        for (method in listOf("GET", "POST")) for ((field, displayName) in samples) {
            val browser = Browser()
            val click = browser.form(method.lowercase())
            val audit = mutableListOf<DriveAuditEvent>()
            lateinit var lease: RequestApprovalLease
            val runner = StepRunner(browser, { StepPermission.Allow }, { context ->
                CompletableFuture.completedFuture(RequestApprovalLease(context, allowNetwork()).also { lease = it })
            }, { audit.add(it) }, Clock())
            assertTrue(runner.giveBack())
            val result = runner.run(listOf(click))
            val type = if (method == "GET") PreviewValueType.FORM else PreviewValueType.JSON_STRING
            val request = if (method == "GET") {
                val name = URLEncoder.encode(field.name, "UTF-8")
                val value = URLEncoder.encode(field.value, "UTF-8")
                lease.hold("t1", method, browser.uri.resolve("/catalogue?sort=price&$name=$value"))
            } else {
                lease.hold("t1", method, browser.uri.resolve("/catalogue"), listOf(
                    RequestField("sort", "\"price\"", type), RequestField(field.name, "\"${field.value}\"", type),
                ))
            }
            assertFalse(request.toCompletableFuture().get(1, TimeUnit.SECONDS))
            assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
            assertEquals(StepOutcome.YOUR_TURN, audit.single().outcome)
            assertNull(runner.state.approval)
            val target = checkNotNull(runner.state.handOff?.target)
            assertNull(target.destination)
            val sort = if (method == "GET") "price" else "\"price\""
            assertEquals(listOf(PreviewField("sort", sort, false, type), PreviewField(displayName, "••••", true, type)), target.fields)
        }
    }

    @Test fun discoveredCredentialValuesInHeldFieldsMaskAndHandOff() {
        val browser = Browser()
        val click = browser.form("post")
        val url = browser.uri.resolve("/catalogue")
        val audit = mutableListOf<DriveAuditEvent>()
        lateinit var lease: RequestApprovalLease
        val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
            CompletableFuture.completedFuture(RequestApprovalLease(context, allowNetwork()).also { lease = it })
        }, { audit.add(it) }, Clock())
        assertTrue(runner.giveBack())
        val result = runner.run(listOf(click))
        val body = listOf(RequestField("note", "••••", PreviewValueType.JSON_STRING, knownCredential = true))
        val maskedQuery = listOf(RequestField("topic", "••••", knownCredential = true))
        val unexpectedQuery = browser.uri.resolve("/catalogue?sort=price")
        assertFalse(lease.hold("t1", "POST", unexpectedQuery, body, maskedQuery).toCompletableFuture().get())
        assertFalse(lease.hold("t1", "POST", url, body, listOf(RequestField("sort", "price"))).toCompletableFuture().get())
        assertFalse(lease.hold("t1", "POST", url, body, maskedQuery).toCompletableFuture().get(1, TimeUnit.SECONDS))
        assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(StepOutcome.YOUR_TURN, audit.single().outcome)
        assertNull(runner.state.approval)
        val target = checkNotNull(runner.state.handOff?.target)
        assertNull(target.destination)
        assertEquals(listOf(PreviewField("topic", "••••", true),
            PreviewField("note", "••••", true, PreviewValueType.JSON_STRING)), target.fields)
    }

    private fun allowNetwork(cancel: () -> Unit = {}) = object : GuardLease {
        override fun finish(): CompletionStage<Boolean> = CompletableFuture.completedFuture(true)
        override fun cancel() = cancel.invoke()
    }
}
