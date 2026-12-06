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
        val ref = ElementRef("123-456-789:1", "e1")
        val defaults = RuleDefaults.bundled()
        val evaluated = mutableListOf<ActionClass>()
        val policy = DriveRulePolicy(RuleEngine(defaults, passkeyEnabled = true), { origin, action ->
            evaluated.add(action)
            DriveRuleInputs(RuleRequest("owner", "phone", "session", defaults.revision, origin, action, Preset.STANDARD))
        }) { ActionClass.SEND }
        val destination = page.resolve("/fixture")
        val target = StepTarget(ref, "button", "Send fixture", "submit", false, destination, "post", emptyList(),
            true, TargetRect(0f, 0f, 20f, 20f))
        assertEquals(StepPermission.Block, policy.evaluate(StepContext(DriveStep.Click(ref), "t1", page, destination, target)))
        assertEquals(listOf(ActionClass.SEND), evaluated)
    }
}
