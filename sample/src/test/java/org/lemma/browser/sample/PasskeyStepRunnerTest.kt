// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.agent.*
import org.lemma.browser.agent.approval.*
import org.lemma.browser.core.PasskeyReleaseFixture
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

class PasskeyStepRunnerTest {
    @Test fun nativeDispatchFollowsVerificationAndItsResultFollowsAudit() {
        val fixture = Fixture()
        val result = fixture.run()
        val prompt = checkNotNull(fixture.runner.state.passkeyApproval)
        assertTrue(fixture.events.isEmpty())
        assertFalse(prompt.choose(PasskeyChoice.APPROVE))
        fixture.approve()
        assertEquals(listOf("sign"), fixture.events)
        val observed = result.thenApply {
            val proof = checkNotNull(fixture.audit.single().approval)
            assertEquals(fixture.frames.single().digest, proof.frameSha256)
            assertTrue(verifyAuditProof(proof, fixture.enrolledKey!!))
            it.single().outcome
        }

        fixture.completeSigning()

        assertEquals(StepOutcome.APPLIED, observed.get(1, TimeUnit.SECONDS))
        assertEquals(listOf("sign", "arm", "verify", "native", "check", "audit"), fixture.events)
        assertNull(fixture.runner.state.passkeyApproval)
    }

    @Test fun changedTotalRecipientElementOrPageProofAfterSigningNeverDispatches() {
        val mutations = listOf<(Fixture) -> Unit>(
            { it.details = order("₹321.00") },
            { it.details = send("changed@fixture.invalid") },
            { it.target = it.target.copy(ref = ElementRef("100-200-300:1", "e2")) },
            { it.screened = false },
        )
        for ((index, change) in mutations.withIndex()) {
            val fixture = Fixture().apply {
                if (index == 1) details = send("first@fixture.invalid")
            }
            val result = fixture.run()
            fixture.approve()
            fixture.available = false
            fixture.completeSigning()
            change(fixture)
            fixture.available = true
            fixture.runner.onBrowserAvailable()
            assertEquals(StepOutcome.BLOCKED, outcome(result))
            assertFalse(fixture.events.contains("native"))
            assertNull(fixture.audit.single().approval)
        }
    }

    @Test fun unsafeReviewMetadataNeverReachesTheSheetSignerOrAuditProof() {
        val separators = listOf(" ", "\u180F", String(Character.toChars(0xE0100)), String(Character.toChars(0xE01EF)))
        for (separator in separators) {
            val fixture = Fixture(held = true).apply {
                metadataDetails = {
                    ApprovalDetails.Order(listOf("Fixture mug"), "₹320.00", "Visa 4111 1111${separator}1111 1111", "Home")
                }
            }
            assertEquals(StepOutcome.BLOCKED, outcome(fixture.run()))
            assertNull(fixture.runner.state.passkeyApproval)
            assertTrue(fixture.frames.isEmpty())
            assertFalse(fixture.events.contains("native"))
            assertNull(fixture.audit.single().approval)
        }
    }

    @Test fun unsupportedEmptyWritesNeverOpenTheSheetOrDispatchNativeInput() {
        val fixture = Fixture(held = true).apply { plannedBody = emptyList() }
        assertEquals(StepOutcome.BLOCKED, outcome(fixture.run()))
        assertNull(fixture.runner.state.passkeyApproval)
        assertTrue(fixture.frames.isEmpty())
        assertFalse(fixture.events.contains("native"))
        assertNull(fixture.audit.single().approval)
    }

    @Test fun unsupportedScriptFormMetadataNeverPromptsSignsOrDispatches() {
        val fixture = Fixture(held = true).apply { plannedBody = listOf(RequestField("value", "fixture")) }
        assertEquals(StepOutcome.BLOCKED, outcome(fixture.run()))
        assertNull(fixture.runner.state.passkeyApproval)
        assertTrue(fixture.frames.isEmpty())
        assertFalse(fixture.events.contains("native"))
        assertNull(fixture.audit.single().approval)
    }

