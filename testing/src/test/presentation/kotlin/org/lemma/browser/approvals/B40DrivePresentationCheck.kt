// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import java.util.concurrent.CompletableFuture
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DrivingTargetDisplay
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalFrame
import org.lemma.browser.agent.approval.ApprovalSummary
import org.lemma.browser.agent.approval.PasskeyChoice
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.lemma.browser.agent.approval.PasskeyReply
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest

object B40DrivePresentationCheck {
    @JvmStatic fun main(args: Array<String>) {
        tokensFollowTheTheme()
        bandFollowsRuntimeModes()
        heldClickReservesTheMapperForInput()
        ownerHandoffExpiresOnce()
        lineWaitAndProgressBelongToTheCurrentStep()
        taskColumnsUseTheLiveWindow()
        lineTimelineUsesOneClockAndOnlyAcceptedEvents()
        countdownUsesTheExistingApprovalDeadline()
        activityUsesTheRecordedStepList()
        confirmationUsesMerchantDetails()
        onlyACheckoutBoundLaunchOffersPaymentAcknowledgement()
        println("B40 Drive presentation checks passed")
    }

    private fun heldClickReservesTheMapperForInput() {
        val display = DrivingTargetDisplay()
        val click = DriveStep.Click(ElementRef("100-200:1", "e1"))
        val old = TargetRect(10f, 10f, 90f, 30f)
        val fresh = old.copy(top = 20f, bottom = 40f)
        val reads = mutableListOf<CompletableFuture<TargetRect?>>()
        var current = true
        fun locate() = display.locate({ current }) { CompletableFuture<TargetRect?>().also { reads.add(it) } }

        val initial = locate()
        reads.single().complete(old)
        check(initial.join() == old)

        val pending = locate()
        data class Operation(val step: DriveStep)
        val first = Operation(click)
        display.reserve(first, click, held = true)
        repeat(25) { check(locate().getNow(old) == null) }
        check(reads.size == 2)
        display.release(first)
        reads.last().complete(old)
        check(pending.join() == null)

        val resumed = locate()
        check(reads.size == 3 && !resumed.isDone)
        reads.last().complete(fresh)
        check(resumed.join() == fresh)

        val interrupted = locate()
        val replacement = first.copy()
        display.reserve(first, click, held = true)
        display.reserve(replacement, click, held = true)
        display.release(first)
        reads.last().complete(old)
        check(interrupted.join() == null && locate().getNow(old) == null && reads.size == 4)
        display.release(replacement)

        display.reserve(first, click, held = false)
        display.reserve(first, DriveStep.Type(click.target, "text"), held = true)
        val stale = locate()
        current = false
        reads.last().complete(fresh)
        check(stale.join() == null && locate().getNow(old) == null && reads.size == 5)
        current = true
        val undisclosed = locate()
        reads.last().complete(null)
        check(undisclosed.join() == null && reads.size == 6)
    }

    private fun tokensFollowTheTheme() {
        val paper = listOf(0xFFF5F3EFL, 0xFFFFFFFFL, 0xFFFFFFFFL, 0xFFD4D1C9L, 0xFF181716L, 0xFF5E5D59L,
            0xFF6F6E69L, 0xFFA14469L, 0xFFA8476DL, 0xFF2F6DB5L)
        val graphite = listOf(0xFF262624L, 0xFF343432L, 0xFF3B3B39L, 0xFF50504DL, 0xFFF9F9F5L, 0xFFCAC9C1L,
            0xFFA7A79FL, 0xFFF2B8CBL, 0xFFD885A2L, 0xFF8DB8EAL)
        fun roles(colors: LemmaColors) = colors.run {
            listOf(surfacePage, surfaceRaised, surfaceOverlay, borderSubtle, textPrimary, textSecondary, textTertiary,
                linkFg, actionBg, statusInfo)
        }

        check(roles(LemmaTokens.v8Palette(BrowserSurfaceTheme.SYSTEM, false)) == paper)
        check(roles(LemmaTokens.v8Palette(BrowserSurfaceTheme.SYSTEM, true)) == graphite)
        check(roles(LemmaTokens.v8Palette(BrowserSurfaceTheme.DAY, true)) == paper)
        check(roles(LemmaTokens.v8Palette(BrowserSurfaceTheme.NIGHT, false)) == graphite)
    }

