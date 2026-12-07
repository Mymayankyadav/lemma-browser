// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.ApprovalRequest
import org.lemma.browser.agent.DriveApprovalMetadata
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.PreviewValueType
import org.lemma.browser.agent.RequestEndpoint
import org.lemma.browser.agent.RequestField
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalRequestCommitment
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.RuleScope
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SiteGroup
import java.net.URI

class ClassifiedDrivePolicyTest {
    @Test fun readOnlyBlocksNativeToggleClicksJustLikeCheck() {
        for (type in listOf("checkbox", "radio")) {
            for (path in listOf("/catalogue", "/cart")) {
                val fixture = ToggleFixture(Preset.READ_ONLY, type, path)
                assertEquals("$type $path click", StepPermission.Block,
                    fixture.policy.evaluate(fixture.context))
                assertEquals("$type $path Check", StepPermission.Block,
                    fixture.policy.evaluate(fixture.context.copy(step = DriveStep.Check(fixture.ref))))
                assertEquals(listOf(ActionClass.FIELD_EDIT, ActionClass.FIELD_EDIT), fixture.actions)
            }
        }
    }

    @Test fun standardAsksForNativeToggleClicksBeforeTheLocalEdit() {
        for (type in listOf("checkbox", "radio")) {
            for (path in listOf("/catalogue", "/cart")) {
                val fixture = ToggleFixture(Preset.STANDARD, type, path)
                val permission = fixture.policy.evaluate(fixture.context)
                assertTrue("$type $path must ask for the field edit", permission is StepPermission.Ask)
                permission as StepPermission.Ask
                assertFalse("A local toggle must be approved before it is clicked", permission.awaitRequest)
                assertFalse(permission.captureLiveWrite)
                assertNull(permission.expectedWrite)
                assertNull(permission.sessionKey)
                assertEquals(permission,
                    fixture.policy.evaluate(fixture.context.copy(step = DriveStep.Check(fixture.ref))))
                assertEquals(listOf(ActionClass.FIELD_EDIT, ActionClass.FIELD_EDIT), fixture.actions)
            }
        }
    }

    @Test fun nativeRangeAndFormResetUseTheFieldEditRule() {
        val controls = listOf(Triple("range", "slider", "Distance"), Triple("reset", "button", "Reset filters"))
        for ((type, role, label) in controls) {
            for (preset in listOf(Preset.READ_ONLY, Preset.STANDARD)) {
                val fixture = ToggleFixture(preset, type, "/catalogue", role, label)
                val expected = if (preset == Preset.READ_ONLY) StepPermission.Block else StepPermission.Ask()
                assertEquals(expected, fixture.policy.evaluate(fixture.context))
                assertEquals(listOf(ActionClass.FIELD_EDIT), fixture.actions)
            }
        }
    }

    @Test fun fieldClickCannotDiscardTheDeclaredWriteOrStageItBeforeConsent() {
        val write = RequestEndpoint("POST", URI("https://general.fixture.invalid/cart/add"))
        for (preset in listOf(Preset.READ_ONLY, Preset.STANDARD)) {
            val fixture = ToggleFixture(preset, "checkbox", "/cart", plannedWrite = write)
            assertEquals(StepPermission.Block, fixture.policy.evaluate(fixture.context))
        }
    }

    @Test fun eligiblePasskeyWriteCannotReplaceFieldConsent() {
        val request = ApprovalRequest("DELETE", URI("https://general.fixture.invalid/settings/account"),
            listOf(RequestField("account", "\"fixture-account\"", PreviewValueType.JSON_STRING)))
        val metadata = DriveApprovalMetadata(ApprovalDetails.Delete(listOf("Fixture account")), request)
        val fixture = ToggleFixture(Preset.STANDARD, "checkbox", "/catalogue", label = "Delete account", metadata = metadata,
            blockFieldEdits = true)
        val bound = fixture.context.copy(approvalStepId = "fixture-step", approvalRequestBinder = ApprovalRequestCommitment.Binder())
        val target = checkNotNull(bound.target)
        val button = target.copy(role = "button", type = "button")
        assertTrue(fixture.policy.evaluate(bound.copy(target = button)) is StepPermission.Passkey)
        assertEquals(StepPermission.Block, fixture.policy.evaluate(bound.copy(target = target.copy(name = "Include details"))))
        assertEquals(StepPermission.Block, fixture.policy.evaluate(bound))
    }

    private class ToggleFixture(
        preset: Preset, type: String, path: String, role: String = type, label: String = "Include this item",
        plannedWrite: RequestEndpoint? = null,
        metadata: DriveApprovalMetadata? = null,
        blockFieldEdits: Boolean = false,
    ) {
        val ref = ElementRef("123-456-789:1", "e1")
        val actions = mutableListOf<ActionClass>()
        private val defaults = RuleDefaults.bundled()
        val policy = ClassifiedDrivePolicy(DriveClassifier({ SiteGroup.GENERAL }), RuleEngine(defaults, passkeyEnabled = metadata != null),
            { origin, action ->
                actions += action
                val site = if (blockFieldEdits && action == ActionClass.FIELD_EDIT) {
                    ScopedRule("owner", origin, action, RuleScope.SITE, null, Decision.BLOCKED)
                } else null
                DriveRuleInputs(RuleRequest("owner", "phone", "session", defaults.revision,
                    origin, action, preset), site = site, approvedInSetup = true)
            }, expectedScriptWrite = { plannedWrite }, approvalMetadata = { metadata }, passkeyEnabled = metadata != null)
        private val target = StepTarget(ref, role, label, type, false, null, null,
            emptyList(), true, TargetRect(10f, 10f, 40f, 40f),
            displaySourceOrigin = "https://general.fixture.invalid")
        val context = StepContext(DriveStep.Click(ref), "t1",
            URI("https://general.fixture.invalid$path"), target = target)
    }
}