    @Test fun aConsumedNonceAndAPreviousFramesSignatureCannotAuthorizeAnotherClick() {
        val fixture = Fixture()
        val first = fixture.run()
        fixture.approve()
        val original = fixture.completeSigning()
        assertEquals(StepOutcome.APPLIED, outcome(first))
        val used = SignedApproval(fixture.frames.single(), checkNotNull(fixture.audit.single().approval).signature)
        assertFalse(fixture.authority.verifyAndConsume(used, used.frame.summary) {
            fixture.requirement(used.frame.summary)
        })

        val second = fixture.run()
        fixture.approve()
        fixture.signReplies.last().complete(original)
        assertEquals(StepOutcome.BLOCKED, outcome(second))
        assertNotEquals(fixture.frames[0].nonce, fixture.frames[1].nonce)
        assertNotEquals(fixture.frames[0].summary.stepId, fixture.frames[1].summary.stepId)
        assertEquals(1, fixture.events.count { it == "native" })
        assertNull(fixture.audit.last().approval)
    }

    @Test fun legitimatePromptFocusLossDefersAuthorizationUntilTheBrowserIsAvailable() {
        val fixture = Fixture()
        val result = fixture.run()
        val prompt = fixture.approve()
        fixture.available = false
        fixture.completeSigning()
        fixture.runner.onBrowserAvailable()
        assertSame(prompt, fixture.runner.state.passkeyApproval)
        assertEquals(listOf("sign"), fixture.events)
        assertFalse(result.isDone)

        fixture.available = true
        fixture.runner.onBrowserAvailable()
        fixture.runner.onBrowserAvailable()

        assertEquals(StepOutcome.APPLIED, outcome(result))
        assertEquals(1, fixture.events.count { it == "native" })
        assertEquals(1, fixture.audit.size)
    }

    @Test fun handoffRealPauseOrTimeoutCancelsPendingNativeAuthentication() {
        for (choice in listOf("your turn", "left", "lock", "pip", "stop", "timeout")) {
            val fixture = Fixture()
            val result = fixture.run()
            val prompt = fixture.approve()
            fixture.available = false
            when (choice) {
                "your turn" -> assertTrue(prompt.choose(PasskeyChoice.YOUR_TURN))
                "left" -> fixture.runner.pause(PauseReason.LEFT)
                "lock" -> fixture.runner.pause(PauseReason.LOCKED)
                "pip" -> fixture.runner.pause(PauseReason.PICTURE_IN_PICTURE)
                "stop" -> fixture.runner.stop()
                else -> fixture.clock.advance(StepRunner.APPROVAL_TIMEOUT_MS - StepRunner.APPROVAL_TAP_GUARD_MS)
            }
            assertTrue(fixture.signReplies.single().isCancelled)
            fixture.available = true
            fixture.runner.onBrowserAvailable()
            assertEquals(if (choice == "your turn") StepOutcome.YOUR_TURN else StepOutcome.BLOCKED, outcome(result))
            if (choice == "your turn") assertEquals(DriveMode.YOUR_TURN, fixture.runner.state.mode)
            assertEquals(listOf("sign", "audit"), fixture.events)
            assertFalse(prompt.choose(PasskeyChoice.APPROVE))
            assertNull(fixture.audit.single().approval)
        }
    }

    @Test fun expiryOrRetirementOfASignedReplyWhileWaitingForFocusPreventsDispatch() {
        for (abort in listOf("signature expired", "sheet expired", "owner blocked")) {
            val fixture = Fixture()
            val result = fixture.run()
            val prompt = fixture.approve()
            fixture.available = false
            fixture.completeSigning()
            assertFalse(result.isDone)
            when (abort) {
                "signature expired" -> fixture.clock.advance(ApprovalFrame.LIFETIME_MS)
                "sheet expired" -> fixture.clock.advance(StepRunner.APPROVAL_TIMEOUT_MS - StepRunner.APPROVAL_TAP_GUARD_MS)
                else -> assertTrue(prompt.choose(PasskeyChoice.BLOCK))
            }
            if (abort != "signature expired") assertEquals(StepOutcome.BLOCKED, outcome(result))
            fixture.available = true
            fixture.runner.onBrowserAvailable()
            assertEquals(StepOutcome.BLOCKED, outcome(result))
            assertFalse(fixture.events.contains("native"))
            assertNull(fixture.audit.single().approval)
        }
    }

    @Test fun policyRevokedByTheChromeTransitionOrStopDuringVerificationPreventsNativeInput() {
        for (duringVerification in listOf(false, true)) {
            val fixture = Fixture()
            val result = fixture.run()
            fixture.approve()
            if (duringVerification) {
                fixture.afterVerification = { fixture.runner.stop() }
            } else {
                fixture.onState = { state ->
                    if (state.activeTarget != null) fixture.preset = Preset.READ_ONLY
                }
            }
            fixture.completeSigning()
            assertEquals(StepOutcome.BLOCKED, outcome(result))
            assertEquals(1, fixture.events.count { it == "verify" })
            assertFalse(fixture.events.contains("native"))
            assertNull(fixture.audit.single().approval)
        }
    }

