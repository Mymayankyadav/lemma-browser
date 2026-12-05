// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.*
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI

class DriveRulePolicyTest {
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
}
