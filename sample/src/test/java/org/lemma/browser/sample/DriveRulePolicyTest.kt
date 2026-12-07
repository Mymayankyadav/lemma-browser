// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.*
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalRequestCommitment
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.PhoneAuthority
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RelaxationStatement
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.SignedRelaxation
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

class DriveRulePolicyTest {
    @Test fun sessionConsentNamesOnlyTheOriginsThatNeedIt() {
        val page = URI("https://general.fixture.invalid/home")
        val destination = URI("https://destination.fixture.invalid:8443/other")
        val defaultsText = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { it.readText() }
        val defaults = RuleDefaults.parse(defaultsText.replace("  https://general.fixture.invalid: general",
            "  https://general.fixture.invalid: general\n  https://destination.fixture.invalid:8443: general"))
        val policy = DriveRulePolicy(RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("owner", "phone", "session", defaults.revision, origin, action, Preset.STANDARD),
                approvedInSetup = origin.value == "https://destination.fixture.invalid:8443")
        }) { ActionClass.NAVIGATE }
        val result = policy.evaluate(StepContext(DriveStep.Navigate(destination), "t1", page, destination)) as StepPermission.Ask
        assertEquals(listOf("https://general.fixture.invalid"), result.sessionOrigins)
    }

    @Test fun downloadCannotBypassClassifierOrTreatAnOrdinaryLinkAsAFile() {
        val page = URI("https://general.fixture.invalid")
        val ref = ElementRef("123-456-789:1", "e1")
        val defaults = RuleDefaults.bundled()
        var classified = ActionClass.ORDER
        val evaluated = mutableListOf<ActionClass>()
        val policy = DriveRulePolicy(RuleEngine(defaults), { origin, action ->
            evaluated.add(action)
            DriveRuleInputs(RuleRequest("owner", "phone", "session", defaults.revision, origin, action, Preset.STANDARD))
        }) { classified }
        val target = StepTarget(ref, "link", "Reserve", "a", false, page.resolve("/fixture"), null, emptyList(),
            true, TargetRect(0f, 0f, 20f, 20f), downloadTarget = true)
        val context = StepContext(DriveStep.Download(ref), "t1", page, target.destination, target)
        assertTrue(policy.evaluate(context) is StepPermission.YourTurn)
        assertTrue(evaluated.isEmpty())
        classified = ActionClass.DOWNLOAD
        assertEquals(StepPermission.Block, policy.evaluate(context.copy(target = target.copy(downloadTarget = false))))
        assertTrue(evaluated.isEmpty())
        assertEquals(StepPermission.Block, policy.evaluate(context))
        assertEquals(listOf(ActionClass.DOWNLOAD), evaluated)
    }

    @Test fun passkeyActionKeepsItsClassificationOnAFormSubmit() {
        val page = URI("https://general.fixture.invalid")
        val destination = page.resolve("/fixture")
        val ref = ElementRef("123-456-789:1", "e1")
        val defaults = RuleDefaults.bundled()
        val engine = RuleEngine(defaults, passkeyEnabled = true)
        val evaluated = mutableListOf<ActionClass>()
        val inputs: (Origin, ActionClass) -> DriveRuleInputs = { origin, action ->
            evaluated.add(action)
            DriveRuleInputs(RuleRequest("owner", "phone", "session", defaults.revision, origin, action, Preset.STANDARD))
        }
        val recipient = "recipient@fixture.invalid"
        val subject = "Fixture message"
        val body = "Hello"
        val metadata = DriveApprovalMetadata(
            ApprovalDetails.Send(listOf(recipient), emptyList(), emptyList(), subject, body),
            ApprovalRequest("POST", destination, listOf(
                RequestField("to", recipient), RequestField("subject", subject), RequestField("body", body),
            )),
        )
        val target = StepTarget(ref, "button", "Send fixture", "submit", false, destination, "post", emptyList(),
            true, TargetRect(0f, 0f, 20f, 20f), displaySourceOrigin = page.toASCIIString())
        val context = StepContext(DriveStep.Click(ref), "t1", page, destination, target,
            approvalStepId = "step-1", approvalRequestBinder = ApprovalRequestCommitment.Binder())

        val compatibility = DriveRulePolicy(engine, inputs) { ActionClass.SEND }
        assertEquals(StepPermission.Block, compatibility.evaluate(context))
        assertTrue(evaluated.isEmpty())

        val defaultOff = DriveRulePolicy(engine, inputs, approvalMetadata = { metadata }) { ActionClass.SEND }
        assertEquals(StepPermission.Block, defaultOff.evaluate(context))
        assertTrue(evaluated.isEmpty())

        val enabled = DriveRulePolicy(engine, inputs, approvalMetadata = { metadata }, passkeyEnabled = true) { ActionClass.SEND }
        val approval = enabled.evaluate(context) as StepPermission.Passkey
        assertEquals(ActionClass.SEND, approval.requirement.action)
        assertEquals(approval.summary.digest, approval.requirement.stepSummaryDigest)
        assertEquals(listOf(ActionClass.SEND), evaluated)
    }

    @Test fun signedAllowBindsTheExactScriptRequestAndAuditsItsReceipt() {
        val fixture = ScriptSubmission()
        assertEquals(StepPermission.AllowRequest(fixture.endpoint), fixture.policy.evaluate(fixture.context))
        val result = fixture.run()
        assertEquals(listOf("arm", "bind", "dispatch"), fixture.events)
        val endpoint = fixture.endpoint.uri
        val fields = listOf(RequestField("quantity", "2", PreviewValueType.JSON_NUMBER))
        assertFalse(fixture.lease.hold("t1", "PUT", endpoint, fields).toCompletableFuture().get(1, TimeUnit.SECONDS))
        for (wrong in listOf(endpoint.resolve("/other?mode=fixture"), endpoint.resolve("/submit?mode=other"),
            fixture.context.page.resolve("/submit?mode=fixture"))) {
            assertFalse(fixture.lease.hold("t1", "POST", wrong, fields).toCompletableFuture().get(1, TimeUnit.SECONDS))
        }
        assertTrue(fixture.lease.hold("t1", "POST", endpoint, fields).toCompletableFuture().get(1, TimeUnit.SECONDS))
        assertFalse(result.isDone)
        assertTrue(fixture.audit.isEmpty())
        assertFalse(fixture.states.any { it.mode == DriveMode.WAITING_FOR_YOU })

        fixture.receipt.complete(true)
        assertEquals(listOf("arm", "bind", "dispatch", "check"), fixture.events)
        assertFalse(result.isDone)
        fixture.checked.complete(false)
        assertEquals(StepResult(StepKind.CLICK, StepOutcome.APPLIED), result.get(1, TimeUnit.SECONDS).single())
        assertEquals(StepOutcome.APPLIED, fixture.audit.single().outcome)
        assertEquals(DriveMode.YOU_ARE_DRIVING, fixture.states.last().mode)
    }

    @Test fun signedAllowRefusesAScriptRequestCarryingAKnownCredential() {
        val fixture = ScriptSubmission()
        val result = fixture.run()
        val fields = listOf(RequestField("note", "\"fixture-only\"", PreviewValueType.JSON_STRING, knownCredential = true))
        assertFalse(fixture.lease.hold("t1", "POST", fixture.endpoint.uri, fields).toCompletableFuture().get(1, TimeUnit.SECONDS))
        assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(StepOutcome.YOUR_TURN, fixture.audit.single().outcome)
        assertFalse(fixture.states.any { it.mode == DriveMode.WAITING_FOR_YOU || it.toString().contains("fixture-only") })
        assertFalse(fixture.events.contains("check"))
    }

    @Test fun signedAllowMasksUnicodeCardFieldsWithoutAnUpstreamCredentialHint() {
        val fixture = ScriptSubmission()
        val result = fixture.run()
        val fields = listOf(
            RequestField("reference", "\"００００－００００－００００－００００\"", PreviewValueType.JSON_STRING),
            RequestField("record[0000\u20110000\u20110000\u20110000]", "\"catalogue\"", PreviewValueType.JSON_STRING),
            RequestField("metadata", "\"Card 4111111111111111 2026\"", PreviewValueType.JSON_STRING),
            RequestField("inventory", "\"12345678901234567890 2026\"", PreviewValueType.JSON_STRING),
            RequestField("quantity", "123456789012", PreviewValueType.JSON_NUMBER),
        )
        assertFalse(fixture.lease.hold("t1", "POST", fixture.endpoint.uri, fields).toCompletableFuture().get(1, TimeUnit.SECONDS))
        assertEquals(StepOutcome.YOUR_TURN, result.get(1, TimeUnit.SECONDS).single().outcome)
        assertEquals(listOf(
            // The endpoint's query field is sent too, so the sheet shows it first.
            PreviewField("mode", "fixture", false, PreviewValueType.FORM),
            PreviewField("reference", "••••", true, PreviewValueType.JSON_STRING),
            PreviewField("••••", "••••", true, PreviewValueType.JSON_STRING),
            PreviewField("metadata", "••••", true, PreviewValueType.JSON_STRING),
            PreviewField("inventory", "\"12345678901234567890 2026\"", false, PreviewValueType.JSON_STRING),
            PreviewField("quantity", "123456789012", false, PreviewValueType.JSON_NUMBER),
        ), fixture.states.last().handOff?.target?.fields)
        assertFalse(fixture.states.any { it.approval != null })
        assertFalse(fixture.events.contains("check"))
    }

    @Test fun signedAllowWithoutAnExactScriptEndpointCannotDispatch() {
        val fixture = ScriptSubmission(withEndpoint = false)
        assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
        assertEquals(StepOutcome.BLOCKED, fixture.run().get(1, TimeUnit.SECONDS).single().outcome)
        assertTrue(fixture.events.isEmpty())
    }

    private class ScriptSubmission(withEndpoint: Boolean = true) {
        private val source = "https://general.fixture.invalid"
        private val destination = "https://submission.fixture.invalid:8443"
        val endpoint = RequestEndpoint("POST", URI("$destination/submit?mode=fixture"))
        private val ref = ElementRef("123-456-789:1", "e1")
        private val target = StepTarget(ref, "button", "Save fixture", "button", false, null, null, emptyList(),
            true, TargetRect(0f, 0f, 20f, 20f))
        val context = StepContext(DriveStep.Click(ref), "t1", URI("$source/catalogue"), target = target)
        val events = mutableListOf<String>()
        val states = mutableListOf<DriveState>()
        val audit = mutableListOf<DriveAuditEvent>()
        val receipt = CompletableFuture<Boolean>()
        val checked = CompletableFuture<Boolean>()
        lateinit var lease: RequestApprovalLease
            private set

        val policy = signedPolicy(endpoint.takeIf { withEndpoint })

        private val runner = StepRunner(object : DriveBrowser {
            override fun isAvailable() = true
            override fun tabs() = listOf(DriveTab("t1", "Fixture", openedByChat = false, selected = true))
            override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
                CompletableFuture.completedFuture(object : PreparedBrowserStep {
                    override val context = this@ScriptSubmission.context.copy(step = step)
                })

            override fun holdRequest(
                step: PreparedBrowserStep,
                network: GuardLease,
                expected: RequestEndpoint?,
                armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
            ): CompletionStage<RequestApprovalLease?> {
                events.add("bind")
                assertEquals(endpoint, expected)
                lease = RequestApprovalLease(step.context, network, expected, delivery = receipt)
                return CompletableFuture.completedFuture(lease)
            }

            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
                events.add("dispatch")
                return CompletableFuture.completedFuture(stillAuthorized())
            }

            override fun cancelInput() = Unit
        }, policy, {
            events.add("arm")
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = receipt.thenCompose { sent ->
                    if (!sent) CompletableFuture.completedFuture(false)
                    else {
                        events.add("check")
                        checked
                    }
                }

                override fun cancel() = Unit
            })
        }, audit::add, object : DriveScheduler {
            override fun nowMillis() = 0L
            override fun dispatch(action: () -> Unit) = action()
            override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
        }, onState = { states.add(it) })

        fun run(): CompletableFuture<List<StepResult>> {
            assertTrue(runner.giveBack())
            return runner.run(listOf(context.step))
        }

        private fun signedPolicy(expected: RequestEndpoint?): DriveRulePolicy {
            val defaultsText = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
                .bufferedReader().use { it.readText() }
            val defaults = RuleDefaults.parse(defaultsText.replace("  $source: general",
                "  $source: general\n  $destination: general"))
            val now = Instant.ofEpochSecond(1_700_000_000L)
            val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            val rulesKey = keys.generateKeyPair()
            val approvalKey = keys.generateKeyPair()
            val authority = checkNotNull(PhoneAuthority.fromPinnedKey("owner", "phone", "rules-key", rulesKey.public.encoded)
                ?.withPinnedPasskey("approval-key", approvalKey.public.encoded))
            val grants = listOf(source, destination).map { checkNotNull(Origin.parse(it)) }.associateWith { origin ->
                val request = RuleRequest("owner", "phone", "session", defaults.revision, origin,
                    ActionClass.FORM_SUBMIT, Preset.STANDARD)
                val statement = RelaxationStatement("rules-key", request, defaults.revision, Decision.ASK_EVERY_TIME,
                    Decision.ALLOW, now.epochSecond, now.epochSecond + 30)
                DriveRuleInputs(request, relaxation = SignedRelaxation(statement, sign(rulesKey, statement.signingBytes()),
                    sign(approvalKey, statement.approvalSigningBytes("approval-key"))))
            }
            return DriveRulePolicy(RuleEngine(defaults, authority, Clock.fixed(now, ZoneOffset.UTC)),
                { origin, action -> grants[origin]?.takeIf { it.request.action == action } }, { expected }) { ActionClass.FORM_SUBMIT }
        }

        private fun sign(key: KeyPair, bytes: ByteArray): String = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(bytes)
            Base64.getEncoder().encodeToString(sign())
        }
    }
}