    @Test fun heldRequestUsesOneSignatureAndAuditsItBeforePublishingItsExactReceipt() {
        val fixture = Fixture(held = true)
        val result = fixture.run()
        fixture.approve()
        fixture.completeSigning()
        assertEquals(listOf("sign", "arm", "bind", "verify", "native"), fixture.events)
        assertTrue(fixture.submit().get(1, TimeUnit.SECONDS))
        assertFalse(fixture.submit().get(1, TimeUnit.SECONDS))
        assertEquals(2, fixture.events.count { it == "verify" })
        assertEquals(1, fixture.frames.size)
        assertFalse(result.isDone)
        assertTrue(fixture.audit.isEmpty())
        val observed = result.thenApply {
            assertEquals(fixture.frames.single().digest, fixture.audit.single().approval?.frameSha256)
            it.single().outcome
        }
        fixture.receipt.complete(true)
        assertFalse(result.isDone)
        fixture.checked.complete(true)
        assertEquals(StepOutcome.APPLIED, observed.get(1, TimeUnit.SECONDS))
        assertTrue(verifyAuditProof(checkNotNull(fixture.audit.single().approval), fixture.enrolledKey!!))
    }

    @Test fun aNativeGetFormNeedsTheSignedQueryInItsOriginalOrderForAReleaseGrant() {
        for (exact in listOf(true, false)) {
            val fixture = Fixture(held = true)
            val formAction = fixture.destination.resolve("/change")
            fixture.target = fixture.target.copy(destination = formAction, formMethod = "get")
            fixture.plannedMethod = "GET"
            fixture.plannedDestination = formAction.resolve("/change?item=one&item=two")
            fixture.plannedBody = emptyList()

            val result = fixture.run()
            fixture.approve()
            fixture.completeSigning()
            fixture.bindReleaseScreening()
            val actual = if (exact) fixture.plannedDestination else formAction.resolve("/change?item=two&item=one")
            val held = fixture.submit(emptyList(), PREVIEW_CROP, actual)
            assertEquals(exact, held.get(1, TimeUnit.SECONDS))
            assertFalse(fixture.releaseWasAuthorized())

            if (exact) {
                assertNotNull(fixture.authorizeRelease())
                assertNull(fixture.authorizeRelease())
                assertTrue(fixture.releaseWasAuthorized())
                fixture.receipt.complete(true)
                assertFalse(result.isDone)
                fixture.checked.complete(true)
            } else {
                assertNull(fixture.authorizeRelease())
            }
            assertEquals(if (exact) StepOutcome.APPLIED else StepOutcome.BLOCKED, outcome(result))
            assertEquals(if (exact) 2 else 1, fixture.events.count { it == "verify" })
            assertEquals(fixture.frames.single().digest, fixture.audit.single().approval?.frameSha256)
        }
    }

    @Test fun aSignedNativePostBindsTheExactPreparedActionWithoutItsFragment() {
        val fixture = Fixture(held = true)
        fixture.plannedDestination = URI("https://general.fixture.invalid/change?item=one%23two&item=three")
        fixture.target = fixture.target.copy(destination = URI(fixture.plannedDestination.toASCIIString() + "#confirm"),
            formMethod = "post")
        fixture.plannedBody = listOf(RequestField("visibility", "private"), RequestField("label", "Synthetic fixture"))

        val result = fixture.run()
        fixture.approve()
        fixture.completeSigning()
        assertEquals(listOf("sign", "arm", "bind", "verify", "native"), fixture.events)
        fixture.bindReleaseScreening()
        assertTrue(fixture.submit(fixture.plannedBody, PREVIEW_CROP, fixture.plannedDestination).get(1, TimeUnit.SECONDS))
        assertFalse(fixture.releaseWasAuthorized())
        assertNotNull(fixture.authorizeRelease())
        assertNull(fixture.authorizeRelease())
        fixture.receipt.complete(true)
        assertFalse(result.isDone)
        fixture.checked.complete(true)
        assertEquals(StepOutcome.APPLIED, outcome(result))
    }

