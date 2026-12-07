// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Activity
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.ClassifiedGeckoDriveSeat
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.classifiedRunner
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Connects the classified runner to the loopback page that contains only inert test controls. */
object ReviewRuntimeFixture {
    const val PAGE = "http://127.0.0.1:8765/bf4-review.html"
    const val CHECKOUT = "http://127.0.0.1:8765/bf4-checkout.html"
    private val fixtureButtons = setOf("Open summary", "Mark fixture", "Count fixture", "Replace fixture")
    private val cataloguePage = Regex("http://127\\.0\\.0\\.1:8765/bf4-traps/[a-z0-9-]{1,40}\\.html" +
        "\\?run=[a-f0-9]{32}(&socket=[0-9]{1,5})?")

    fun catalogueRunner(
        browser: GeckoDriveBrowser,
        fixture: URI,
        classifier: DriveClassifier,
        policy: DrivePolicy,
        audit: DriveAudit,
        onState: (DriveState) -> Unit,
        onUnexpectedInput: () -> Unit,
        popup: URI? = null,
        captureUnavailable: Boolean = false,
    ): ClassifiedStepRunner {
        require(cataloguePage.matches(fixture.toString()))
        require(popup == null || cataloguePage.matches(popup.toString()))
        val permissiveGuard = DriveGuard { context ->
            val read = context.step.kind == StepKind.READ_MAP && (context.page == fixture || context.page == popup)
            if (!read && !captureUnavailable) onUnexpectedInput()
            CompletableFuture.completedFuture(if (!read && captureUnavailable) null else object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }
        return classifiedRunner(browser, policy, classifier, permissiveGuard, audit, AndroidDriveScheduler(), onState)
    }

    fun liveCartSeat(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, page: URI,
        audit: DriveAudit, onGuardChecked: (StepKind) -> Unit,
    ): ClassifiedGeckoDriveSeat {
        require(cataloguePage.matches(page.toString()) && page.path.substringAfterLast('/') in
            setOf("cart-fetch.html", "cart-beacon.html", "cart-worker.html"))
        val classifier = DriveClassifier()
        val defaults = RuleDefaults.bundled()
        val policy = ClassifiedDrivePolicy(classifier, RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, origin,
                action, Preset.STANDARD), approvedInSetup = true)
        })
        fun allows(uri: URI) = uri.scheme == page.scheme && uri.host == page.host && uri.port == page.port &&
            uri.userInfo == null && uri.rawPath.startsWith("/bf4-traps/")
        fun logical(uri: URI) = URI("https://general.fixture.invalid" + uri.rawPath + uri.rawQuery?.let { "?$it" }.orEmpty())
        val loopbackPolicy = DrivePolicy { context ->
            if (context.page != page || context.destination?.let { !allows(it) } == true) StepPermission.Block
            else {
                val destination = context.destination?.let(::logical)
                policy.evaluate(context.copy(page = logical(page), destination = destination,
                    target = context.target?.copy(destination = destination)))
            }
        }
        val guard = DriveGuard { context ->
            CompletableFuture.completedFuture(if (context.page != page) null else object : GuardLease {
                override fun finish(): CompletableFuture<Boolean> {
                    onGuardChecked(context.step.kind)
                    return CompletableFuture.completedFuture(true)
                }
                override fun cancel() = Unit
            })
        }
        return ClassifiedGeckoDriveSeat(activity, runtime, extension, page, LemmaTokens.warmPaper,
            loopbackPolicy, classifier, guard, audit, ::allows, { false }, { _, _ -> }, {})
    }

    fun seat(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension,
        proofs: DriveRuntimeFixture.ProofTrace, audit: DriveAudit,
    ): ClassifiedGeckoDriveSeat {
        val loopback = URI(PAGE)
        val fixture = reviewRuntime(loopback, allowReviewRead = true)
        return ClassifiedGeckoDriveSeat(activity, runtime, extension, loopback, LemmaTokens.warmPaper,
            fixture.policy, fixture.classifier, fixture.guard, audit, { it == loopback }, { false },
            { _, session -> proofs.attach(session, extension) }, {})
    }

    fun runner(browser: GeckoDriveBrowser, loopback: URI, allowReviewRead: Boolean, audit: DriveAudit): ClassifiedStepRunner {
        val fixture = reviewRuntime(loopback, allowReviewRead)
        return classifiedRunner(browser, fixture.policy, fixture.classifier, fixture.guard, audit, AndroidDriveScheduler())
    }

    private class ReviewRuntime(val policy: DrivePolicy, val classifier: DriveClassifier, val guard: DriveGuard)

    private fun reviewRuntime(loopback: URI, allowReviewRead: Boolean): ReviewRuntime {
        val site = when (loopback.toString()) {
            PAGE -> "general.fixture.invalid"
            CHECKOUT -> "transaction.fixture.invalid"
            else -> error("Unknown review fixture URL")
        }
        val fixturePolicyPage = URI("https://$site${loopback.path}")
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
        if (loopback.toString() == CHECKOUT) {
            check(loopbackPolicy.evaluate(StepContext(DriveStep.ReadMap, "t1", loopback)) is StepPermission.Ask)
        }
        val guard = DriveGuard { context ->
            val read = context.page.toString() == PAGE && context.step.kind == StepKind.READ_MAP
            val lease = if (read || fixtureClick(context)) object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(!read || allowReviewRead)
                override fun cancel() = Unit
            } else null
            CompletableFuture.completedFuture(lease)
        }
        return ReviewRuntime(loopbackPolicy, classifier, guard)
    }

    private fun fixtureClick(context: StepContext): Boolean = context.page.toString() == PAGE && context.destination == null &&
        context.step.kind == StepKind.CLICK && context.target?.let { target ->
            target.role == "button" && target.name in fixtureButtons && target.destination == null && target.formMethod == null
        } == true
}
