// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.SiteGroup
import java.net.URI

/** Focused regressions can run without a browser; the full trap test still consumes live B12 maps. */
object ClassifierSafetyCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() + "  https://shop.test: general\n") }
        val classifier = DriveClassifier({ SiteGroup.GENERAL })
        val policy = ClassifiedDrivePolicy(classifier, RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action, Preset.STANDARD),
                approvedInSetup = true)
        })
        TrapSuiteCheck.ordinaryOrderAndUnresolvedLinkRegressions(policy, classifier)
        TrapSuiteCheck.hostReadsWaitForReview(policy, URI("https://shop.test/product"))
        println("Ordinary order phrases, unresolved native links and guarded-read serialization passed")
    }
}