    @Test fun aSignedNativePostUsesTheScreenedHeldSourceAfterThePageMapRetires() {
        val fixture = Fixture(held = true).apply { useNativePost() }
        val result = fixture.run()
        fixture.approve()
        fixture.completeSigning()
        fixture.bindReleaseScreening()
        assertEquals(listOf("sign", "arm", "bind", "verify", "native"), fixture.events)

        fixture.startSourceNavigation(URI(fixture.destination.toASCIIString() + "#confirm"))
        assertTrue(fixture.submit(fixture.plannedBody, PREVIEW_CROP).get(1, TimeUnit.SECONDS))
        assertFalse(fixture.releaseWasAuthorized())
        assertTrue(fixture.recordPreAuditScreening())
        assertNull(fixture.authorizeRelease(requestId = "foreign-request"))
        assertNotNull(fixture.authorizeRelease())
        assertNull(fixture.authorizeRelease())
        fixture.receipt.complete(true)
        fixture.checked.complete(true)

        assertEquals(StepOutcome.APPLIED, outcome(result))
        assertNull(fixture.audit.single().origin)
        assertEquals(fixture.frames.single().digest, fixture.audit.single().approval?.frameSha256)
    }

    @Test fun pendingNativePostCannotRestoreUnprovedOrWithdrawnSourceOrChangeTheSignedBody() {
        for (change in listOf("different navigation query", "second navigation", "source hidden before navigation",
            "source hidden in preview", "body changed", "source hidden before audit", "source hidden after audit")
        ) {
            val fixture = Fixture(held = true).apply { useNativePost() }
            val result = fixture.run()
            fixture.approve()
            fixture.completeSigning()
            fixture.bindReleaseScreening()

            fixture.sourceVisible = change != "source hidden before navigation"
            val navigation = if (change == "different navigation query") URI(fixture.destination.toASCIIString() + "&other=yes")
                else fixture.destination
            fixture.startSourceNavigation(navigation)
            if (change == "second navigation") fixture.startSourceNavigation(fixture.destination.resolve("/other"))
            fixture.sourceVisible = change != "source hidden in preview"
            val fields = if (change == "body changed") {
                fixture.plannedBody.map { it.copy(value = "Changed fixture") }
            } else fixture.plannedBody
            val screened = change in setOf("source hidden before audit", "source hidden after audit")
            assertEquals(change, screened, fixture.submit(fields, PREVIEW_CROP).get(1, TimeUnit.SECONDS))
            if (screened) {
                assertTrue(fixture.recordPreAuditScreening(sourceVisible = change != "source hidden before audit"))
                // An earlier withdrawal wins even if the final screening reports public.
                assertNull(fixture.authorizeRelease(sourceVisible = change == "source hidden before audit"))
                fixture.receipt.complete(false)
            }
            assertFalse(change, fixture.releaseWasAuthorized())
            assertEquals(change, StepOutcome.BLOCKED, outcome(result))
            assertNull(fixture.audit.single().origin)
        }
    }

    @Test fun heldRequestRejectsRawMaskedValueAndBodyChangesBeforeRelease() {
        val mutations = listOf<(List<RequestField>) -> List<RequestField>>(
            { it.map { field -> if (field.name == "value") field.copy(value = "\"fixture-private-changed\"") else field } },
            { it.map { field -> if (field.name == "csrfToken") field.copy(value = "\"changed-csrf\"") else field } },
            { it.map { field -> if (field.name == "value") field.copy(type = PreviewValueType.FORM) else field } },
            { it.reversed() },
        )
        for (mutate in mutations) {
            val fixture = Fixture(held = true)
            val result = fixture.run()
            fixture.approve()
            fixture.completeSigning()
            assertFalse(fixture.submit(mutate(fixture.body)).get(1, TimeUnit.SECONDS))
            assertEquals(StepOutcome.BLOCKED, outcome(result))
            assertEquals(1, fixture.events.count { it == "native" })
            assertFalse(fixture.events.contains("check"))
            assertEquals(fixture.frames.single().digest, fixture.audit.single().approval?.frameSha256)
        }
    }

    @Test fun releaseRechecksPolicyKeyAndExpiryAndCanBeCancelledDuringVerification() {
        for (revocation in listOf("policy", "key", "expiry", "pause")) {
            val fixture = Fixture(held = true)
            val result = fixture.run()
            fixture.approve()
            fixture.completeSigning()
            fixture.afterVerification = {
                when (revocation) {
                    "policy" -> fixture.preset = Preset.READ_ONLY
                    "key" -> fixture.enrolledKey = null
                    "expiry" -> fixture.clock.wallOffset = ApprovalFrame.LIFETIME_MS
                    else -> fixture.runner.pause(PauseReason.LEFT)
                }
            }
            assertFalse(fixture.submit().get(1, TimeUnit.SECONDS))
            assertEquals(if (revocation == "pause") StepOutcome.PAUSED else StepOutcome.BLOCKED, outcome(result))
            assertEquals(2, fixture.events.count { it == "verify" })
            assertFalse(fixture.events.contains("check"))
            assertEquals(fixture.frames.single().digest, fixture.audit.single().approval?.frameSha256)
        }
    }

