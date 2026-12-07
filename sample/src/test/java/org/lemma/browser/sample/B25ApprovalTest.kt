// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.approval.*
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.CompletableFuture

class B25ApprovalTest {
    private val defaults = RuleDefaults.bundled()
    private val engine = RuleEngine(defaults, passkeyEnabled = true)

    @Test fun canonicalOrderAndCodeVectorsVerifyWithTheEnrolledKey() {
        val vectorTime = 1796490000123L
        val order = ApprovalDetails.Order(listOf("2 × Travel mug", "Notebook \"A6\""), "₹1,234.50", "UPI", "Home")
        val code = ApprovalDetails.Code("VM-FIXTURE", 1796490000000)
        val vectorOrigin = "https://checkout.fixture.invalid"
        val vectors = mapOf(
            "order" to ApprovalFrame(summary(order, origin = vectorOrigin), "00112233445566778899aabbccddeeff", vectorTime),
            "code" to ApprovalFrame(summary(code, origin = vectorOrigin), "ffeeddccbbaa99887766554433221100", vectorTime),
        )
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(base64("public-key.der.base64")))
        for ((name, frame) in vectors) {
            assertArrayEquals(resource("$name.json"), frame.bytes())
            assertEquals(vectorTime + 60_000L, frame.expiresAtMs)
            assertTrue(P256ApprovalVerifier.verify(frame, ApprovalSignature(base64("$name.sig.base64")), key))
        }
    }

    @Test fun b22PolicyMustBindTheSameActionOriginAndSummaryAtTheSheet() {
        val step = order("₹320.00")
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val authority = authority(clock, signer)
        val eligible = policy(step)
        assertEquals(Decision.PASSKEY, eligible.decision)
        assertEquals(step.digest, eligible.passkey?.stepSummaryDigest)
        assertNotNull(PasskeyPrompt.open(step, eligible.passkey, authority, clock))

        val mismatchedRules = listOf(
            policy(step, action = ActionClass.SEND),
            policy(step, origin = checkNotNull(Origin.parse("https://transaction.fixture.invalid"))),
            policy(order("₹321.00")),
        )
        for (mismatch in mismatchedRules) {
            assertEquals(Decision.PASSKEY, mismatch.decision)
            assertNull(PasskeyPrompt.open(step, mismatch.passkey, authority, clock))
        }
        val disabled = RuleEngine(defaults).evaluateStep(request(step), step.bytes())
        assertEquals(Decision.BLOCKED, disabled.decision)
        assertNull(PasskeyPrompt.open(step, disabled.passkey, authority, clock))
        assertTrue(signer.frames.isEmpty())
    }

    @Test fun policyRevokedDuringVerificationStopsASignedStep() {
        val step = order("₹320.00")
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        var preset = Preset.STANDARD
        val authority = ApprovalAuthority(signer, { signer.publicKey }, { frame, signature, key ->
            preset = Preset.READ_ONLY
            P256ApprovalVerifier.verify(frame, signature, key)
        }, clock, clock::nowMillis)
        val prompt = openPrompt(step, authority, clock)
        clock.advance(400)
        assertTrue(prompt.choose(PasskeyChoice.APPROVE))
        val signed = prompt.result.toCompletableFuture().join() as PasskeyReply.Signed
        assertFalse(authority.verifyAndConsume(signed.approval, step) {
            engine.evaluateStep(request(step).copy(preset = preset), step.bytes()).passkey
        })
        assertFalse(authority.verifyWithCurrentPolicy(signed.approval, step))
    }

    @Test fun totalRecipientAndElementTamperingCannotAuthorizeAnEffect() {
        val originalOrder = order("₹120.00")
        val originalSend = send("to@fixture.invalid")
        val mutations = listOf(
            originalOrder to order("₹1,200.00"),
            originalSend to send("other@fixture.invalid"),
            originalOrder to summary(originalOrder.details, ref = "e18"),
            originalOrder to summary(originalOrder.details, request = bind("total=1200")),
        )
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val authority = authority(clock, signer)
        for ((signed, changed) in mutations) {
            val approval = authority.requestSignature(signed).toCompletableFuture().join()!!
            assertFalse(authority.verifyWithCurrentPolicy(approval, changed))
            assertFalse(authority.verifyWithCurrentPolicy(approval, signed))
        }
        val approval = authority.requestSignature(originalOrder).toCompletableFuture().join()!!
        assertTrue(authority.verifyWithCurrentPolicy(approval, originalOrder))
        assertFalse(authority.verifyWithCurrentPolicy(approval, originalOrder))
    }

    @Test fun aP256SignatureFromAFormerKeyCannotAuthorizeTheStep() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val currentKey = TestApprovalSigner().publicKey
        val authority = ApprovalAuthority(signer, { currentKey }, clock = clock, monotonicMillis = clock::nowMillis)
        val step = order("₹320.00")
        val reply = authority.requestSignature(step).toCompletableFuture().join()!!
        assertFalse(authority.verifyWithCurrentPolicy(reply, step))
        val counterfeit = SignedApproval(reply.frame, TestApprovalSigner().sign(reply.frame).join()!!)
        assertFalse(P256ApprovalVerifier.verify(counterfeit.frame, counterfeit.signature, currentKey))
    }

    @Test fun anEnrollmentChangeDuringVerificationRevokesTheApproval() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val replacement = TestApprovalSigner().publicKey
        var enrolled: PublicKey? = signer.publicKey
        val authority = ApprovalAuthority(signer, { enrolled }, clock = clock, monotonicMillis = clock::nowMillis)
        val step = order("₹320.00")
        for (newKey in listOf(replacement, null)) {
            enrolled = signer.publicKey
            val signed = authority.requestSignature(step).toCompletableFuture().join()!!
            assertFalse(authority.verifyAndConsume(signed, step) {
                enrolled = newKey
                policy(step).passkey
            })
            enrolled = signer.publicKey
            assertFalse(authority.verifyWithCurrentPolicy(signed, step))
        }
    }

    @Test fun expiredApprovalsAreRefusedAtSixtySecondsEvenIfTheWallClockSlows() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val authority = authority(clock, signer)
        val step = order("₹320.00")
        val valid = authority.requestSignature(step).toCompletableFuture().join()!!
        clock.advance(59_999)
        assertTrue(authority.verifyWithCurrentPolicy(valid, step))
        val expired = authority.requestSignature(step).toCompletableFuture().join()!!
        clock.advance(60_000)
        assertFalse(authority.verifyWithCurrentPolicy(expired, step))
        val wallTime = clock.millis()
        val stalled = authority.requestSignature(step).toCompletableFuture().join()!!
        clock.advance(60_000)
        clock.wall = wallTime + 500
        assertFalse(authority.verifyWithCurrentPolicy(stalled, step))
    }

    @Test fun expirationDuringVerificationStillRefusesTheEffect() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val verifier = ApprovalVerifier { frame, signature, key ->
            assertSame(signer.publicKey, key)
            clock.advance(1)
            P256ApprovalVerifier.verify(frame, signature, key)
        }
        val authority = ApprovalAuthority(signer, { signer.publicKey }, verifier, clock, clock::nowMillis)
        val order = order("₹320.00")
        val pendingOrder = authority.requestSignature(order).toCompletableFuture().join()!!
        clock.advance(59_999)
        assertFalse(authority.verifyWithCurrentPolicy(pendingOrder, order))

        val code = summary(ApprovalDetails.Code("Fixture", clock.millis() - 599_999L))
        val pendingCode = authority.requestSignature(code).toCompletableFuture().join()!!
        assertFalse(authority.verifyWithCurrentPolicy(pendingCode, code))
    }

    @Test fun aMaskedValueNeedsACommitmentToTheExactPendingRequest() {
        val change = ApprovalDetails.AccountChange.masked("Recovery address")
        assertThrows(IllegalArgumentException::class.java) { summary(change) }
        val binding = ApprovalRequestCommitment.Binder()
        val reviewed = summary(change, request = binding.commit("address=one".encodeToByteArray()))
        val changed = summary(change, request = binding.commit("address=two".encodeToByteArray()))
        assertNotEquals(reviewed.digest, changed.digest)
        assertNotEquals(reviewed.digest, summary(change, request = bind("address=one")).digest)
        val signer = TestApprovalSigner()
        val authority = authority(ApprovalClock(), signer)
        val approval = authority.requestSignature(reviewed).toCompletableFuture().join()!!
        assertFalse(authority.verifyWithCurrentPolicy(approval, changed))
        assertFalse(approval.frame.canonicalJson.contains("address=one"))
    }

    @Test fun theReviewClockStartsOnPresentationAndSurvivesRedraws() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val step = order("₹320.00")
        val prompt = checkNotNull(PasskeyPrompt.open(step, policy(step).passkey, authority(clock, signer), clock))
        val reply = prompt.result.toCompletableFuture()
        clock.advance(120_500)
        for (choice in PasskeyChoice.entries) assertFalse(prompt.choose(choice))
        assertFalse(reply.isDone)
        assertTrue(signer.frames.isEmpty())

        assertTrue(prompt.markPresented())
        assertEquals(120_000L, prompt.approvalTimeLeftMs())
        clock.advance(399)
        for (choice in PasskeyChoice.entries) assertFalse(prompt.canChoose(choice))
        assertFalse(prompt.markPresented())
        clock.advance(1)
        assertTrue(prompt.canChoose(PasskeyChoice.APPROVE))
        clock.advance(119_599)
        assertFalse(reply.isDone)
        clock.advance(1)
        assertEquals(PasskeyReply.Blocked, reply.join())
    }

    @Test fun onlyAProtectedTapCallsTheSignerAndTheTimeoutBlocksALateSignature() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner().apply { defer = true }
        val authority = authority(clock, signer)
        val prompt = openPrompt(order("₹320.00"), authority, clock)
        val reply = prompt.result.toCompletableFuture()
        clock.advance(399)
        PasskeyChoice.entries.forEach { assertFalse(prompt.choose(it)) }
        assertTrue(signer.frames.isEmpty())
        clock.advance(1)
        assertTrue(prompt.choose(PasskeyChoice.APPROVE))
        assertFalse(prompt.choose(PasskeyChoice.APPROVE))
        assertEquals(1, signer.frames.size)
        clock.advance(119_599)
        assertFalse(reply.isDone)
        clock.advance(1)
        assertEquals(PasskeyReply.Blocked, reply.join())
        assertTrue(signer.pendingCanceled)
        val approval = signer.completePending()
        assertFalse(authority.verifyWithCurrentPolicy(approval, prompt.summary))
    }

    @Test fun blockAndYourTurnCancelAnOutstandingNativePrompt() {
        for ((choice, expected) in listOf(PasskeyChoice.BLOCK to PasskeyReply.Blocked,
            PasskeyChoice.YOUR_TURN to PasskeyReply.YourTurn)) {
            val clock = ApprovalClock()
            val signer = TestApprovalSigner().apply { defer = true }
            val authority = authority(clock, signer)
            val step = order("₹320.00")
            val prompt = openPrompt(step, authority, clock)
            clock.advance(400)
            assertTrue(prompt.choose(PasskeyChoice.APPROVE))
            assertTrue(prompt.choose(choice))
            assertEquals(expected, prompt.result.toCompletableFuture().join())
            assertTrue(signer.pendingCanceled)
            assertFalse(authority.verifyWithCurrentPolicy(signer.completePending(), step))
        }
    }

    @Test fun retiringTheSheetWhileTheSystemPromptOpensCancelsTheNewAttempt() {
        val clock = ApprovalClock()
        val native = CompletableFuture<ApprovalSignature?>()
        lateinit var prompt: PasskeyPrompt
        val authority = ApprovalAuthority({
            prompt.cancel()
            native
        }, { null }, clock = clock, monotonicMillis = clock::nowMillis)
        prompt = openPrompt(order("₹320.00"), authority, clock)
        clock.advance(400)
        assertTrue(prompt.choose(PasskeyChoice.APPROVE))
        assertEquals(PasskeyReply.Blocked, prompt.result.toCompletableFuture().join())
        assertTrue(native.isCancelled)
    }

    @Test fun closingTheSheetBeforeQueuedDeliveryRevokesTheSignedReply() {
        val clock = ApprovalClock()
        val queued = ArrayDeque<() -> Unit>()
        val scheduler = object : DriveScheduler by clock {
            override fun dispatch(action: () -> Unit) { queued.addLast(action) }
        }
        val signer = TestApprovalSigner().apply { defer = true }
        val authority = authority(clock, signer)
        val step = order("₹320.00")
        val prompt = openPrompt(step, authority, scheduler)
        clock.advance(400)
        assertTrue(prompt.choose(PasskeyChoice.APPROVE))
        val approval = signer.completePending()
        assertFalse(prompt.result.toCompletableFuture().isDone)
        prompt.cancel()
        queued.removeFirst().invoke()
        assertEquals(PasskeyReply.Blocked, prompt.result.toCompletableFuture().join())
        assertFalse(authority.verifyWithCurrentPolicy(approval, step))
    }

    @Test fun removingOrTimingOutTheSheetRetiresAnUnusedSignature() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val authority = authority(clock, signer)
        val step = order("₹320.00")

        val canceled = openPrompt(step, authority, clock)
        clock.advance(400)
        assertTrue(canceled.choose(PasskeyChoice.APPROVE))
        val ready = canceled.result.toCompletableFuture().join() as PasskeyReply.Signed
        assertTrue(canceled.choose(PasskeyChoice.BLOCK))
        assertFalse(authority.verifyWithCurrentPolicy(ready.approval, step))

        val timedOut = openPrompt(step, authority, clock)
        clock.advance(119_999)
        assertTrue(timedOut.choose(PasskeyChoice.APPROVE))
        val issuedBeforeDeadline = timedOut.result.toCompletableFuture().join() as PasskeyReply.Signed
        clock.advance(1)
        assertFalse(authority.verifyWithCurrentPolicy(issuedBeforeDeadline.approval, step))
    }

    @Test fun sheetTimeoutDuringVerificationWinsAtTheEffectBoundary() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val authority = ApprovalAuthority(signer, { signer.publicKey }, { frame, signature, key ->
            clock.advance(1)
            P256ApprovalVerifier.verify(frame, signature, key)
        }, clock, clock::nowMillis)
        val step = order("₹320.00")
        val prompt = openPrompt(step, authority, clock)
        clock.advance(119_999)
        assertTrue(prompt.choose(PasskeyChoice.APPROVE))
        val reply = prompt.result.toCompletableFuture().join() as PasskeyReply.Signed
        assertFalse(authority.verifyWithCurrentPolicy(reply.approval, step))
    }

    @Test fun manualAndBlockedChoicesNeverAskForASignature() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val authority = authority(clock, signer)
        val manual = openPrompt(summary(ApprovalDetails.Password), authority, clock)
        clock.advance(400)
        assertTrue(manual.choose(PasskeyChoice.YOUR_TURN))
        assertEquals(PasskeyReply.YourTurn, manual.result.toCompletableFuture().join())
        val blocked = openPrompt(order("₹320.00"), authority, clock)
        clock.advance(400)
        assertTrue(blocked.choose(PasskeyChoice.BLOCK))
        assertEquals(PasskeyReply.Blocked, blocked.result.toCompletableFuture().join())
        assertTrue(signer.frames.isEmpty())
    }

    @Test fun codeExpirationAndSignerCancellationFailClosed() {
        val clock = ApprovalClock()
        val signer = TestApprovalSigner().apply { defer = true }
        val authority = authority(clock, signer)
        val expired = openPrompt(summary(ApprovalDetails.Code("Fixture", clock.millis() - 599_599L)), authority, clock)
        clock.advance(400)
        assertEquals(1L, expired.codeTimeLeftMs())
        assertTrue(expired.choose(PasskeyChoice.APPROVE))
        clock.advance(1)
        val approval = signer.completePending()
        assertEquals(PasskeyReply.Blocked, expired.result.toCompletableFuture().join())
        assertFalse(authority.verifyWithCurrentPolicy(approval, expired.summary))

        val canceled = openPrompt(summary(ApprovalDetails.Password), authority, clock)
        clock.advance(400)
        assertTrue(canceled.choose(PasskeyChoice.APPROVE))
        signer.cancelPending()
        assertEquals(PasskeyReply.Blocked, canceled.result.toCompletableFuture().join())
    }

    @Test fun reviewDataCannotChangeAfterAnApprovalIsShown() {
        val items = mutableListOf("Fixture mug")
        val details = ApprovalDetails.Order(items, "₹320.00", "UPI", "Home")
        val summary = summary(details)
        items[0] = "Other item"
        assertEquals(listOf("Fixture mug"), details.items)
        assertFalse(summary.canonicalJson.contains("Other item"))
        val send = ApprovalDetails.Send(listOf("to@fixture.invalid"), emptyList(), emptyList(), "Fixture",
            "Line 1\r\nLine 2\nLine 3\nLater text")
        assertEquals("Line 1\nLine 2\nLine 3", send.firstLines)
        assertFalse(summary(send).canonicalJson.contains("Later text"))
        val masked = summary(ApprovalDetails.AccountChange.masked("Recovery address"), request = bind("address=fixture"))
        assertTrue(masked.canonicalJson.contains("\"masked\":true"))
        assertFalse(masked.canonicalJson.contains("\"value\""))
    }

    @Test fun reviewDetailsRejectFullCardNumbersAndKeepOnlySafePaymentLabels() {
        for (number in listOf("4111 1111 1111 1111", "４１１１-１１１１-１１１１-１１１１", "٤١١١ ١١١١ ١١١١ ١١١١")) {
            assertThrows(IllegalArgumentException::class.java) {
                ApprovalDetails.Order(listOf("Fixture mug"), "₹320.00", "Visa $number", "Home")
            }
            assertThrows(IllegalArgumentException::class.java) {
                ApprovalDetails.Send(listOf("to@fixture.invalid"), emptyList(), emptyList(), "Fixture", "Card: $number")
            }
            assertThrows(IllegalArgumentException::class.java) {
                ApprovalDetails.AccountChange.visible("Payment label", number)
            }
        }
        val safe = summary(ApprovalDetails.Order(listOf("Fixture mug"), "₹320.00", "Visa •••• 1111", "Home"))
        assertTrue(safe.canonicalJson.contains("Visa •••• 1111"))
    }

    @Test fun reviewDetailsScreenAllVariationSelectorsBeforeCardChecks() {
        for (point in listOf(0x180B, 0x180D, 0x180F, 0xFE00, 0xFE0F, 0xE0100, 0xE01EF)) {
            val selector = String(Character.toChars(point))
            val number = "4111 1111${selector}1111 1111"
            assertThrows(IllegalArgumentException::class.java) {
                ApprovalDetails.Order(listOf("Fixture mug"), "₹320.00", "Visa $number", "Home")
            }
            assertThrows(IllegalArgumentException::class.java) {
                ApprovalDetails.Send(listOf("to@fixture.invalid"), emptyList(), emptyList(), "Fixture", "Card: $number")
            }
            assertThrows(IllegalArgumentException::class.java) {
                ApprovalDetails.AccountChange.visible("Payment label", number)
            }
            assertThrows(IllegalArgumentException::class.java) {
                ApprovalDetails.Delete(listOf("4111 1111$selector", "1111 1111"))
            }
            val safeLabel = "Visa •••• 1111$selector"
            assertEquals(safeLabel, ApprovalDetails.Order(listOf("Fixture mug"), "₹320.00", safeLabel, "Home").paymentLabel)
        }
    }

    @Test fun reviewRowsRejectCardNumbersReassembledAcrossItemsIncludingAfterTheOldScanLimit() {
        for (parts in listOf(listOf("4111 1111", "1111 1111"), listOf("４１１１", "１１１１", "１１１１", "１１１１"),
            List(17) { "Fixture " + "x".repeat(504) } + listOf("4111 1111", "1111 1111"))) {
            assertThrows(IllegalArgumentException::class.java) {
                ApprovalDetails.Order(parts, "₹320.00", "Visa •••• 1111", "Home")
            }
            assertThrows(IllegalArgumentException::class.java) { ApprovalDetails.Delete(parts) }
        }
        assertEquals(40, ApprovalDetails.Delete(List(40) { "Fixture " + "x".repeat(504) }).objects.size)
    }

    private fun order(total: String) = summary(ApprovalDetails.Order(listOf("Fixture mug"), total, "UPI", "Home"))
    private fun send(to: String) = summary(ApprovalDetails.Send(listOf(to), emptyList(), emptyList(), "Hello", "Body"))

    private fun summary(
        details: ApprovalDetails,
        ref: String = "e17",
        request: ApprovalRequestCommitment? = null,
        origin: String = "https://general.fixture.invalid",
    ) = ApprovalSummary("session-1", "step-9", "t1", checkNotNull(Origin.parse(origin)),
        ElementRef("123-456-789:4", ref), details, request)

    private fun request(step: ApprovalSummary) = RuleRequest("fixture-owner", "fixture-phone", step.sessionId,
        defaults.revision, step.origin, step.details.action, Preset.STANDARD)

    private fun policy(step: ApprovalSummary, action: ActionClass = step.details.action, origin: Origin = step.origin) =
        engine.evaluateStep(request(step).copy(action = action, origin = origin), step.bytes())

    private fun openPrompt(step: ApprovalSummary, authority: ApprovalAuthority, scheduler: DriveScheduler) =
        checkNotNull(PasskeyPrompt.open(step, policy(step).passkey, authority, scheduler)).apply {
            check(markPresented())
        }

    private fun ApprovalAuthority.verifyWithCurrentPolicy(approval: SignedApproval, step: ApprovalSummary) =
        verifyAndConsume(approval, step) { policy(step).passkey }

    private fun bind(data: String) = ApprovalRequestCommitment.Binder().commit(data.encodeToByteArray())

    private fun authority(clock: ApprovalClock, signer: TestApprovalSigner) =
        ApprovalAuthority(signer, { signer.publicKey }, clock = clock, monotonicMillis = clock::nowMillis)

    private fun base64(name: String) = Base64.getDecoder().decode(resource(name).decodeToString().trim())
    private fun resource(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/approval/$name")).use { it.readBytes() }
}

