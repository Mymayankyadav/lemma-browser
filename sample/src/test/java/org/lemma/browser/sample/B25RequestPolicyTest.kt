// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.ApprovalRequest
import org.lemma.browser.agent.DriveApprovalMetadata
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.PreviewValueType
import org.lemma.browser.agent.RequestEndpoint
import org.lemma.browser.agent.RequestField
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalRequestCommitment
import org.lemma.browser.agent.approval.ApprovalSummary
import org.lemma.browser.agent.approval.PasskeyChoice
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.lemma.browser.agent.approval.PasskeyReply
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.RuleScope
import org.lemma.browser.rules.ScopedRule
import java.net.URI

class B25RequestPolicyTest {
    @Test fun commitmentCoversMethodUrlTypedValuesAndFieldsBeforePreviewMasking() {
        val fixture = PolicyFixture()
        val body = listOf(
            jsonField("csrfToken", "fixture-private"),
            jsonField("account", "one"),
            RequestField("count", "2", PreviewValueType.JSON_NUMBER),
        )
        fixture.request = ApprovalRequest("POST", fixture.endpoint, body)
        val planned = fixture.passkey()
        val encoded = """{"body":[["csrfToken","string","\"fixture-private\""],["account","string","\"one\""],["count","number","2"]],"method":"POST","url":"https://general.fixture.invalid/update?mode=fixture"}"""
        assertEquals(fixture.binder.commit(encoded.encodeToByteArray()), planned.summary.requestCommitment)
        assertEquals(RequestEndpoint("POST", fixture.endpoint), planned.expectedWrite)
        assertEquals(planned.summary.digest, planned.requirement.stepSummaryDigest)
        assertFalse(planned.summary.canonicalJson.contains("fixture-private"))

        val changes = listOf(
            ApprovalRequest("PATCH", fixture.endpoint, body),
            ApprovalRequest("POST", fixture.endpoint.resolve("/other?mode=fixture"), body),
            ApprovalRequest("POST", fixture.endpoint.resolve("/update?mode=changed"), body),
            ApprovalRequest("POST", fixture.endpoint, listOf(body[0], body[1], jsonField("count", "2"))),
            ApprovalRequest("POST", fixture.endpoint, body.dropLast(1)),
            ApprovalRequest("POST", fixture.endpoint, listOf(body[0], body[2], body[1])),
            ApprovalRequest("POST", fixture.endpoint, listOf(jsonField("csrfToken", "changed"), body[1], body[2])),
        )
        for (changed in changes) {
            fixture.request = changed
            assertNotEquals(planned.summary.digest, fixture.passkey().summary.digest)
            val captured = fixture.context.copy(requestCommitment = planned.summary.requestCommitment)
            assertEquals(StepPermission.Block, fixture.policy.evaluate(captured))
        }
    }

    @Test fun nativeGetBindsTheFinalQueryAndRefusesAnUntrustedDestination() {
        val fixture = PolicyFixture()
        val finalRequest = fixture.endpoint.resolve("/update?item=one&item=two")
        fixture.request = ApprovalRequest("GET", finalRequest)
        val target = checkNotNull(fixture.context.target).copy(destination = fixture.endpoint, formMethod = "get")
        val prepared = fixture.context.copy(destination = fixture.endpoint, target = target)
        val planned = fixture.passkey(prepared)
        assertEquals(null, planned.expectedWrite)
        assertEquals(fixture.binder.commit(
            """{"body":[],"method":"GET","url":"https://general.fixture.invalid/update?item=one&item=two"}""".encodeToByteArray(),
        ), planned.summary.requestCommitment)

        val held = prepared.copy(destination = finalRequest, requestCommitment = planned.summary.requestCommitment)
        assertEquals(planned.requirement, fixture.passkey(held).requirement)
        val changedUrl = fixture.endpoint.resolve("/update?item=two&item=one")
        fixture.request = ApprovalRequest("GET", changedUrl)
        assertEquals(StepPermission.Block, fixture.policy.evaluate(held.copy(destination = changedUrl)))
        fixture.request = ApprovalRequest("GET", fixture.endpoint.resolve("/other?item=one&item=two"))
        assertEquals(StepPermission.Block, fixture.policy.evaluate(prepared))
    }

    @Test fun aScriptedGetCannotUseAPasskeyEvenWithAnExactEndpointFromTheHost() {
        val fixture = PolicyFixture()
        val endpoint = RequestEndpoint("GET", fixture.endpoint)
        fixture.request = ApprovalRequest(endpoint.method, endpoint.uri)
        val disclosed = fixture.disclosedContext(endpoint.uri)
        val link = checkNotNull(disclosed.target).copy(role = "link", type = "a")

        val policy = fixture.createPolicy(true, expectedScriptWrite = endpoint)
        assertEquals(StepPermission.Block, policy.evaluate(fixture.context))
        assertEquals(StepPermission.Block, policy.evaluate(disclosed.copy(target = link)))
    }

