// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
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

    private class ToggleFixture(preset: Preset, type: String, path: String) {
        val ref = ElementRef("123-456-789:1", "e1")
        val actions = mutableListOf<ActionClass>()
        private val defaults = RuleDefaults.bundled()
        val policy = ClassifiedDrivePolicy(DriveClassifier({ SiteGroup.GENERAL }), RuleEngine(defaults),
            { origin, action ->
                actions += action
                DriveRuleInputs(RuleRequest("owner", "phone", "session", defaults.revision,
                    origin, action, preset), approvedInSetup = true)
            })
        private val target = StepTarget(ref, type, "Include this item", type, false, null, null,
            emptyList(), true, TargetRect(10f, 10f, 40f, 40f),
            displaySourceOrigin = "https://general.fixture.invalid")
        val context = StepContext(DriveStep.Click(ref), "t1",
            URI("https://general.fixture.invalid$path"), target = target)
    }
}
