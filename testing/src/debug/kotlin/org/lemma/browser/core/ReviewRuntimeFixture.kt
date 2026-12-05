// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.ReviewPageCheck
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Connects the classified runner to the loopback page that contains only inert test controls. */
object ReviewRuntimeFixture {
    const val PAGE = "http://127.0.0.1:8765/bf4-review.html"
    private val loopback = URI(PAGE)
    private val fixturePolicyPage = URI("https://general.fixture.invalid/bf4-review.html")
    private val fixtureButtons = setOf("Open summary", "Mark fixture")

    fun runner(browser: GeckoDriveBrowser, audit: DriveAudit): ClassifiedStepRunner {
        val defaults = RuleDefaults.bundled()
        val classifier = DriveClassifier()
        val policy = ClassifiedDrivePolicy(classifier, RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, origin,
                action, Preset.STANDARD), approvedInSetup = true)
        })
        val loopbackPolicy = DrivePolicy { context ->
            if (context.page == loopback && (context.step.kind == StepKind.READ_MAP || fixtureClick(context))) {
                // Evaluate the synthetic site rule while Gecko stays on an HTTP loopback fixture.
                policy.evaluate(context.copy(page = fixturePolicyPage))
            } else StepPermission.Block
        }
        val fixtureLease = object : GuardLease {
            override fun finish() = CompletableFuture.completedFuture(true)
            override fun cancel() = Unit
        }
        val review = ReviewPageCheck(classifier)
        return ClassifiedStepRunner(browser, loopbackPolicy,
            { context -> CompletableFuture.completedFuture(fixtureLease.takeIf { fixtureClick(context) }) },
            audit, AndroidDriveScheduler(), { canRead -> review.examine(browser, canRead) }, {}, {})
    }

    private fun fixtureClick(context: StepContext): Boolean = context.page == loopback && context.destination == null &&
        context.step.kind == StepKind.CLICK && context.target?.let { target ->
            target.role == "button" && target.name in fixtureButtons && target.destination == null && target.formMethod == null
        } == true
}