    private fun onlyACheckoutBoundLaunchOffersPaymentAcknowledgement() {
        data class FixtureCheckout(val site: String)
        val state = PaymentLaunchSignal()
        check(state.acknowledgement() == null)
        val first = FixtureCheckout("shop.fixture.invalid")
        state.update(first)
        val stale = checkNotNull(state.acknowledgement())
        state.update(first)
        check(!state.reported) // Rendering checkout again must not advance the handoff.
        val replacement = first.copy()
        state.update(replacement)
        check(!stale() && !state.reported)
        val launch = checkNotNull(state.acknowledgement())
        check(launch() && state.reported && !launch())
        state.update(null)
        check(!state.reported && state.acknowledgement() == null)
        state.update(replacement)
        check(!launch() && !state.reported)
    }

    private fun bandFollowsRuntimeModes() {
        fun band(mode: DriveMode, prompt: String? = null) = driveBandPresentation(
            mode, "Claude", "Compare kettles", 22 * 60_000L + 1, prompt,
        )

        val driving = checkNotNull(band(DriveMode.DRIVING))
        check(driving.announcement == "Claude is driving · Compare kettles · 23 min")
        check(driving.action == DriveBandAction.TAKE_OVER && !driving.amber)
        val approval = checkNotNull(band(DriveMode.WAITING_FOR_YOU))
        check(approval.amber && approval.announcement == "Waiting for you · Claude is paused")
        val handoff = checkNotNull(band(DriveMode.YOUR_TURN, "Sign in to continue"))
        check(handoff.amber && handoff.announcement == "Your turn · sign in to continue" && handoff.action == null)
        val paused = checkNotNull(band(DriveMode.YOU_ARE_DRIVING))
        check(paused.announcement == "Claude is paused · Compare kettles" && paused.action == DriveBandAction.GIVE_BACK)
        check(band(DriveMode.STOPPED) == null)
    }

    private fun ownerHandoffExpiresOnce() {
        val timeout = YourTurnTimeout()
        timeout.update(true, now = 10L)
        timeout.update(true, now = 300_000L)
        check(!timeout.expired(600_009L))
        check(timeout.expired(600_010L))
        check(!timeout.expired(600_011L))
        timeout.update(false, now = 610_000L)
        timeout.update(true, now = 700_000L)
        check(!timeout.expired(1_299_999L))
        timeout.update(false, now = 1_299_999L)
        check(!timeout.expired(1_300_000L))
    }

    private fun lineWaitAndProgressBelongToTheCurrentStep() {
        val timeout = YourTurnTimeout()
        timeout.update(true, now = 10L, line = true)
        timeout.update(true, now = 29 * 60_000L, line = true)
        check(!timeout.expired(29 * 60_000L + 10L))
        check(!timeout.expired(1_800_009L))
        check(timeout.expired(1_800_010L))
        check(!timeout.expired(31 * 60_000L + 10L))
        val late = YourTurnTimeout()
        late.update(true, now = 0, line = true)
        check(late.expired(31 * 60_000L))
        val progress = DriveStepProgress(8, 20, "Checking dates", "Comparing calendar entries")
        val working = checkNotNull(driveBandPresentation(DriveMode.DRIVING, "Assistant", "Task", 60_000, null))
        check(working.withStep(null) === working)
        check(working.withStep(progress).announcement == "Checking dates · 8 of 20 · Comparing calendar entries")
        check(working.withStep(progress.copy(step = 4, total = 5)).detail == progress.line)
        for (mode in listOf(DriveMode.YOUR_TURN, DriveMode.YOU_ARE_DRIVING, DriveMode.WAITING_FOR_YOU)) {
            val guarded = checkNotNull(driveBandPresentation(mode, "Assistant", "Task", 60_000, null))
            check(guarded.withStep(progress) === guarded)
        }
        check(runCatching { progress.copy(step = 0) }.isFailure)
        check(runCatching { progress.copy(step = 21) }.isFailure)
        check(runCatching { progress.copy(total = 61) }.isFailure)
        check(runCatching { progress.copy(line = "not\none line") }.isFailure)
    }