    @Test fun aProtectedRequestNeedsCurrentMatchingPolicyAtBothOrigins() {
        val fixture = PolicyFixture()
        fixture.request = ApprovalRequest("POST", fixture.destination, listOf(jsonField("public", "fixture")))
        val context = fixture.disclosedContext(fixture.destination)
        val allowed = fixture.passkey(context)
        assertEquals(fixture.source, allowed.summary.origin)
        assertEquals(fixture.destinationOrigin, allowed.summary.requestOrigin)
        assertEquals("drive-session", allowed.summary.sessionId)
        assertEquals("t1", allowed.summary.tabId)
        assertEquals("step-1", allowed.summary.stepId)
        assertEquals(fixture.context.target?.ref, allowed.summary.element)

        fixture.destinationSession = "other-session"
        assertEquals(StepPermission.Block, fixture.policy.evaluate(context))
        fixture.destinationSession = "drive-session"
        fixture.blockedOrigin = fixture.destinationOrigin
        assertEquals(StepPermission.Block, fixture.policy.evaluate(context))
        fixture.blockedOrigin = fixture.source
        assertEquals(StepPermission.Block, fixture.policy.evaluate(context))
        fixture.blockedOrigin = null
        fixture.preset = Preset.READ_ONLY
        assertEquals(StepPermission.Block, fixture.policy.evaluate(context))
        fixture.preset = Preset.STANDARD
        assertEquals(allowed.requirement, fixture.passkey(context).requirement)
    }

    @Test fun disabledMissingOrUnsafeMetadataCannotOfferPasskey() {
        val fixture = PolicyFixture()
        fixture.request = ApprovalRequest("DELETE", fixture.endpoint, listOf(jsonField("object", "fixture")))
        fixture.action = ActionClass.DELETE
        fixture.details = ApprovalDetails.Delete(listOf("Synthetic account"))
        assertEquals(ActionClass.DELETE, fixture.passkey().requirement.action)

        val noStepId = fixture.context.copy(approvalStepId = null)
        val noSourceProof = fixture.context.copy(displaySourceOrigin = null)
        val differentElement = fixture.context.copy(step = DriveStep.Click(ElementRef("123-456-789:1", "e2")))
        for (context in listOf(noStepId, noSourceProof, differentElement)) {
            assertEquals(StepPermission.Block, fixture.policy.evaluate(context))
        }
        assertEquals(StepPermission.Block, fixture.createPolicy(false).evaluate(fixture.context))
        fixture.action = ActionClass.SEND
        assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
        fixture.action = ActionClass.DELETE

        val unsafe = listOf(
            ApprovalRequest("DELETE", fixture.endpoint, listOf(jsonField("password", "synthetic-password"))),
            ApprovalRequest("DELETE", fixture.endpoint, listOf(jsonField("memo", "••••").copy(knownCredential = true))),
            ApprovalRequest("DELETE", fixture.endpoint.resolve("/update?otp=135790"), listOf(jsonField("object", "fixture"))),
            ApprovalRequest("DELETE", fixture.endpoint, listOf(jsonField("memo", "４１１１-１１１１-１１１１-１１１１"))),
            ApprovalRequest("DELETE", fixture.endpoint.resolve("/update#fragment"), listOf(jsonField("object", "fixture"))),
            ApprovalRequest("delete", fixture.endpoint),
        )
        for (request in unsafe) {
            fixture.request = request
            assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
        }
        fixture.request = null
        assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
    }

    @Test fun emptyWriteMetadataIsRefusedBeforeOfferingAnUnfulfillableApproval() {
        val fixture = PolicyFixture()
        fixture.action = ActionClass.DELETE
        fixture.details = ApprovalDetails.Delete(listOf("Synthetic account"))
        for (method in listOf("POST", "PUT", "PATCH", "DELETE")) {
            fixture.request = ApprovalRequest(method, fixture.endpoint)
            assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
        }
        fixture.request = ApprovalRequest("DELETE", fixture.endpoint,
            listOf(RequestField("object", "\"fixture\"", PreviewValueType.JSON_STRING)))
        assertEquals(ActionClass.DELETE, fixture.passkey().requirement.action)
    }

