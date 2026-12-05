// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest

object GuardRuleCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        val origin = checkNotNull(Origin.parse("https://general.fixture.invalid"))
        val request = RuleRequest("owner", "phone", "drive", "a".repeat(64), origin, ActionClass.READ, Preset.STANDARD)
        val rules = RuleDefaults.bundled()
        val policy = DrivePolicy(RuleEngine(rules), request)
        val start = System.nanoTime()
        check(policy.evaluate(origin.value, origin.value, "form.submit") == Decision.ASK_EVERY_TIME)
        check(policy.evaluate(origin.value, origin.value, "order") == Decision.BLOCKED)
        check(policy.evaluate(origin.value, origin.value, "send") == Decision.BLOCKED)
        check(policy.evaluate(origin.value, origin.value, "account.create") == Decision.BLOCKED)
        check(policy.evaluate(null, origin.value, "form.submit") == Decision.BLOCKED)
        check(policy.evaluate(origin.value, "https://elsewhere.fixture.invalid", "form.submit") == Decision.BLOCKED)
        val elapsed = (System.nanoTime() - start) / 1_000_000L
        check(elapsed < 600L)
        println("B13 Kotlin guard-to-rule decisions passed in ${elapsed}ms")
    }
}