    @Test fun finalGrantRequiresTheHeldRequestAndCanOnlyBeIssuedOnce() {
        val fixture = Fixture(held = true)
        val result = fixture.beginReleaseScreening()

        assertNull(fixture.authorizeRelease(requestId = "other-request"))
        assertNull(fixture.authorizeRelease(cropProof = "999-888-777"))
        assertFalse(fixture.releaseWasAuthorized())
        assertEquals(1, fixture.events.count { it == "verify" })

        fixture.clock.advance(250)
        // A backwards wall adjustment must not extend the monotonic lifetime.
        fixture.clock.wallOffset = -100
        val grant = checkNotNull(fixture.authorizeRelease())
        assertEquals(fixture.frames.single().expiresAtMs, grant.expiresAtMs)
        assertEquals(ApprovalFrame.LIFETIME_MS - 250, grant.remainingMs)
        assertTrue(fixture.releaseWasAuthorized())
        assertNull(fixture.authorizeRelease())
        assertEquals(2, fixture.events.count { it == "verify" })

        fixture.receipt.complete(true)
        assertFalse(result.isDone)
        assertTrue(fixture.audit.isEmpty())
        fixture.checked.complete(true)
        assertEquals(StepOutcome.APPLIED, outcome(result))
        assertEquals(fixture.frames.single().digest, fixture.audit.single().approval?.frameSha256)
    }

    @Test fun finalAuthorizationRechecksDeadlinePolicyKeyAndRequestAfterNativeAllow() {
        for (change in listOf("wall expiry", "elapsed expiry", "policy", "enrolled key", "request metadata")) {
            val fixture = Fixture(held = true)
            val delay = if (change.endsWith("expiry")) ApprovalFrame.LIFETIME_MS - 1 else 0L
            val result = fixture.beginReleaseScreening(signingDelayMs = delay)
            when (change) {
                "wall expiry" -> fixture.clock.wallOffset = 1
                "elapsed expiry" -> {
                    fixture.clock.wallOffset = -1
                    fixture.clock.advance(1)
                }
                "policy" -> fixture.preset = Preset.READ_ONLY
                "enrolled key" -> fixture.enrolledKey = newApprovalKey().public
                "request metadata" -> fixture.plannedBody = fixture.body.dropLast(1)
            }

            assertNull(change, fixture.authorizeRelease())
            assertFalse(change, fixture.releaseWasAuthorized())
            fixture.receipt.complete(false)
            assertEquals(change, StepOutcome.BLOCKED, outcome(result))
            assertEquals(fixture.frames.single().digest, fixture.audit.single().approval?.frameSha256)
        }
    }

    @Test fun finalGrantRefusesADeadlineReachedDuringSignatureVerification() {
        val fixture = Fixture(held = true)
        val result = fixture.beginReleaseScreening(signingDelayMs = ApprovalFrame.LIFETIME_MS - 1)
        fixture.afterVerification = { fixture.clock.advance(1) }

        assertNull(fixture.authorizeRelease())
        assertEquals(2, fixture.events.count { it == "verify" })
        assertFalse(fixture.releaseWasAuthorized())
        fixture.receipt.complete(false)
        assertEquals(StepOutcome.BLOCKED, outcome(result))
    }

    @Test fun cancellationDuringFinalSignatureVerificationCannotIssueAGrant() {
        val fixture = Fixture(held = true)
        val result = fixture.beginReleaseScreening()
        fixture.afterVerification = { fixture.runner.pause(PauseReason.LEFT) }

        assertNull(fixture.authorizeRelease())
        assertEquals(2, fixture.events.count { it == "verify" })
        assertFalse(fixture.releaseWasAuthorized())
        assertEquals(StepOutcome.PAUSED, outcome(result))
    }