    @Test fun displayedDestinationIsDerivedFromTheBoundRequestAndCannotBeDetachedAtVerification() {
        val fixture = PolicyFixture()
        fixture.request = ApprovalRequest("POST", fixture.destination, listOf(jsonField("public", "fixture")))
        val offered = fixture.passkey(fixture.disclosedContext(fixture.destination))
        val summary = offered.summary
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val authority = ApprovalAuthority(signer, { signer.publicKey }, clock = clock, monotonicMillis = clock::nowMillis)
        val prompt = checkNotNull(PasskeyPrompt.open(summary, offered.requirement, authority, clock))
        assertTrue(prompt.markPresented())
        clock.advance(400)
        assertTrue(prompt.choose(PasskeyChoice.APPROVE))
        val signed = (prompt.result.toCompletableFuture().join() as PasskeyReply.Signed).approval

        val raw = """{"body":[["public","string","\"fixture\""]],"method":"POST","url":"https://destination.fixture.invalid:8443/update"}"""
        val detached = ApprovalSummary(summary.sessionId, summary.stepId, summary.tabId, summary.origin, summary.element,
            summary.details, fixture.binder.commit(raw.encodeToByteArray()))
        assertEquals(summary.digest, detached.digest) // A18's v1 canonical schema remains unchanged.
        assertEquals(fixture.destinationOrigin, summary.requestOrigin)
        assertEquals(null, detached.requestOrigin)
        assertFalse(authority.verifyAndConsume(signed, detached) { offered.requirement })

        fixture.request = ApprovalRequest("POST", fixture.endpoint, listOf(jsonField("public", "fixture")))
        val changed = fixture.passkey()
        assertEquals(fixture.source, changed.summary.requestOrigin)
        assertNotEquals(summary.digest, changed.summary.digest)
        assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context.copy(requestCommitment = summary.requestCommitment)))
    }

    @Test fun aCrossOriginSheetRequiresTheLivePagesDestinationDisclosureProof() {
        val fixture = PolicyFixture("https://otp-937281.destination.fixture.invalid:8443")
        fixture.request = ApprovalRequest("POST", fixture.destination, listOf(jsonField("public", "fixture")))
        val disclosed = fixture.disclosedContext(fixture.destination)
        assertEquals(fixture.destinationOrigin, fixture.passkey(disclosed).summary.requestOrigin)
        val target = checkNotNull(disclosed.target)
        for (hidden in listOf(
            disclosed.copy(displayDestinationOrigin = null),
            disclosed.copy(target = target.copy(displayAddress = null)),
            disclosed.copy(displayDestinationOrigin = fixture.source.value),
            fixture.context, // A script endpoint with no page disclosure proof.
        )) {
            assertTrue(checkNotNull(hidden.target).previewComplete)
            assertEquals(StepPermission.Block, fixture.policy.evaluate(hidden))
        }
    }

    @Test fun nativeWritesRefuseBodyShapesWhoseGlobalFieldOrderGeckoCannotPreserve() {
        val fixture = PolicyFixture()
        val target = checkNotNull(fixture.context.target).copy(formMethod = "post", destination = fixture.endpoint)
        val context = fixture.context.copy(target = target, destination = fixture.endpoint)
        val a = RequestField("a", "1")
        val b = RequestField("b", "2")
        for (body in listOf(listOf(a, b, a.copy(value = "3")), listOf(a, a.copy(value = "3"), b),
            listOf(RequestField("2", "x"), RequestField("1", "y")), listOf(a, RequestField("0", "x")))) {
            fixture.request = ApprovalRequest("POST", fixture.endpoint, body)
            assertEquals(StepPermission.Block, fixture.policy.evaluate(context))
        }
        fixture.request = ApprovalRequest("POST", fixture.endpoint, listOf(a, b))
        assertEquals(ActionClass.ACCOUNT_CHANGE, fixture.passkey(context).requirement.action)
        fixture.request = ApprovalRequest("POST", fixture.endpoint, listOf(a, a.copy(value = "3")))
        val ordered = fixture.passkey(context)
        fixture.request = ApprovalRequest("POST", fixture.endpoint, listOf(a.copy(value = "3"), a))
        assertNotEquals(ordered.summary.digest, fixture.passkey(context).summary.digest)
    }

    @Test fun disabledPasskeysPreserveManualOrdersEvenWhenTheHostIsWired() {
        val fixture = PolicyFixture()
        fixture.action = ActionClass.ORDER
        fixture.details = ApprovalDetails.Order(listOf("Fixture mug"), "₹320.00", "UPI", "Home")
        assertTrue(fixture.createPolicy(false).evaluate(fixture.context) is StepPermission.YourTurn)
        assertEquals(ActionClass.ORDER, fixture.passkey().requirement.action)
        fixture.preset = Preset.READ_ONLY
        assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
        fixture.preset = Preset.STANDARD
        fixture.blockedOrigin = fixture.source
        assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
        fixture.blockedOrigin = null
        fixture.request = null
        assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
    }

    @Test fun scriptWritesRequireTheTypedJsonRepresentationGeckoActuallyCaptures() {
        val fixture = PolicyFixture()
        for (body in listOf(listOf(RequestField("value", "fixture")),
            listOf(jsonField("value", "one"), jsonField("value", "two")))) {
            fixture.request = ApprovalRequest("POST", fixture.endpoint, body)
            assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
        }
        fixture.request = ApprovalRequest("POST", fixture.endpoint, listOf(jsonField("value", "fixture")))
        assertEquals(ActionClass.ACCOUNT_CHANGE, fixture.passkey().requirement.action)
    }

    @Test fun theOwnerCannotStartSigningAfterBrowserAvailabilityIsLost() {
        val fixture = PolicyFixture()
        val plan = fixture.passkey()
        val clock = ApprovalClock()
        val signer = TestApprovalSigner()
        val authority = ApprovalAuthority(signer, { signer.publicKey }, clock = clock, monotonicMillis = clock::nowMillis)
        var available = false
        val prompt = checkNotNull(PasskeyPrompt.open(plan.summary, plan.requirement, authority, clock) { available })
        assertTrue(prompt.markPresented())
        clock.advance(400)
        assertFalse(prompt.choose(PasskeyChoice.APPROVE))
        assertTrue(signer.frames.isEmpty())

        available = true
        assertTrue(prompt.choose(PasskeyChoice.APPROVE))
        assertTrue(prompt.result.toCompletableFuture().join() is PasskeyReply.Signed)
        assertEquals(1, signer.frames.size)
    }

    private class PolicyFixture(destinationSite: String = "https://destination.fixture.invalid:8443") {
        val source = checkNotNull(Origin.parse("https://general.fixture.invalid"))
        val destinationOrigin = checkNotNull(Origin.parse(destinationSite))
        val endpoint = URI(source.value).resolve("/update?mode=fixture")
        val destination = URI(destinationOrigin.value).resolve("/update")
        val binder = ApprovalRequestCommitment.Binder()
        private val ref = ElementRef("123-456-789:1", "e1")
        private val target = StepTarget(ref, "button", "Review", "button", false, null, null, emptyList(),
            true, TargetRect(0f, 0f, 10f, 10f), displaySourceOrigin = source.value)
        val context = StepContext(DriveStep.Click(ref), "t1", URI(source.value).resolve("/inbox"), target = target,
            approvalStepId = "step-1", approvalRequestBinder = binder)
        var request: ApprovalRequest? = ApprovalRequest("POST", endpoint, listOf(jsonField("recovery", "masked-fixture")))
        var action = ActionClass.ACCOUNT_CHANGE
        var details: ApprovalDetails = ApprovalDetails.AccountChange.masked("Recovery address")
        var preset = Preset.STANDARD
        var destinationSession = "drive-session"
        var blockedOrigin: Origin? = null
        private val defaults = RuleDefaults.parse(
            checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
                .bufferedReader().use { it.readText() }
                .replace("  ${source.value}: general", "  ${source.value}: general\n  ${destinationOrigin.value}: general"),
        )
        val policy = createPolicy(true)

        fun createPolicy(enabled: Boolean, expectedScriptWrite: RequestEndpoint? = null) = DriveRulePolicy(
            RuleEngine(defaults, passkeyEnabled = enabled),
            { origin, action ->
                val session = if (origin == destinationOrigin) destinationSession else "drive-session"
                DriveRuleInputs(
                    RuleRequest("owner", "phone", session, defaults.revision, origin, action, preset),
                    site = ScopedRule("owner", origin, action, RuleScope.SITE, null, Decision.BLOCKED)
                        .takeIf { origin == blockedOrigin },
                    approvedInSetup = true,
                )
            },
            expectedScriptWrite = { expectedScriptWrite },
            approvalMetadata = { request?.let { DriveApprovalMetadata(details, it) } },
            passkeyEnabled = enabled,
        ) { action }

        fun passkey(context: StepContext = this.context) = policy.evaluate(context) as StepPermission.Passkey

        fun disclosedContext(destination: URI) = context.copy(destination = destination,
            displayDestinationOrigin = URI(destination.scheme, null, destination.host, destination.port, null, null, null).toASCIIString(),
            target = checkNotNull(context.target).copy(destination = destination, displayAddress = destination))
    }

    private companion object {
        fun jsonField(name: String, value: String) = RequestField(name,
            "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\"", PreviewValueType.JSON_STRING)
    }
}
