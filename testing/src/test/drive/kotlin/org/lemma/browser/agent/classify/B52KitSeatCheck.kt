// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.*
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.agent.tabs.DriveOpenSource
import org.lemma.browser.agent.tabs.DriveTabs
import org.lemma.browser.agent.tabs.PersonalDriveTabs
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Drive the production command and runner with controllable native reads and a recording browser. */
internal object B52KitSeatCheck {
    private val first = DriveStep.Click(ElementRef("12345:1", "e1"))
    private val second = DriveStep.Click(ElementRef("12345:1", "e2"))
    private val page = StepContext(DriveStep.ReadMap, "t1", URI("https://shop.test"))

    private class Seat(
        override val requiresTabBinding: Boolean,
        val binding: DriveTabBinding = DriveTabBinding("t1", 4L, DriveTabProfile.PERSONAL),
        policy: DrivePolicy = DrivePolicy { StepPermission.Allow },
    ) : DriveBrowser, DriveScheduler {
        lateinit var reviewAllowed: (StepContext) -> Boolean
        var selected = binding
        val effects = mutableListOf<DriveStep>()
        val prepared = mutableListOf<DriveStep>()
        val reviews = mutableListOf<CompletableFuture<ReviewPage?>>()
        val guards = mutableListOf<DriveStep>()
        val audit = mutableListOf<DriveAuditEvent>()
        val refs = ReviewReferences()
        override fun currentTabBinding() = selected.takeIf { requiresTabBinding }
        override fun isAvailable() = true
        override fun tabs() = listOf(DriveTab("t1", "Fixture", false, true))
        override fun nowMillis() = 0L
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            if (delayMillis == 0L) action()
            return AutoCloseable {}
        }
        override fun dispatch(action: () -> Unit) = action()
        override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
            prepared += step
            val click = step as DriveStep.Click
            return CompletableFuture.completedFuture(object : PreparedBrowserStep {
                override val context = StepContext(step, "t1", page.page, target = StepTarget(
                    click.target, "button", "Count", "button", false, null, null, emptyList(), true,
                    TargetRect(0f, 0f, 20f, 20f)))
                override fun screenPresentation() = CompletableFuture.completedFuture(true)
            })
        }
        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
            check(stillAuthorized())
            effects += step.context.step
            return CompletableFuture.completedFuture(true)
        }
        override fun cancelInput() = Unit

        val runner = ClassifiedStepRunner(this, policy, { context ->
            guards += context.step
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }, { audit += it }, this, { canRead ->
            check(canRead(page))
            reviewAllowed = canRead
            CompletableFuture<ReviewPage?>().also { reviews += it }
        }, {}, {}, { steps, canRead ->
            refs.capture(steps) { step ->
                check(canRead(page))
                prepare(step)
            }
        }, refs::renew)

        init { check(runner.giveBack()) }

        fun dispatchClicks(bind: (DriveStep, DriveStep) -> Boolean) =
            if (requiresTabBinding) runner.runBoundCommand(listOf(first, second).map { BoundDriveStep(it, binding) }, bind)
            else runner.runCommand(listOf(first, second), bind)

        fun showRenewal(name: String = "Count") {
            refs.observe(page, "12345:2", listOf(ReviewReference("e1", "button", name, "button")))
        }
    }

    private fun CompletableFuture<List<StepResult>>.receipts(): List<StepResult> {
        check(isDone) { "A synchronous command or released review is still pending" }
        return join()
    }

    fun run() {
        for (bound in listOf(false, true)) {
            // Omit the callback entirely, just like the original plain API.
            with(Seat(bound)) {
                val result = if (bound) runner.runBoundCommand(listOf(BoundDriveStep(first, binding)))
                    else runner.runCommand(listOf(first))
                check(result.receipts().single().outcome == StepOutcome.APPLIED)
                check(reviews.isEmpty() && prepared == listOf(first) && effects.single() === first)
            }
            with(Seat(bound)) {
                val pending = dispatchClicks { _, _ -> false }
                check(!pending.isDone && prepared == listOf(first, second) && effects.isEmpty() && guards.isEmpty())
                reviews.single().complete(ReviewPage(page.page, ClassifiedAction.HUMAN_CHECK))
                val refusal = pending.receipts().single()
                check(refusal.outcome == StepOutcome.YOUR_TURN && refusal.code == "human_check")
                check(effects.isEmpty() && guards.isEmpty())
            }
            with(Seat(bound)) {
                val pending = dispatchClicks { _, _ -> false }
                reviews.single().complete(null)
                check(!pending.isDone && reviews.size == 2 && effects == listOf(first) && guards == effects)
                reviews.last().complete(ReviewPage(page.page, ClassifiedAction.PAYMENT))
                check(pending.receipts().single().outcome == StepOutcome.APPLIED)
                check(runner.state.mode == DriveMode.YOUR_TURN && effects == listOf(first) && guards == effects)
                check(audit.map { it.outcome } == listOf(StepOutcome.APPLIED, StepOutcome.YOUR_TURN))
                check(audit.last().kind == StepKind.READ_MAP)
            }
            with(Seat(bound)) {
                var renewals = 0
                val pending = dispatchClicks { _, _ -> renewals++; false }
                reviews.single().complete(null)
                check(effects == listOf(first) && reviews.size == 2)
                reviews.last().complete(null)
                check(!pending.isDone && reviews.size == 3 && effects == listOf(first, second))
                reviews.last().complete(null)
                check(pending.receipts().map { it.outcome } == listOf(StepOutcome.APPLIED, StepOutcome.APPLIED))
                check(renewals == 0 && guards == effects)
            }
        }
        for (bound in listOf(false, true)) plainWrite(bound)
        boundRefusals()
        renewal()
        personalReview()
    }

    /** A delivered POST is still pending while the guard checks it, then fenced if that check fails. */
    private fun plainWrite(bound: Boolean) {
        val seat = Seat(bound)
        val destination = page.page.resolve("/results")
        val delivery = CompletableFuture<Boolean>()
        val postCheck = CompletableFuture<Boolean>()
        lateinit var lease: RequestApprovalLease
        lateinit var released: CompletableFuture<Boolean>
        var deliveries = 0
        val browser = object : DriveBrowser by seat {
            override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
                val target = StepTarget(first.target, "textbox", "Search", "search", false, destination,
                    "POST", emptyList(), true, TargetRect(0f, 0f, 20f, 20f))
                return CompletableFuture.completedFuture(object : PreparedBrowserStep {
                    override val context = StepContext(step, "t1", page.page, destination, target)
                })
            }
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                deliveries++
                released = lease.hold("t1", "POST", destination, body = emptyList()).toCompletableFuture()
                return CompletableFuture.completedFuture(stillAuthorized())
            }
        }
        val runner = ClassifiedStepRunner(browser, { StepPermission.Allow }, { context ->
            lease = RequestApprovalLease(context, object : GuardLease {
                override fun finish() = postCheck
                override fun cancel() = Unit
            }, delivery = delivery)
            CompletableFuture.completedFuture(lease)
        }, {}, seat, { error("Plain work entered review") }, {}, {})
        check(runner.giveBack())
        fun send(steps: List<DriveStep>) = if (bound) {
            runner.runBoundCommand(steps.map { BoundDriveStep(it, seat.binding) })
        } else runner.runCommand(steps)
        val steps = listOf(DriveStep.Key(DriveKey.ENTER))
        fun rejected(reason: String) {
            val result = send(steps)
            check(result.isCompletedExceptionally)
            val failure = runCatching { result.join() }.exceptionOrNull()?.cause
            check(failure is IllegalStateException && failure.message == reason)
        }
        val write = send(steps)
        check(released.getNow(false) && !write.isDone)
        delivery.complete(true)
        check(lease.submissionDelivered() && !write.isDone)
        check(runCatching { send(emptyList()) }.exceptionOrNull() is IllegalArgumentException)
        rejected("A drive batch is already active")
        postCheck.complete(false)
        check(write.receipts().single().outcome == StepOutcome.APPLIED)
        rejected("A confirmed write requires a successful guard check")
        check(deliveries == 1 && !runner.giveBack())
        runner.stop()
    }

    private fun personalReview() {
        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() + "  https://shop.test: general\n") }
        val site = checkNotNull(Origin.parse("https://shop.test"))
        for (case in listOf("live", "revoke-before", "expire-between", "revoke-before-dispatch")) {
            val tabs = DriveTabs()
            checkNotNull(tabs.open("t1", DriveOpenSource.STANDALONE, null, null))
            check(tabs.select("t1"))
            val owner = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL)).after.binding
            var now = 0L
            val grants = PersonalDriveTabs(tabs) { now }
            val requested = mutableListOf<Origin>()
            val policy = DriveRulePolicy(RuleEngine(defaults), { origin, action ->
                DriveRuleInputs(RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action,
                    Preset.STANDARD), approvedInSetup = true)
            }) { _: StepTarget -> ActionClass.READ }
                .withPersonalReadGate({ tabs.identity(it)?.binding }, grants::permitsRead) { _, origin -> requested += origin }
            check(policy.evaluate(page) == StepPermission.Block)
            check(requested == listOf(site))
            requested.clear()
            check(grants.allowAfterScreenLock(owner, site, verified = true))
            with(Seat(true, owner, policy)) {
                val calls = mutableListOf<Pair<DriveStep, DriveStep>>()
                val pending = dispatchClicks { original, replacement ->
                    calls += original to replacement
                    true
                }
                check(!pending.isDone && reviews.size == 1 && reviewAllowed(page))
                check(prepared == listOf(first, second) && effects.isEmpty())
                if (case.startsWith("revoke")) {
                    if (case == "revoke-before-dispatch") {
                        // A verified replacement may be ready while the review completion is still queued.
                        showRenewal()
                        check(refs.renew(first) == first.copy(target = ElementRef("12345:2", "e1")))
                    }
                    grants.revokeTab(owner.tabRef)
                    check(!reviewAllowed(page) && requested == listOf(site))
                    if (case == "revoke-before") reviews.single().completeExceptionally(ReviewReadUnavailable())
                    else reviews.single().complete(null) // Even an already-cleared read cannot authorize input.
                    check(pending.receipts().single().outcome == StepOutcome.BLOCKED)
                    check(effects.isEmpty() && guards.isEmpty() && calls.isEmpty())
                    check(audit.single().kind == first.kind && audit.single().outcome == StepOutcome.BLOCKED)
                    return@with
                }
                showRenewal()
                reviews.single().complete(null)
                val (source, replacement) = calls.single()
                check(source === first && replacement == first.copy(target = ElementRef("12345:2", "e1")))
                check(effects.single() === replacement && !pending.isDone && reviews.size == 2)
                check(reviewAllowed(page))
                if (case == "expire-between") {
                    now = PersonalDriveTabs.READ_MILLIS
                    check(!reviewAllowed(page) && requested == listOf(site))
                    reviews.last().completeExceptionally(ReviewReadUnavailable())
                    val applied = pending.receipts().single()
                    check(applied.outcome == StepOutcome.APPLIED && applied.page == owner)
                    check(effects.single() === replacement && audit.last().outcome == StepOutcome.BLOCKED)
                    check(audit.last().kind == StepKind.READ_MAP)
                } else {
                    reviews.last().complete(null)
                    check(effects.size == 2 && effects.last() === second && reviews.size == 3)
                    reviews.last().complete(null)
                    val receipts = pending.receipts()
                    check(requested.isEmpty())
                    check(receipts.size == 2 && receipts.all { it.outcome == StepOutcome.APPLIED && it.page == owner })
                }
                check(calls.size == 1 && guards == effects)
            }
        }
    }

    private fun boundRefusals() {
        with(Seat(true)) {
            val result = runner.runCommand(listOf(first)) { _, _ -> true }.receipts().single()
            check(result.outcome == StepOutcome.BLOCKED && result.code == "stale_tab")
            check(prepared.isEmpty() && reviews.isEmpty() && effects.isEmpty())
        }
        with(Seat(true)) {
            val stale = binding.copy(tabVersion = binding.tabVersion - 1)
            val result = runner.runBoundCommand(listOf(BoundDriveStep(first, stale))) { _, _ -> true }
            val receipt = result.receipts().single()
            check(receipt.outcome == StepOutcome.BLOCKED && receipt.code == "stale_tab")
            check(prepared.isEmpty() && reviews.isEmpty() && effects.isEmpty())
        }
        with(Seat(true)) {
            val pending = dispatchClicks { _, _ -> true }
            reviews.single().complete(null)
            check(effects == listOf(first) && !pending.isDone)
            selected = binding.copy(tabVersion = binding.tabVersion + 1)
            reviews.last().complete(null)
            val outcomes = pending.receipts()
            check(outcomes.map { it.outcome } == listOf(StepOutcome.APPLIED, StepOutcome.BLOCKED))
            check(outcomes.first().page == binding && outcomes.last().code == "stale_tab")
            check(effects == listOf(first) && guards == effects)
        }
    }

    private fun renewal() {
        for (case in listOf("accept", "refuse", "throw", "changed")) with(Seat(true)) {
            val calls = mutableListOf<Pair<DriveStep, DriveStep>>()
            val pending = runner.runBoundCommand(listOf(BoundDriveStep(first, binding))) { original, renewed ->
                calls += original to renewed
                if (case == "throw") error("Host cannot rebind")
                case == "accept"
            }
            check(prepared.single() === first && effects.isEmpty() && !pending.isDone)
            showRenewal(if (case == "changed") "Different action" else "Count")
            reviews.single().complete(null)
            if (case == "changed") check(calls.isEmpty())
            else {
                val (source, replacement) = calls.single()
                check(source === first && replacement == first.copy(target = ElementRef("12345:2", "e1")))
            }
            if (case == "accept") {
                val replacement = calls.single().second
                check(effects.single() === replacement && guards.single() === replacement && reviews.size == 2)
                reviews.last().complete(null)
                val result = pending.receipts().single()
                check(result.outcome == StepOutcome.APPLIED && result.page == binding)

                // Neither the prior opt-in nor its positive renewal decision can survive this job.
                val plain = runner.runBoundCommand(listOf(BoundDriveStep(second, binding)))
                check(plain.receipts().single().outcome == StepOutcome.APPLIED)
                check(reviews.size == 2 && effects.last() === second)
                val again = runner.runBoundCommand(listOf(BoundDriveStep(first, binding))) { _, _ -> false }
                check(reviews.size == 3 && !again.isDone)
                showRenewal()
                reviews.last().complete(null)
                check(again.receipts().single().outcome == StepOutcome.BLOCKED)
                check(calls.size == 1 && effects.size == 2)
            } else {
                check(pending.receipts().single().outcome == StepOutcome.BLOCKED)
                check(effects.isEmpty() && guards.isEmpty() && prepared.size == 1)
            }
        }
    }
}