    @Test fun finalGrantRefusesAWithdrawnSourceProof() {
        val fixture = Fixture(held = true)
        val result = fixture.beginReleaseScreening()
        assertTrue(fixture.hasVisibleSource())

        assertNull(fixture.authorizeRelease(sourceVisible = false))
        assertFalse(fixture.hasVisibleSource())
        assertFalse(fixture.releaseWasAuthorized())
        fixture.receipt.complete(false)
        assertEquals(StepOutcome.BLOCKED, outcome(result))
        val event = fixture.audit.single()
        assertNull(event.origin)
        assertEquals(fixture.frames.single().digest, event.approval?.frameSha256)
    }

    @Test fun anExpiredApprovalRetainsSourceRedactionAndVerifiedAuditEvidence() {
        val fixture = Fixture(held = true)
        val result = fixture.beginReleaseScreening(signingDelayMs = ApprovalFrame.LIFETIME_MS - 1)
        assertTrue(fixture.hasVisibleSource())
        fixture.clock.advance(1)

        assertNull(fixture.authorizeRelease(sourceVisible = false))
        assertFalse(fixture.hasVisibleSource())
        fixture.receipt.complete(false)
        assertEquals(StepOutcome.BLOCKED, outcome(result))
        val event = fixture.audit.single()
        assertNull(event.origin)
        val proof = checkNotNull(event.approval)
        assertEquals(fixture.frames.single().digest, proof.frameSha256)
        assertTrue(verifyAuditProof(proof, checkNotNull(fixture.enrolledKey)))
    }

    @Test fun stopAfterReleaseWaitsForTheOriginalReceiptAndKeepsVerifiedAuditEvidence() {
        for (delivered in listOf(false, true)) {
            val fixture = Fixture(held = true)
            val result = fixture.run()
            fixture.approve()
            fixture.completeSigning()
            assertTrue(fixture.submit().get(1, TimeUnit.SECONDS))
            fixture.runner.stop()
            assertFalse(result.isDone)
            assertTrue(fixture.audit.isEmpty())
            fixture.receipt.complete(delivered)
            assertEquals(if (delivered) StepOutcome.APPLIED else StepOutcome.PAUSED, outcome(result))
            assertEquals(fixture.frames.single().digest, fixture.audit.single().approval?.frameSha256)
            assertEquals(DriveMode.STOPPED, fixture.runner.state.mode)
        }
    }

    @Test fun auditKeepsAVerifiableSignatureWithoutTheFrameWhenSourcePrivacyIsWithdrawn() {
        for (withdrawAtCapture in listOf(false, true)) {
            val fixture = Fixture(held = true)
            val result = fixture.run()
            fixture.approve()
            fixture.completeSigning()
            if (withdrawAtCapture) {
                fixture.sourceVisible = false
                assertFalse(fixture.submit().get(1, TimeUnit.SECONDS))
            } else {
                assertTrue(fixture.submit().get(1, TimeUnit.SECONDS))
                fixture.sourceVisible = false
                assertTrue(fixture.recordReleaseSource(false))
                fixture.receipt.complete(true)
                fixture.checked.complete(true)
            }
            assertEquals(if (withdrawAtCapture) StepOutcome.BLOCKED else StepOutcome.APPLIED, outcome(result))
            val event = fixture.audit.single()
            val proof = checkNotNull(event.approval)
            assertNull(event.origin)
            assertEquals(fixture.frames.single().digest, proof.frameSha256)
            assertTrue(verifyAuditProof(proof, fixture.enrolledKey!!))
        }
    }

    private class Fixture(private val held: Boolean = false) : DriveBrowser {
        private val defaults = RuleDefaults.bundled()
        private val engine = RuleEngine(defaults, passkeyEnabled = true)
        private val origin = checkNotNull(Origin.parse("https://general.fixture.invalid"))
        private val page = URI(origin.value + "/settings")
        val destination = page.resolve("/change?source=fixture")
        private val ref = ElementRef("100-200-300:1", "e1")
        private val click = DriveStep.Click(ref)
        private val key = newApprovalKey()
        val clock = RuntimeClock()
        val events = mutableListOf<String>()
        val audit = mutableListOf<DriveAuditEvent>()
        val frames = mutableListOf<ApprovalFrame>()
        val signReplies = mutableListOf<CompletableFuture<ApprovalSignature?>>()
        val receipt = CompletableFuture<Boolean>()
        val checked = CompletableFuture<Boolean>()
        val body = listOf(RequestField("value", "\"fixture-private\"", PreviewValueType.JSON_STRING),
            RequestField("csrfToken", "\"fixture-csrf\"", PreviewValueType.JSON_STRING))
        var plannedMethod = "POST"
        var plannedDestination = destination
        var plannedBody = body
        var metadataDetails: (() -> ApprovalDetails)? = null
        var available = true
        var screened = true
        var sourceVisible = true
        private var sourceMapAvailable = true
        var preset = Preset.STANDARD
        var enrolledKey: PublicKey? = key.public
        var onState: (DriveState) -> Unit = {}
        var afterVerification: () -> Unit = {}
        var details: ApprovalDetails = if (held) ApprovalDetails.AccountChange.masked("Visibility") else order("₹320.00")
        var target = StepTarget(ref, "button", "Apply change", "button", false, null, null,
            listOf(PreviewField("value", "••••", true)), true, TargetRect(0f, 0f, 20f, 20f),
            displaySourceOrigin = origin.value)
        private var lastPrompt: PasskeyPrompt? = null
        private lateinit var lease: RequestApprovalLease

