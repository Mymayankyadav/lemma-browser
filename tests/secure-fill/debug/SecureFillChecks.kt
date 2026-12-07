// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

import org.lemma.browser.agent.ApprovalRequest
import org.lemma.browser.agent.DriveApprovalMetadata
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.PreviewValueType
import org.lemma.browser.agent.RequestField
import org.lemma.browser.agent.SecureFillPermission
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalRequestCommitment
import org.lemma.browser.agent.driveLifecycleReason
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicLong

/** Debug-only checks let sample tests exercise core internals without exporting production API. */
object SecureFillChecks {
    private val fixtureCode = charArrayOf('5', '9', '3', '7')
    private val page = URI("https://general.fixture.invalid/login")
    private val origin = checkNotNull(Origin.parse("https://general.fixture.invalid"))
    private val field = ElementRef("123-456-789:1", "e2")
    private val defaults = RuleDefaults.bundled()
    private val signingKey = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private val wallTime = AtomicLong(1_800_000_000_000L)

    private class TestTime : Clock(), DriveScheduler {
        private data class Event(val whenDue: Long, val run: () -> Unit)
        private val startedAt = wallTime.getAndAdd(1_000)
        private var offset = 0L
        private var now = 0L
        private val events = mutableListOf<Event>()
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(startedAt + now + offset)
        override fun nowMillis(): Long = now
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val event = Event(now + delayMillis, action)
            events.add(event)
            return AutoCloseable { events.remove(event) }
        }
        fun advance(delay: Long) {
            val destination = now + delay
            while (true) {
                val event = events.filter { it.whenDue <= destination }.minByOrNull(Event::whenDue) ?: break
                now = event.whenDue
                events.remove(event)
                event.run()
            }
            now = destination
            wallTime.accumulateAndGet(millis() + 1_000, ::maxOf)
        }
        fun setWall(millis: Long) { offset = millis - startedAt - now }
    }

    private class Fixture(installHost: Boolean = true, passkeyEnabled: Boolean = true, wrapPolicy: Boolean = false) {
        val clock = TestTime()
        var arrival = clock.millis()
        var smsOrigin = origin
        var preset = Preset.STANDARD
        var session = "session"
        var allowGuard = true
        var passNetwork = true
        var current = true
        var available = true
        var preparation: CompletableFuture<PreparedBrowserStep?>? = null
        var failPreparation = false
        var onRuleEvaluation: () -> Unit = {}
        var classified: ActionClass? = ActionClass.SENSITIVE_INPUT
        var classificationCalls = 0
        var promptHasFocus = false
        var operationFinished = false
        var guardWasArmed = false
        var digitBudget = 0L
        var sendInput = true
        var refuseAfterFocus = false
        var edit: CompletableFuture<Boolean>? = null
        var retirement = CompletableFuture.completedFuture(true)
        var postCheck: CompletableFuture<Boolean>? = null
        var retirements = 0
        lateinit var input: SecureInput
        var awaitingSms: CompletableFuture<ReceivedCode?>? = null
        var awaitingPassword: CompletableFuture<Boolean>? = null
        var nativeDeliveries = 0
        var wrapperBlocked = false
        var detectionEnabled = false
        var promptOwnership: () -> Boolean = { false }
        val sheetChoice = CompletableFuture<FillChoice>()
        val signChoice = CompletableFuture<ByteArray?>()
        val sequence = mutableListOf<String>()
        val audit = mutableListOf<DriveAuditEvent>()
        lateinit var codeArray: CharArray
        lateinit var frame: ByteArray
        lateinit var sheet: FillSheetRequest
        val policyActions = mutableSetOf<ActionClass>()
        private val host = SecureFill(
            { asking, finished ->
                check(asking == origin)
                sequence += "source"
                finished.thenRun { operationFinished = true }
                awaitingSms ?: CompletableFuture.completedFuture(makeCode())
            },
            { target, allowed, finished ->
                check(allowed() && guardWasArmed && target.origin == origin && target.field == field &&
                    target.tabId == "t1" && target.virtualId == 42)
                sequence += "password"
                finished.thenRun { operationFinished = true }
                awaitingPassword ?: CompletableFuture.completedFuture(true)
            },
            { request, _ ->
                sheet = request
                sequence += "sheet"
                sheetChoice
            },
            { bytes, _ ->
                frame = bytes
                sequence += "sign"
                signChoice
            },
            { owner, phone, bytes, signature ->
                check(owner == "owner" && phone == "phone")
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(signingKey.public)
                    update(bytes)
                    verify(signature)
                }
            },
            clock,
            { promptHasFocus },
        )
        private val browser = object : DriveBrowser {
            override fun enableSecureFill() { detectionEnabled = true }
            override fun observeSecurePromptFocus(ownsFocus: () -> Boolean) { promptOwnership = ownsFocus }
            override fun isAvailable(): Boolean = available
            override fun tabs() = emptyList<org.lemma.browser.agent.DriveTab>()
            override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> {
                check(step is DriveStep.SecureFill)
                check(!failPreparation) { "Fixture could not prepare the editor" }
                preparation?.let { return it }
                val type = if (step.secret == FillKind.PASSWORD) "password" else "text"
                val target = StepTarget(field, "textbox", "Sensitive field", type, true, null, null, emptyList(), true,
                    TargetRect(0f, 0f, 20f, 20f))
                return CompletableFuture.completedFuture(object : PreparedSecureFill {
                    override val context = StepContext(step, "t1", page, target = target)
                    override val targetBinding = "live-document/7"
                    override val boxes = 4
                    override fun isCurrent() = CompletableFuture.completedFuture(current)
                    override fun typeCode(digits: CodeDigits, input: SecureInput): CompletionStage<Boolean> {
                        this@Fixture.input = input
                        if (focusRefused(input)) return CompletableFuture.completedFuture(false)
                        digitBudget = input.remainingMillis()
                        check(digitBudget > 0 && guardWasArmed)
                        check(digits.size == fixtureCode.size && fixtureCode.indices.all { index ->
                            digits.digitAt(index) == fixtureCode[index].digitToInt()
                        })
                        sequence += "type"
                        return editResult(input)
                    }
                    override fun fillPassword(
                        requestDataset: (Int, () -> Boolean) -> CompletionStage<Boolean>,
                        input: SecureInput,
                        finished: CompletionStage<Unit>,
                    ): CompletionStage<Boolean> {
                        this@Fixture.input = input
                        if (focusRefused(input)) return CompletableFuture.completedFuture(false)
                        return requestDataset(42) { input.remainingMillis() > 0 }.thenCompose { requested ->
                            if (requested) editResult(input) else CompletableFuture.completedFuture(false)
                        }
                    }

                    override fun revokeInput(): CompletionStage<Boolean> {
                        retirements++
                        return retirement
                    }
                })
            }
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> =
                error("Secure fill must never use ordinary typing")
            override fun cancelInput() { sequence += "cancel" }
        }
        private val policy = DriveRulePolicy(RuleEngine(defaults, passkeyEnabled = passkeyEnabled), { at, action ->
            onRuleEvaluation()
            policyActions += action
            DriveRuleInputs(RuleRequest("owner", "phone", session, defaults.revision, at, action, preset),
                approvedInSetup = action == ActionClass.READ)
        }) { classificationCalls++; classified }
        private val configured = if (installHost) policy.withSecureFill(host) else policy
        private val decorated = if (!wrapPolicy) configured else DrivePolicy { context ->
            val decision = configured.evaluate(context)
            if (wrapperBlocked || decision is StepPermission.YourTurn && decision.prompt == "Complete the payment yourself") {
                StepPermission.Block
            } else decision
        }
        val runner = StepRunner(browser, decorated, {
            check(it.step.action == "secure_fill")
            guardWasArmed = allowGuard
            sequence += "guard"
            CompletableFuture.completedFuture(if (!allowGuard) null else object : GuardLease {
                override fun finish(): CompletionStage<Boolean> {
                    sequence += "post"
                    return postCheck ?: CompletableFuture.completedFuture(passNetwork)
                }
                override fun cancel() { guardWasArmed = false }
            })
        }, {
            sequence += "audit"
            audit += it
        }, clock)

        init { check(runner.giveBack()) }

        private fun focusRefused(input: SecureInput): Boolean {
            if (!refuseAfterFocus) return false
            check(input.beginPageEffect() && guardWasArmed)
            sequence += "focus-request"
            return true
        }

        private fun editResult(input: SecureInput): CompletableFuture<Boolean> {
            if (sendInput) {
                check(input.beginDelivery() > 0)
                nativeDeliveries++
            }
            return edit ?: CompletableFuture.completedFuture(sendInput)
        }

        fun makeCode(): ReceivedCode {
            codeArray = fixtureCode.copyOf()
            return ReceivedCode(smsOrigin, "FIXTURE-SMS", arrival, codeArray)
        }
        fun run(kind: FillKind = FillKind.CODE): CompletableFuture<List<StepResult>> =
            runner.run(listOf(DriveStep.SecureFill(field, kind)))
        fun canRead() = runner.canRead(StepContext(DriveStep.ReadMap, "t1", page))
        fun approve() {
            sheetChoice.complete(FillChoice.APPROVE)
            signChoice.complete(sign())
        }
        fun sign(bytes: ByteArray = frame): ByteArray = Signature.getInstance("SHA256withECDSA").run {
            initSign(signingKey.private)
            update(bytes)
            sign()
        }
    }

    private fun outcome(result: CompletableFuture<List<StepResult>>, expected: StepOutcome) {
        check(result.isDone)
        val step = result.join().single()
        check(step.action == "secure_fill" && step.outcome == expected) { step.outcome }
    }

    fun codeChecks() {
        val fixture = Fixture()
        val job = fixture.run()
        check(fixture.sequence == listOf("source", "sheet") && !job.isDone)
        check(fixture.sheet == FillSheetRequest(origin, FillKind.CODE, "FIXTURE-SMS", fixture.arrival + 600_000, "••••"))
        fixture.approve()
        outcome(job, StepOutcome.FILLED)
        check(fixture.sequence == listOf("source", "sheet", "sign", "guard", "type", "post", "audit"))
        check(fixture.policyActions == setOf(ActionClass.SECRET_FILL_CODE) && fixture.digitBudget == 60_000L)
        val frame = fixture.frame.toString(Charsets.UTF_8)
        for (part in listOf(origin.value, "FIXTURE-SMS", fixture.arrival.toString(), field.ref, field.snapshotId,
            "live-document/7", "\"session\":\"session\"", "\"step\":", "\"kind\":\"code\"")) check(part in frame)
        check("5937" !in frame)
        check(fixture.audit.single().secureFillEvidence?.stepSummaryDigest?.length == 64)
        check(fixture.operationFinished && fixture.codeArray.all { it == '\u0000' })

        outcome(fixture.run(), StepOutcome.YOUR_TURN)
        check(fixture.sequence.count { it == "type" } == 1 && fixture.sequence.count { it == "sheet" } == 1)
        check(fixture.codeArray.all { it == '\u0000' })
        val newSeat = Fixture().apply { arrival = fixture.arrival }
        outcome(newSeat.run(), StepOutcome.YOUR_TURN)
        check("sheet" !in newSeat.sequence && newSeat.codeArray.all { it == '\u0000' })

        val later = Fixture().apply {
            clock.advance(600_000)
            arrival = clock.millis()
        }
        val afterExpiry = later.run()
        later.approve()
        outcome(afterExpiry, StepOutcome.FILLED)
        val rollback = Fixture().apply {
            arrival = fixture.arrival
            clock.setWall(arrival + 1_000)
        }
        outcome(rollback.run(), StepOutcome.EXPIRED)
        check("sheet" !in rollback.sequence && rollback.codeArray.all { it == '\u0000' })
    }

    fun passwordChecks() {
        val fixture = Fixture()
        val job = fixture.run(FillKind.PASSWORD)
        check(fixture.sequence == listOf("sheet"))
        check(fixture.sheet == FillSheetRequest(origin, FillKind.PASSWORD, null, null, null))
        fixture.approve()
        outcome(job, StepOutcome.FILLED)
        check(fixture.policyActions == setOf(ActionClass.SECRET_FILL_PASSWORD))
        check(fixture.sequence == listOf("sheet", "sign", "guard", "password", "post", "audit"))
    }

    fun rejectionChecks() {
        for (fixture in listOf(Fixture(installHost = false), Fixture(passkeyEnabled = false),
            Fixture().apply { preset = Preset.READ_ONLY }, Fixture().apply { smsOrigin = checkNotNull(Origin.parse("https://other.fixture.invalid")) })
        ) {
            outcome(fixture.run(), StepOutcome.YOUR_TURN)
            check("sheet" !in fixture.sequence && "guard" !in fixture.sequence)
        }
        val moved = Fixture()
        val original = moved.run()
        moved.sheetChoice.complete(FillChoice.APPROVE)
        moved.current = false
        moved.signChoice.complete(moved.sign())
        outcome(original, StepOutcome.YOUR_TURN)
        check("type" !in moved.sequence)

        val revoked = Fixture()
        val revokedJob = revoked.run()
        revoked.sheetChoice.complete(FillChoice.APPROVE)
        revoked.session = "replaced"
        revoked.signChoice.complete(revoked.sign())
        outcome(revokedJob, StepOutcome.DECLINED)
        check("type" !in revoked.sequence && "guard" !in revoked.sequence)

        val tampered = Fixture()
        val tamperedJob = tampered.run()
        tampered.sheetChoice.complete(FillChoice.APPROVE)
        tampered.signChoice.complete(tampered.sign(tampered.frame + byteArrayOf(32)))
        outcome(tamperedJob, StepOutcome.DECLINED)
        check("guard" !in tampered.sequence)

        val declined = Fixture()
        val declinedJob = declined.run()
        declined.sheetChoice.complete(FillChoice.DECLINE)
        outcome(declinedJob, StepOutcome.DECLINED)
        check("sign" !in declined.sequence)
    }

    fun fixedClassificationChecks() {
        for (kind in FillKind.entries) {
            for (classified in listOf(ActionClass.PAYMENT, ActionClass.ORDER, ActionClass.SEND, ActionClass.UPLOAD)) {
                val refused = Fixture().apply { this.classified = classified }
                outcome(refused.run(kind), StepOutcome.YOUR_TURN)
                check(refused.classificationCalls > 0 && refused.nativeDeliveries == 0)
                check("source" !in refused.sequence && "sheet" !in refused.sequence && "guard" !in refused.sequence)
            }
            val changed = Fixture()
            val job = changed.run(kind)
            changed.sheetChoice.complete(FillChoice.APPROVE)
            changed.classified = ActionClass.PAYMENT
            changed.signChoice.complete(changed.sign())
            outcome(job, StepOutcome.DECLINED)
            check(changed.nativeDeliveries == 0 && "guard" !in changed.sequence)
        }
    }

    fun decoratedPolicyChecks() {
        for (kind in FillKind.entries) {
            val wrapped = Fixture(wrapPolicy = true)
            check(!wrapped.detectionEnabled)
            check(wrapped.canRead() && wrapped.detectionEnabled)
            val filled = wrapped.run(kind)
            wrapped.approve()
            outcome(filled, StepOutcome.FILLED)
            check(wrapped.nativeDeliveries == 1)
        }
        for (refused in listOf(Fixture(installHost = false, wrapPolicy = true),
            Fixture(wrapPolicy = true).apply { wrapperBlocked = true })) {
            refused.canRead()
            check(!refused.detectionEnabled)
            outcome(refused.run(), StepOutcome.YOUR_TURN)
            check(refused.nativeDeliveries == 0 && "sheet" !in refused.sequence)
        }
        val changed = Fixture(wrapPolicy = true)
        check(changed.canRead())
        val pending = changed.run()
        changed.sheetChoice.complete(FillChoice.APPROVE)
        changed.wrapperBlocked = true
        changed.signChoice.complete(changed.sign())
        outcome(pending, StepOutcome.DECLINED)
        check(changed.nativeDeliveries == 0)
    }

    fun passkeyPolicyCompositionChecks() {
        val request = ApprovalRequest("POST", page.resolve("/order"),
            listOf(RequestField("quantity", "1", PreviewValueType.JSON_NUMBER)))
        val details = ApprovalDetails.Order(listOf("1 × Fixture book"), "INR 40.00", "UPI", "Pickup")
        val button = StepTarget(field, "button", "Order", "button", false, null, null, emptyList(),
            true, TargetRect(0f, 0f, 20f, 20f), displaySourceOrigin = origin.value)
        val order = StepContext(DriveStep.Click(field), "t1", page, target = button, approvalStepId = "step-1",
            approvalRequestBinder = ApprovalRequestCommitment.Binder())
        val read = StepContext(DriveStep.ReadMap, "t1", page)
        val fill = StepContext(DriveStep.SecureFill(field, FillKind.CODE), "t1", page,
            target = button.copy(role = "textbox", name = "OTP", type = "text", sensitive = true))
        val engine = RuleEngine(defaults, passkeyEnabled = true)
        val inputs = { source: Origin, action: ActionClass ->
            DriveRuleInputs(RuleRequest("owner", "phone", "session", defaults.revision, source, action, Preset.STANDARD),
                approvedInSetup = true)
        }
        val metadata = { _: StepContext -> DriveApprovalMetadata(details, request) }
        val classify = { target: StepTarget -> if (target.sensitive) ActionClass.SENSITIVE_INPUT else ActionClass.ORDER }
        val host = SecureFill(
            { _, _ -> error("Policy evaluation must not read SMS") },
            { _, _, _ -> error("Policy evaluation must not open Autofill") },
            { _, _ -> error("Policy evaluation must not show a sheet") },
            { _, _ -> error("Policy evaluation must not sign") },
            { _, _, _, _ -> error("Policy evaluation must not verify a signature") },
        )

        val enabled = DriveRulePolicy(engine, inputs, approvalMetadata = metadata,
            passkeyEnabled = true, classifyTarget = classify)
        val baseline = enabled.evaluate(order) as StepPermission.Passkey
        val composed = enabled.withSecureFill(host)
        val after = composed.evaluate(order) as StepPermission.Passkey
        check(after.summary.digest == baseline.summary.digest && after.requirement == baseline.requirement &&
            after.expectedWrite == baseline.expectedWrite)

        val defaultOff = DriveRulePolicy(engine, inputs, approvalMetadata = metadata, classifyTarget = classify)
        val manual = defaultOff.evaluate(order) as StepPermission.YourTurn
        check(defaultOff.withSecureFill(host).evaluate(order) == manual)

        check(enabled.evaluate(read) == StepPermission.Allow && enabled.evaluate(fill) == StepPermission.Block)
        val readPermission = composed.evaluate(read) as SecureFillPermission
        val fillPermission = composed.evaluate(fill) as SecureFillPermission
        check(readPermission.policy === composed && readPermission.readPermission == StepPermission.Allow)
        check(fillPermission.policy === composed && fillPermission.readPermission == null)
        check(composed.secureRule(fill, "fixture code review".encodeToByteArray())?.requirement?.action ==
            ActionClass.SECRET_FILL_CODE)
    }

    fun paymentFocusRevocationChecks() {
        for (installHost in listOf(false, true)) {
            val idle = Fixture(installHost = installHost).apply { promptHasFocus = true }
            for (reason in listOf(PauseReason.WINDOW_FOCUS, PauseReason.ACTIVITY_STOP)) {
                var armedPaymentTap = true
                val delivered = driveLifecycleReason(reason, idle.promptOwnership())
                // This is the unchanged seat callback, before StepRunner sees the event.
                if (delivered in setOf(PauseReason.LEFT, PauseReason.LOCKED, PauseReason.PICTURE_IN_PICTURE)) {
                    armedPaymentTap = false
                }
                check(!armedPaymentTap && delivered == PauseReason.LEFT)
            }
        }
        val prompting = Fixture().apply { awaitingSms = CompletableFuture(); promptHasFocus = true }
        val pending = prompting.run()
        check(driveLifecycleReason(PauseReason.ACTIVITY_STOP, prompting.promptOwnership()) == PauseReason.ACTIVITY_STOP)
        prompting.runner.pause(driveLifecycleReason(PauseReason.LOCKED, prompting.promptOwnership()))
        outcome(pending, StepOutcome.YOUR_TURN)
    }

    fun passwordAuthenticationChecks() {
        fun waiting() = Fixture().apply { awaitingPassword = CompletableFuture() }
        val covered = waiting()
        val job = covered.run(FillKind.PASSWORD)
        covered.approve()
        covered.available = false
        covered.promptHasFocus = true
        covered.runner.pause(PauseReason.WINDOW_FOCUS)
        covered.runner.pause(PauseReason.ACTIVITY_STOP)
        covered.clock.advance(250)
        check(!job.isDone && !covered.operationFinished && covered.nativeDeliveries == 0)
        covered.available = true
        covered.promptHasFocus = false
        covered.awaitingPassword!!.complete(true)
        outcome(job, StepOutcome.FILLED)
        check(covered.nativeDeliveries == 1 && covered.sequence.indexOf("post") < covered.sequence.indexOf("audit"))

        val unverified = waiting()
        val lost = unverified.run(FillKind.PASSWORD)
        unverified.approve()
        unverified.available = false
        unverified.runner.pause(PauseReason.ACTIVITY_STOP)
        outcome(lost, StepOutcome.YOUR_TURN)
        check(unverified.runner.state.pauseReason == PauseReason.LEFT && unverified.operationFinished)
        unverified.awaitingPassword!!.complete(true)
        check(unverified.nativeDeliveries == 0)

        for (reason in listOf(PauseReason.LEFT, PauseReason.LOCKED, PauseReason.PICTURE_IN_PICTURE, PauseReason.TAKE_OVER)) {
            val cancelled = waiting()
            val cancelledJob = cancelled.run(FillKind.PASSWORD)
            cancelled.approve()
            cancelled.promptHasFocus = true
            cancelled.available = false
            cancelled.runner.pause(reason)
            outcome(cancelledJob, StepOutcome.YOUR_TURN)
            cancelled.awaitingPassword!!.complete(true)
            check(cancelled.nativeDeliveries == 0 && cancelled.operationFinished)
        }

        val expired = waiting()
        val late = expired.run(FillKind.PASSWORD)
        expired.approve()
        expired.available = false
        expired.promptHasFocus = true
        expired.runner.pause(PauseReason.ACTIVITY_STOP)
        expired.clock.advance(60_000)
        outcome(late, StepOutcome.EXPIRED)
        expired.awaitingPassword!!.complete(true)
        check(expired.nativeDeliveries == 0 && expired.operationFinished)
    }

    fun deadlinesAndGuardChecks() {
        val stale = Fixture()
        stale.arrival -= 600_000
        outcome(stale.run(), StepOutcome.EXPIRED)
        check("sheet" !in stale.sequence && stale.codeArray.all { it == '\u0000' })

        val nearlyStale = Fixture().apply { arrival -= 599_750 }
        val nearlyStaleJob = nearlyStale.run()
        nearlyStale.approve()
        outcome(nearlyStaleJob, StepOutcome.FILLED)
        check(nearlyStale.digitBudget == 250L)

        val expiresDuringPrompt = Fixture()
        expiresDuringPrompt.arrival -= 599_999
        val expiryJob = expiresDuringPrompt.run()
        expiresDuringPrompt.clock.advance(1)
        outcome(expiryJob, StepOutcome.EXPIRED)
        check(expiresDuringPrompt.codeArray.all { it == '\u0000' })

        val late = Fixture()
        val lateJob = late.run()
        late.sheetChoice.complete(FillChoice.APPROVE)
        late.clock.advance(60_000)
        late.signChoice.complete(late.sign())
        outcome(lateJob, StepOutcome.EXPIRED)
        check("type" !in late.sequence)

        val stopped = Fixture().apply { awaitingSms = CompletableFuture() }
        val stoppedJob = stopped.run()
        stopped.runner.pause(PauseReason.LOCKED)
        stopped.awaitingSms!!.complete(stopped.makeCode())
        outcome(stoppedJob, StepOutcome.YOUR_TURN)
        check(stopped.codeArray.all { it == '\u0000' } && "sheet" !in stopped.sequence)

        val blocked = Fixture().apply { allowGuard = false }
        val blockedJob = blocked.run()
        blocked.approve()
        outcome(blockedJob, StepOutcome.YOUR_TURN)
        check("type" !in blocked.sequence)

        val network = Fixture().apply { passNetwork = false }
        val networkJob = network.run()
        network.approve()
        outcome(networkJob, StepOutcome.YOUR_TURN)
        check(network.sequence.containsAll(listOf("type", "post", "audit")))
        check(network.audit.single().outcome == StepOutcome.FAILED && network.runner.state.mode == DriveMode.STOPPED)
    }

    fun navigationChecks() {
        val boundary = FillExposureBoundary()
        check(boundary.permits("t1", 4) && boundary.permits("t2", 8))
        check(boundary.protect("t1", 4))
        check(boundary.permits("t1", 4))
        check(!boundary.permits("t1", 5) && !boundary.permits("t2", 4))
        check(!boundary.protect("t1", 5) && !boundary.permits("t1", 5))
        check(FillExposureBoundary().permits("t1", 5))
    }

    fun preparationHandoffChecks() {
        val missing = Fixture().apply { preparation = CompletableFuture.completedFuture(null) }
        val failed = Fixture().apply { failPreparation = true }
        val unavailable = Fixture().apply {
            preparation = CompletableFuture<PreparedBrowserStep?>().apply {
                completeExceptionally(IllegalStateException("Fixture port disconnected"))
            }
        }
        val slow = Fixture().apply { preparation = CompletableFuture() }
        val unbound = Fixture().apply { preparation = CompletableFuture() }
        for (fixture in listOf(missing, failed, unavailable, slow, unbound)) {
            val job = fixture.run()
            when (fixture) {
                slow -> {
                    check(!job.isDone)
                    fixture.clock.advance(15_000)
                    fixture.preparation!!.complete(null)
                }
                unbound -> {
                    fixture.available = false
                    fixture.preparation!!.complete(null)
                }
            }
            outcome(job, StepOutcome.YOUR_TURN)
            check(fixture.runner.state.mode == DriveMode.YOUR_TURN && fixture.runner.state.handOff != null)
            check(fixture.audit.size == 1 && "sheet" !in fixture.sequence && "guard" !in fixture.sequence)
        }
    }

    fun interruptedDeliveryChecks() {
        for (kind in FillKind.entries) {
            val partial = Fixture().apply {
                edit = CompletableFuture()
                retirement = CompletableFuture()
                postCheck = CompletableFuture()
            }
            val job = partial.run(kind)
            partial.approve()
            if (kind == FillKind.CODE) partial.edit!!.complete(false)
            else partial.edit!!.completeExceptionally(IllegalStateException("Fixture lost the dataset reply"))
            check(partial.retirements == 1 && partial.guardWasArmed && !job.isDone && "post" !in partial.sequence)
            partial.retirement.complete(true)
            check(partial.sequence.count { it == "post" } == 1 && !job.isDone && partial.audit.isEmpty())
            partial.postCheck!!.complete(true)
            outcome(job, StepOutcome.YOUR_TURN)
            check(partial.audit.size == 1 && partial.sequence.indexOf("post") < partial.sequence.indexOf("audit"))
        }

        val expired = Fixture().apply {
            arrival -= 599_500
            edit = CompletableFuture()
            retirement = CompletableFuture()
            postCheck = CompletableFuture()
        }
        val expiryJob = expired.run()
        expired.approve()
        expired.clock.advance(500)
        check(expired.operationFinished && expired.codeArray.all { it == '\u0000' })
        check(expired.input.beginDelivery() == 0L && expired.guardWasArmed && !expiryJob.isDone)
        expired.edit!!.complete(true)
        expired.clock.advance(5_000)
        check("post" !in expired.sequence && expired.audit.isEmpty())
        expired.retirement.complete(true)
        check(expired.sequence.count { it == "post" } == 1 && !expiryJob.isDone)
        expired.postCheck!!.complete(true)
        outcome(expiryJob, StepOutcome.EXPIRED)

        val stopped = Fixture().apply {
            edit = CompletableFuture()
            retirement = CompletableFuture()
            postCheck = CompletableFuture()
        }
        val stoppedJob = stopped.run()
        stopped.approve()
        stopped.runner.stop()
        check(stopped.runner.state.mode == DriveMode.STOPPED && stopped.input.remainingMillis() == 0L)
        check(stopped.operationFinished && stopped.audit.isEmpty() && stopped.guardWasArmed && !stoppedJob.isDone)
        stopped.retirement.complete(true)
        stopped.edit!!.completeExceptionally(IllegalStateException("Fixture lost the edit reply"))
        check(stopped.sequence.count { it == "post" } == 1 && stopped.audit.isEmpty())
        stopped.postCheck!!.complete(false)
        outcome(stoppedJob, StepOutcome.YOUR_TURN)
        check(stopped.runner.state.mode == DriveMode.STOPPED && stopped.audit.single().outcome == StepOutcome.FAILED)

        val stoppedDuringCheck = Fixture().apply { postCheck = CompletableFuture() }
        val checkedJob = stoppedDuringCheck.run()
        stoppedDuringCheck.approve()
        check(stoppedDuringCheck.sequence.count { it == "post" } == 1 && stoppedDuringCheck.audit.isEmpty())
        stoppedDuringCheck.runner.stop()
        check(!checkedJob.isDone && stoppedDuringCheck.guardWasArmed)
        stoppedDuringCheck.postCheck!!.complete(true)
        outcome(checkedJob, StepOutcome.YOUR_TURN)
        check(stoppedDuringCheck.runner.state.mode == DriveMode.STOPPED && stoppedDuringCheck.audit.size == 1)

        val unsent = Fixture().apply { sendInput = false }
        val unsentJob = unsent.run()
        unsent.approve()
        outcome(unsentJob, StepOutcome.YOUR_TURN)
        check("post" !in unsent.sequence && !unsent.guardWasArmed)

        val reentrant = Fixture().apply {
            sendInput = false
            edit = CompletableFuture()
        }
        val interruptedJob = reentrant.run()
        reentrant.approve()
        reentrant.onRuleEvaluation = reentrant.runner::stop
        check(reentrant.input.beginDelivery() == 0L)
        outcome(interruptedJob, StepOutcome.YOUR_TURN)
        check(reentrant.retirements == 1 && "post" !in reentrant.sequence && reentrant.audit.size == 1)
    }

    fun refusedFocusChecks() {
        for (kind in FillKind.entries) {
            val fixture = Fixture().apply {
                refuseAfterFocus = true
                retirement = CompletableFuture()
                postCheck = CompletableFuture()
            }
            val job = fixture.run(kind)
            fixture.approve()
            check(fixture.sequence.takeLast(2) == listOf("guard", "focus-request"))
            check(fixture.nativeDeliveries == 0 && fixture.retirements == 1 && !fixture.input.beginPageEffect())
            check(fixture.guardWasArmed && fixture.audit.isEmpty() && !job.isDone)
            fixture.retirement.complete(true)
            check(fixture.sequence.last() == "post" && fixture.audit.isEmpty() && !job.isDone)
            fixture.postCheck!!.complete(true)
            outcome(job, StepOutcome.YOUR_TURN)
            check(fixture.sequence.takeLast(3) == listOf("post", "cancel", "audit"))
        }
    }

    fun expiredDeliveryWithFailedGuardChecks() {
        for (exceptional in listOf(false, true)) {
            val fixture = Fixture().apply {
                arrival -= 599_500
                edit = CompletableFuture()
                postCheck = CompletableFuture()
            }
            val job = fixture.runner.run(List(2) { DriveStep.SecureFill(field, FillKind.CODE) })
            val stateAtResult = job.thenApply { fixture.runner.state.mode }
            fixture.approve()
            check(fixture.nativeDeliveries == 1 && fixture.guardWasArmed)
            fixture.clock.advance(500)
            check(fixture.operationFinished && fixture.sequence.last() == "post" && !job.isDone)
            check(fixture.audit.isEmpty() && fixture.codeArray.all { it == '\u0000' })
            if (exceptional) fixture.postCheck!!.completeExceptionally(IllegalStateException("Fixture lost the guard check"))
            else fixture.postCheck!!.complete(false)
            outcome(job, StepOutcome.YOUR_TURN)
            check(fixture.audit.single().outcome == StepOutcome.FAILED && stateAtResult.join() == DriveMode.STOPPED)
            check(!fixture.guardWasArmed && !fixture.canRead() && !fixture.runner.giveBack())
            outcome(fixture.run(), StepOutcome.YOUR_TURN)
            check(fixture.nativeDeliveries == 1 && fixture.sequence.count { it == "guard" } == 1)
        }
    }

    fun reconnectedDeliveryChecks() {
        for (stopped in listOf(false, true)) {
            val fixture = Fixture().apply {
                arrival -= 599_500
                edit = CompletableFuture()
                retirement = CompletableFuture()
                postCheck = CompletableFuture()
            }
            val job = fixture.run()
            fixture.approve()
            if (stopped) fixture.runner.stop()
            fixture.clock.advance(10_000)
            check(fixture.operationFinished && fixture.retirements == 1 && fixture.input.beginDelivery() == 0L)
            check(fixture.guardWasArmed && fixture.audit.isEmpty() && !job.isDone && "post" !in fixture.sequence)
            fixture.retirement.complete(true)
            check(fixture.sequence.count { it == "post" } == 1 && fixture.audit.isEmpty() && !job.isDone)
            fixture.postCheck!!.complete(true)
            outcome(job, if (stopped) StepOutcome.YOUR_TURN else StepOutcome.EXPIRED)
            check(!fixture.guardWasArmed && fixture.audit.size == 1)
        }
    }

    fun lifecycleChecks() {
        val departed = Fixture().apply { awaitingSms = CompletableFuture() }
        val departedJob = departed.run()
        departed.runner.pause(PauseReason.WINDOW_FOCUS)
        departed.awaitingSms!!.complete(departed.makeCode())
        outcome(departedJob, StepOutcome.YOUR_TURN)
        check(departed.runner.state.mode == DriveMode.YOU_ARE_DRIVING)
        check(departed.runner.state.pauseReason == PauseReason.LEFT)
        check(departed.codeArray.all { it == '\u0000' } && "sheet" !in departed.sequence)

        val prompted = Fixture().apply { awaitingSms = CompletableFuture() }
        val promptedJob = prompted.run()
        prompted.available = false
        prompted.promptHasFocus = true
        prompted.runner.pause(PauseReason.WINDOW_FOCUS)
        check(!promptedJob.isDone && "sheet" !in prompted.sequence)
        prompted.awaitingSms!!.complete(prompted.makeCode())
        check(!promptedJob.isDone && "sheet" !in prompted.sequence)
        prompted.available = true
        prompted.promptHasFocus = false
        prompted.clock.advance(25)
        prompted.approve()
        outcome(promptedJob, StepOutcome.FILLED)

        val stopped = Fixture().apply { promptHasFocus = true }
        val stoppedJob = stopped.run()
        stopped.runner.pause(PauseReason.LEFT)
        outcome(stoppedJob, StepOutcome.YOUR_TURN)
        check(stopped.runner.state.mode == DriveMode.YOU_ARE_DRIVING && stopped.codeArray.all { it == '\u0000' })
    }

    fun finalCodeReceiptChecks() {
        val source = Any()
        val other = Any()
        val final = SecureCodeReceipt(source, finalDigit = true)
        check(final.acknowledges(source, source, true, true))
        check(!final.acknowledges(other, source, true, true))
        check(!final.acknowledges(source, other, true, true))
        check(!final.acknowledges(null, source, true, true))
        check(!final.acknowledges(source, source, false, true))
        check(!final.acknowledges(source, source, true, "true"))
        check(!SecureCodeReceipt(source, finalDigit = false).acknowledges(source, source, true, true))
    }

    fun rendererNavigationChecks() {
        val tracker = SecureRendererTracker()
        val oldProcess = "a1111111-b222-4333-a444-b55555555555"
        val newProcess = "c1111111-b222-4333-a444-b55555555555"
        var oldSettled = false
        var newSettled = false
        checkNotNull(tracker.watch(oldProcess) { oldSettled = true })
        // A replacement document has its own delivery; no public-port pointer is used.
        checkNotNull(tracker.watch(newProcess) { newSettled = true })
        tracker.onExit(newProcess)
        check(newSettled)
        check(!oldSettled)
        tracker.onExit(oldProcess)
        check(oldSettled)
        check(tracker.watch(oldProcess) { error("A dead process was reused") } == null)
    }

    fun rendererAdmissionChecks() {
        val tracker = SecureRendererTracker()
        val token = "d1111111-b222-4333-a444-b55555555555"
        tracker.onExit(token)
        check(tracker.watch(token) { error("Late admission after process death") } == null)
        check(tracker.watch("unbound") { error("Invalid renderer token") } == null)
    }

    fun rendererSettlementChecks() {
        val tracker = SecureRendererTracker()
        val token = "e1111111-b222-4333-a444-b55555555555"
        var completed = 0
        checkNotNull(tracker.watch(token) { error("Already settled edit") }).close()
        checkNotNull(tracker.watch(token) { completed++ })
        checkNotNull(tracker.watch(token) { completed++ })
        tracker.onExit("f1111111-b222-4333-a444-b55555555555")
        check(completed == 0)
        tracker.onExit(token)
        tracker.onExit(token)
        check(completed == 2)
    }

    fun rendererDeathChecks() {
        val tracker = SecureRendererTracker()
        val token = "a2222222-b222-4333-a444-b55555555555"
        val tasks = ArrayDeque<() -> Unit>()
        var gone = false
        var settled = false
        var probes = 0
        val deaths = SecureRendererDeaths(tracker, { pid ->
            check(pid == 941)
            probes++
            gone
        }, tasks::addLast)
        checkNotNull(tracker.watch(token) { settled = true })
        deaths.onShutdown(token, 941)
        check(!settled)
        check(tracker.watch(token) { error("IPC-retiring renderer accepted a new edit") } == null)
        tasks.removeFirst().invoke()
        check(!settled)
        check(probes == 2)
        gone = true
        tasks.removeFirst().invoke()
        check(settled)
        check(tasks.isEmpty())
    }

    fun rendererReceiptProbeChecks() {
        val tracker = SecureRendererTracker()
        val token = "b2222222-b222-4333-a444-b55555555555"
        val tasks = ArrayDeque<() -> Unit>()
        var probes = 0
        val watch = checkNotNull(tracker.watch(token) { error("Shutdown alone retired an edit") })
        val deaths = SecureRendererDeaths(tracker, { probes++; false }, tasks::addLast)
        deaths.onShutdown(token, 942)
        watch.close()
        tasks.removeFirst().invoke()
        check(probes == 1)
        check(tasks.isEmpty())
        check(tracker.watch(token) { error("Retired capability was reused") } == null)
    }
}