    private fun taskColumnsUseTheLiveWindow() {
        for (density in listOf(1f, 1.5f, 2f, 3f)) {
            val minimum = (840 * density).toInt()
            check(DriveTaskColumns.measure(minimum - 1, density) == null)
            val threshold = checkNotNull(DriveTaskColumns.measure(minimum, density))
            check(threshold.page == minimum / 2 && threshold.chat == minimum / 2)
            val width = (1180 * density).toInt()
            val wide = checkNotNull(DriveTaskColumns.measure(width, density))
            check(wide.chat == (428 * density).toInt() && wide.page + wide.chat == width)
        }
    }

    private fun lineTimelineUsesOneClockAndOnlyAcceptedEvents() {
        var time = java.time.Instant.parse("2026-12-24T09:41:00Z")
        val clock = object : java.time.Clock() {
            override fun getZone() = java.time.ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId) = java.time.Clock.fixed(time, zone)
            override fun instant() = time
        }
        val log = DriveActivityLog(clock) { check(it.kind != StepKind.DOWNLOAD) }
        for (id in 1..5) {
            val origin = if (id <= 2) "https://first.invalid" else "https://second.invalid"
            repeat(2) { log.record(DriveAuditEvent(StepKind.READ_MAP, "t$id", origin, StepOutcome.APPLIED)) }
            time = time.plusSeconds(60)
        }
        check(runCatching { log.record(DriveAuditEvent(StepKind.DOWNLOAD, "t6", "https://third.invalid", StepOutcome.BLOCKED)) }.isFailure)
        check(log.coverage == "5 pages on 2 sites" && log.elapsed == "4 minutes")
        check(log.timeline().size == 5 && log.timeline().sumOf { it.repetitions } == 10)
        check(log.timeline().first().time == "9:41")
        check(log.timeline("t1").single().description == "Read the page, 2 times")
        check(log.timeline("t6").isEmpty())
        check(log.readRecorded(9, "t5") && !log.readRecorded(8, "t5") && !log.readRecorded(9, "t4"))
        log.record(DriveAuditEvent(StepKind.CLICK, "t2", "https://first.invalid", StepOutcome.BLOCKED))
        check(!log.readRecorded(9, "t5") && !log.readRecorded(10, "t2"))
        check(log.blocked && log.timeline("t2").last().detail.endsWith("Blocked"))
        check(log.timeline("t2").last().description == "Click element")
        val rows = (1..5).map { DriveGroupRow("t$it", it.toString(),
            org.lemma.browser.agent.tabs.DriveTabProfile.PERSONAL, false, false, null, "Working") }
        val expanded = DriveGroupPresentation("Task", rows).withHistory(log).rows
        check(expanded.map { it.tileWords() } == rows.map { it.tileWords() })
        check(expanded.sumOf { it.history!!.lines().size } == log.timeline().size)
        check(expanded.first().activityWords().endsWith("9:41 · Read the page, 2 times"))
        check(expanded[1].activityWords().endsWith("9:46 · Click element · Blocked"))
        check(expanded.first().activityWords().contains("Click element").not())
    }

    private fun countdownUsesTheExistingApprovalDeadline() {
        val scheduler = TestScheduler()
        val defaults = RuleDefaults.bundled()
        val origin = checkNotNull(Origin.parse("https://transaction.fixture.invalid"))
        val details = ApprovalDetails.Order(listOf("Electric kettle"), "₹849", "UPI", "Local delivery")
        val summary = ApprovalSummary("session", "step", "tab", origin, ElementRef("100-200:1", "e1"), details)
        val request = RuleRequest("owner", "phone", "session", defaults.revision, origin, details.action, Preset.STANDARD)
        val requirement = RuleEngine(defaults, passkeyEnabled = true).evaluateStep(request, summary.bytes()).passkey
        var signRequests = 0
        val authority = ApprovalAuthority({
            signRequests++
            CompletableFuture.completedFuture(null)
        }, { null })
        val prompt = checkNotNull(PasskeyPrompt.open(summary, requirement, authority, scheduler))
        fun clock() = ApprovalCountdown(prompt.approvalTimeLeftMs())

        check(prompt.markPresented())
        check(clock().display == "2:00" && !clock().finalMinute)
        check(!prompt.canChoose(PasskeyChoice.APPROVE))
        scheduler.advanceTo(59_999L)
        check(clock().display == "1:01" && !clock().finalMinute)
        check(!prompt.markPresented())
        scheduler.advanceTo(60_000L)
        check(clock().display == "1:00" && clock().finalMinute && prompt.canChoose(PasskeyChoice.APPROVE))
        check(clock().announcement("Approval time left") == "Approval time left, 1 minutes 0 seconds")
        check(ApprovalFrame.LIFETIME_MS == 60_000L)
        scheduler.advanceTo(119_999L)
        check(clock().display == "0:01" && !clock().expired)
        scheduler.advanceTo(120_000L)
        check(clock().display == "0:00" && clock().expired && !clock().finalMinute)
        check(prompt.result.toCompletableFuture().join() == PasskeyReply.Blocked)
        check(!prompt.choose(PasskeyChoice.APPROVE) && signRequests == 0)
    }

    private fun activityUsesTheRecordedStepList() {
        val audit = mutableListOf<DriveAuditEvent>()
        val log = DriveActivityLog { event ->
            check(event.kind != StepKind.DOWNLOAD)
            audit += event
        }
        fun step(kind: StepKind, outcome: StepOutcome = StepOutcome.APPLIED, origin: String? = null) =
            DriveAuditEvent(kind, "tab", origin, outcome)

        check(log.summary == "No activity yet")
        repeat(3) { log.record(step(StepKind.TAB_OPEN)) }
        repeat(14) { log.record(step(StepKind.READ_MAP, origin = "https://shop.fixture.invalid")) }
        log.record(step(StepKind.TYPE))
        log.record(step(StepKind.TYPE, StepOutcome.BLOCKED))
        check(runCatching { log.record(step(StepKind.DOWNLOAD)) }.isFailure)
        check(log.summary == "Opened 3 tabs · read 14 pages · typed 1 field")
        check(log.steps == audit.map { DriveActivityEntry(it.kind, it.origin, it.outcome) })
        check(log.steps.last().detail == "Blocked" && log.steps[3].label == "Read page")
    }

    private fun confirmationUsesMerchantDetails() {
        val saturday = java.time.LocalDate.of(2026, 12, 26)
        check(DriveOrderConfirmation.arrivalDate("2026-12-26") == saturday)
        check(DriveOrderConfirmation.arrivalDate("Saturday 26 December 2026") == saturday)
        for (date in listOf(null, "Saturday", "26 December", "Sunday 26 December 2026", "2026-02-30")) {
            check(DriveOrderConfirmation.arrivalDate(date) == null)
        }
        val order = DriveOrderConfirmation("shop.fixture.invalid", listOf("Kettle", "Filter"), "₹849", "Q21", "Bengaluru")
        check(!order.visibleFor(DriveMode.DRIVING, paymentActive = false))
        check(!order.visibleFor(DriveMode.YOU_ARE_DRIVING, paymentActive = true))
        check(order.visibleFor(DriveMode.STOPPED, paymentActive = false))
        check(order.details() == listOf("Order" to "Q21", "Site" to "shop.fixture.invalid", "Items" to "Kettle\nFilter",
            "Total" to "₹849", "Delivery" to "Bengaluru"))
    }

    private class TestScheduler : DriveScheduler {
        private var now = 0L
        private val jobs = mutableMapOf<Any, Pair<Long, () -> Unit>>()

        override fun nowMillis() = now

        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val key = Any()
            jobs[key] = now + delayMillis to action
            return AutoCloseable { jobs.remove(key) }
        }

        override fun dispatch(action: () -> Unit) = action()

        fun advanceTo(time: Long) {
            now = time
            jobs.filterValues { (due) -> due <= now }.keys.forEach { key -> jobs.remove(key)?.second?.invoke() }
        }
    }
}