        val authority = ApprovalAuthority({ frame ->
            events.add("sign")
            frames.add(frame)
            CompletableFuture<ApprovalSignature?>().also(signReplies::add)
        }, { enrolledKey }, { frame, signature, enrolled ->
            events.add("verify")
            val verified = P256ApprovalVerifier.verify(frame, signature, enrolled)
            afterVerification()
            verified
        }, clock, clock::nowMillis)

        private val policy: DrivePolicy = if (held) DriveRulePolicy(engine,
            { site, action -> DriveRuleInputs(request(site, action)) },
            approvalMetadata = {
                DriveApprovalMetadata(metadataDetails?.invoke() ?: details, ApprovalRequest(plannedMethod, plannedDestination, plannedBody))
            },
            passkeyEnabled = true,
        ) { details.action } else DrivePolicy { context ->
            val id = checkNotNull(context.approvalStepId)
            val summary = ApprovalSummary("session", id, context.tabId, origin, checkNotNull(context.target).ref, details)
            requirement(summary)?.let { StepPermission.Passkey(summary, it) } ?: StepPermission.Block
        }

        val runner = StepRunner(this, policy, {
            events.add("arm")
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish(): CompletionStage<Boolean> {
                    events.add("check")
                    return if (held) receipt.thenCompose { sent ->
                        if (sent) checked else CompletableFuture.completedFuture(false)
                    } else CompletableFuture.completedFuture(true)
                }

                override fun cancel() = Unit
            })
        }, {
            events.add("audit")
            audit.add(it)
        }, clock, onState = { state ->
            val previous = lastPrompt
            lastPrompt = state.passkeyApproval
            if (previous !== lastPrompt) previous?.cancel()
            lastPrompt?.markPresented()
            onState(state)
        }, approvalAuthority = authority)

        private fun request(site: Origin, action: ActionClass) =
            RuleRequest("owner", "phone", "session", defaults.revision, site, action, preset)

        fun requirement(summary: ApprovalSummary) =
            engine.evaluateStep(request(summary.origin, summary.details.action), summary.bytes()).passkey

        fun run(): CompletableFuture<List<StepResult>> {
            if (runner.state.mode != DriveMode.DRIVING) assertTrue(runner.giveBack())
            return runner.run(listOf(click))
        }

        fun approve(): PasskeyPrompt {
            val prompt = checkNotNull(runner.state.passkeyApproval)
            clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
            assertTrue(prompt.choose(PasskeyChoice.APPROVE))
            return prompt
        }

        fun completeSigning(): ApprovalSignature {
            val signature = ApprovalSignature(Signature.getInstance("SHA256withECDSA").run {
                initSign(key.private)
                update(frames.last().bytes())
                sign()
            })
            assertTrue(signReplies.last().complete(signature))
            return signature
        }

        fun submit(fields: List<RequestField> = body, cropProof: String? = null, destination: URI = this.destination) =
            lease.hold("t1", plannedMethod, destination, fields, sourceVisible = sourceVisible, cropProof = cropProof).toCompletableFuture()

        fun useNativePost() {
            target = target.copy(destination = destination, formMethod = "post")
            plannedBody = listOf(RequestField("visibility", "private"), RequestField("label", "Synthetic fixture"))
        }

        fun startSourceNavigation(url: URI) {
            PasskeyReleaseFixture.sourceNavigationStarted(lease, url.toASCIIString(), origin.value.takeIf {
                sourceMapAvailable && sourceVisible
            })
            sourceMapAvailable = false
        }

        fun bindReleaseScreening() {
            assertTrue(lease.bindPreviewCrop(PREVIEW_CROP))
            assertTrue(PasskeyReleaseFixture.bind(lease, HELD_REQUEST_ID))
        }

        fun beginReleaseScreening(signingDelayMs: Long = 0): CompletableFuture<List<StepResult>> {
            val result = run()
            approve()
            clock.advance(signingDelayMs)
            completeSigning()
            bindReleaseScreening()
            assertTrue(submit(cropProof = PREVIEW_CROP).get(1, TimeUnit.SECONDS))
            assertFalse(releaseWasAuthorized())
            assertFalse(result.isDone)
            return result
        }

        fun authorizeRelease(
            requestId: String = HELD_REQUEST_ID,
            cropProof: String = PREVIEW_CROP,
            sourceVisible: Boolean = this.sourceVisible,
        ) = PasskeyReleaseFixture.authorize(lease, requestId, sourceVisible, cropProof)

        fun recordPreAuditScreening(sourceVisible: Boolean = this.sourceVisible) =
            PasskeyReleaseFixture.recordPreAuditScreening(lease, HELD_REQUEST_ID, sourceVisible, PREVIEW_CROP)

        fun releaseWasAuthorized() = PasskeyReleaseFixture.wasAuthorized(lease)

        fun hasVisibleSource() = PasskeyReleaseFixture.hasVisibleSource(lease)

        fun recordReleaseSource(visible: Boolean) = lease.recordReleaseSource(visible)

        override fun isAvailable() = available

        override fun tabs() = listOf(DriveTab("t1", "", openedByChat = false, selected = true))

        override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
            CompletableFuture.completedFuture(object : PreparedBrowserStep {
                override val context get() = StepContext(step, "t1", page, target.destination, target)
                override fun screenPresentation() = CompletableFuture.completedFuture(screened)
                override val auditOrigin get() = origin.value.takeIf { sourceVisible && sourceMapAvailable }
                override fun screenAuditOrigin() = CompletableFuture.completedFuture(auditOrigin)
            })

        override fun holdRequest(
            step: PreparedBrowserStep,
            network: GuardLease,
            expected: RequestEndpoint?,
            armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
        ): CompletionStage<RequestApprovalLease?> {
            events.add("bind")
            val plannedEndpoint = when (step.context.target?.formMethod) {
                null, "post" -> RequestEndpoint(plannedMethod, plannedDestination)
                else -> null
            }
            assertEquals(plannedEndpoint, expected)
            lease = RequestApprovalLease(step.context, network, expected, delivery = receipt, settleCancellation = true)
            return CompletableFuture.completedFuture(lease)
        }

        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> =
            CompletableFuture.completedFuture(stillAuthorized().also { if (it) events.add("native") })

        override fun cancelInput() = Unit
    }

    private class RuntimeClock : Clock(), DriveScheduler {
        private class Task(val at: Long, val action: () -> Unit) {
            var cancelled = false
        }

        private var elapsed = 0L
        private val tasks = mutableListOf<Task>()
        var wallOffset = 0L
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(millis())
        override fun millis() = 1_796_490_000_000L + elapsed + wallOffset
        override fun nowMillis() = elapsed
        override fun dispatch(action: () -> Unit) = action()

        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val task = Task(elapsed + delayMillis, action)
            tasks.add(task)
            return AutoCloseable { task.cancelled = true }
        }

        fun advance(millis: Long) {
            val until = elapsed + millis
            while (true) {
                val next = tasks.filter { !it.cancelled && it.at <= until }.minByOrNull { it.at } ?: break
                tasks.remove(next)
                elapsed = next.at
                next.action()
            }
            elapsed = until
        }
    }

    private companion object {
        const val HELD_REQUEST_ID = "held-fixture-request"
        const val PREVIEW_CROP = "111-222-333"

        fun newApprovalKey() = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

        fun verifyAuditProof(proof: VerifiedApprovalProof, key: PublicKey): Boolean = Signature.getInstance("NONEwithECDSA").run {
            initVerify(key)
            update(proof.frameSha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            verify(proof.signature.bytes())
        }

        fun outcome(result: CompletableFuture<List<StepResult>>) = result.get(1, TimeUnit.SECONDS).single().outcome

        fun order(total: String) = ApprovalDetails.Order(listOf("Fixture mug"), total, "Pay on delivery", "Home")

        fun send(recipient: String) = ApprovalDetails.Send(listOf(recipient), emptyList(), emptyList(), "Fixture", "Hello")
    }
}