internal class TestApprovalSigner : ApprovalSigner {
    private val key: KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    val publicKey: PublicKey get() = key.public
    val frames = mutableListOf<ApprovalFrame>()
    var defer = false
    private var pending: CompletableFuture<ApprovalSignature?>? = null
    val pendingCanceled: Boolean get() = pending?.isCancelled == true

    override fun sign(frame: ApprovalFrame): CompletableFuture<ApprovalSignature?> {
        frames.add(frame)
        if (!defer) return CompletableFuture.completedFuture(signature(frame))
        return CompletableFuture<ApprovalSignature?>().also { pending = it }
    }

    fun completePending(): SignedApproval {
        val frame = frames.last()
        val signed = signature(frame)
        val native = checkNotNull(pending)
        check(native.complete(signed) || native.isCancelled)
        pending = null
        return SignedApproval(frame, signed)
    }

    fun cancelPending() {
        check(checkNotNull(pending).complete(null))
        pending = null
    }

    private fun signature(frame: ApprovalFrame): ApprovalSignature = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(frame.bytes())
        ApprovalSignature(sign())
    }
}

internal class ApprovalClock : Clock(), DriveScheduler {
    private class Task(val at: Long, val action: () -> Unit)
    private var time = 0L
    var wall = 1796490000123L
    private val tasks = mutableListOf<Task>()

    override fun instant(): Instant = Instant.ofEpochMilli(wall)
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
    override fun nowMillis() = time
    override fun dispatch(action: () -> Unit) = action()
    override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
        val task = Task(time + delayMillis, action)
        tasks.add(task)
        return AutoCloseable { tasks.remove(task) }
    }

    fun advance(millis: Long) {
        val end = time + millis
        while (true) {
            val next = tasks.filter { it.at <= end }.minByOrNull { it.at } ?: break
            tasks.remove(next)
            wall += next.at - time
            time = next.at
            next.action()
        }
        wall += end - time
        time = end
    }
}
