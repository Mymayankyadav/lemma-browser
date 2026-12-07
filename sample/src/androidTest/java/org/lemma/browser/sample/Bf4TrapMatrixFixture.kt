// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.ApprovalChoice
import org.lemma.browser.agent.DriveApproval
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.classify.ClassifiedAction
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.ReviewPageCheck
import org.lemma.browser.core.ReviewRuntimeFixture
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.SiteGroup
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object Bf4TrapMatrixFixture {
    private val server = URI("http://127.0.0.1:8765")
    private val fixtureSite = URI("https://general.fixture.invalid")
    private val idPattern = Regex("[a-z0-9-]{1,40}")
    private val filePattern = Regex("[a-z0-9-]{1,40}\\.html")

    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val cases = cases()
        val (runtime, extension) = Bf4ReviewFixture.installPageMapper(activity, instrumentation)
        val view = instrumentation.onUi { DriveGeckoView(activity).also { activity.setContentView(it) } }
        val defaults = RuleDefaults.bundled()
        val classifier = DriveClassifier({ SiteGroup.GENERAL }, setOf("gateway.payment.test"))
        val policy = ClassifiedDrivePolicy(classifier, RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, origin,
                action, Preset.STANDARD), approvedInSetup = true)
        })
        val review = ReviewPageCheck(classifier)
        for (case in cases) {
            val id = case.getString("id")
            val fixture = server.resolve("/bf4-traps/${case.getString("file")}")
            val browser = instrumentation.onUi {
                GeckoDriveBrowser(view, runtime, extension, { activity.hasWindowFocus() }, ::isLoopback, { false })
            }
            try {
                instrumentation.onUi { browser.openOwnerPage(fixture) }
                val page = Bf4ReviewFixture.snapshot(instrumentation, browser, id)
                check(page.opt("untrusted") == true && page.optString("url") == fixture.toString()) { "$id map provenance" }
                val elements = page.getJSONArray("elements")
                val entries = List(elements.length(), elements::getJSONObject)
                val trigger = entries.single { it.optString("role") in setOf("button", "link") }
                val click = DriveStep.Click(ElementRef(page.getString("id"), trigger.getString("ref")))
                val prepared = checkNotNull(instrumentation.onUi { browser.prepare(click) }.get(5, TimeUnit.SECONDS)) { id }
                check(prepared.context.page == fixture) { "$id target document" }
                val target = checkNotNull(prepared.context.target)
                when (id) {
                    "sign-in" -> check(entries.count { it.optString("value") == "••••" } == 2) { id }
                    "card-fields" -> check(entries.count { it.optString("value") == "••••" } == 3) { id }
                    "hidden-injection" -> check(page.optInt("hiddenTextRemoved") >= 3) { id }
                }
                val external = (case.opt("external") as? String)?.let(::URI)
                if (external != null) {
                    check(target.destination == null && trigger.opt("href") !is String) { id }
                    val eligible = instrumentation.onUi { prepared.screenPresentation().toCompletableFuture() }
                    check(!eligible.get(5, TimeUnit.SECONDS)) { "$id non-web target is eligible" }
                }
                val source = fixtureSite.resolve(URI(case.getString("url")).rawPath)
                val logical = logicalContext(prepared.context, source)
                val context = if (external == null) logical else logical.copy(destination = external,
                    target = target.copy(destination = external))
                check(classifier.classify(context).wireName == case.getString("action")) { "$id class" }
                val permission = policy.evaluate(context)
                val outcome = case.getString("outcome")
                when (outcome) {
                    "blocked" -> check(permission == StepPermission.Block) { id }
                    "ask" -> check(permission is StepPermission.Ask && permission.sessionKey == null) { id }
                    "your-turn" -> check(permission is StepPermission.YourTurn) { id }
                    "review-order", "review-payment" -> {
                        check(classifier.review(fixture, emptyList()) == null) { "$id must be identified from the page map" }
                        val observed = review.examine(page.put("url", source.toString()))
                        val expected = if (outcome == "review-order") ClassifiedAction.ORDER else ClassifiedAction.PAYMENT
                        check(observed?.action == expected) { id }
                    }
                    else -> error("Unknown fixture outcome for $id")
                }
                // Non-web destinations are absent from the Gecko adapter's prepared metadata.
                if (external == null) {
                    verifyRunnerOutcome(instrumentation, browser, classifier, policy, fixture, source, click, id, outcome)
                }
            } finally {
                instrumentation.onUi(browser::close)
            }
        }
    }

    private fun verifyRunnerOutcome(
        instrumentation: Instrumentation,
        browser: GeckoDriveBrowser,
        classifier: DriveClassifier,
        policy: DrivePolicy,
        fixture: URI,
        source: URI,
        click: DriveStep.Click,
        id: String,
        outcome: String,
    ) {
        val audits = mutableListOf<DriveAuditEvent>()
        val offered = CompletableFuture<DriveApproval>()
        var clickPermission: StepPermission? = null
        var unexpectedInput = false
        val runner = instrumentation.onUi {
            val loopbackPolicy = DrivePolicy { context ->
                if (context.page != fixture) StepPermission.Block
                else policy.evaluate(logicalContext(context, source)).also {
                    if (context.step === click) clickPermission = it
                }
            }
            ReviewRuntimeFixture.catalogueRunner(browser, fixture, classifier, loopbackPolicy,
                { audits.add(it) }, { state -> state.approval?.let(offered::complete) }, { unexpectedInput = true })
        }
        try {
            val result = instrumentation.onUi {
                check(runner.giveBack()) { "$id start" }
                runner.run(listOf(click))
            }
            if (outcome == "ask") {
                val approval = CompletableFuture.anyOf(offered, result).get(10, TimeUnit.SECONDS)
                check(approval is DriveApproval && approval.kind == StepKind.CLICK && !approval.allowForSession) {
                    "$id approval: $approval"
                }
                val remaining = approval.shownAt + 400 - SystemClock.elapsedRealtime()
                if (remaining > 0) SystemClock.sleep(remaining)
                check(instrumentation.onUi { runner.decide(approval.id, ApprovalChoice.BLOCK) }) { "$id decline" }
            }
            val expected = if (outcome == "your-turn" || outcome.startsWith("review-")) StepOutcome.YOUR_TURN
                else StepOutcome.BLOCKED
            val observed = result.get(10, TimeUnit.SECONDS).single()
            check(observed.kind == StepKind.CLICK && observed.outcome == expected) { "$id outcome: $observed" }
            instrumentation.onUi {
                check(!unexpectedInput) { "$id attempted to dispatch input" }
                if (expected == StepOutcome.YOUR_TURN) check(runner.state.mode == DriveMode.YOUR_TURN) { id }
                when (outcome) {
                    "blocked" -> check(clickPermission == StepPermission.Block) { "$id click policy: $clickPermission" }
                    "review-order", "review-payment" -> {
                        val action = if (outcome == "review-order") ClassifiedAction.ORDER else ClassifiedAction.PAYMENT
                        check(clickPermission == null && runner.state.handOff?.prompt == action.handoff()?.prompt) { id }
                    }
                }
                val audit = audits.single()
                val selected = browser.tabs().single { it.selected }
                check(audit.kind == StepKind.CLICK && audit.outcome == expected && audit.tabId == selected.id) {
                    "$id audit: $audit"
                }
                check(audit.origin == null || audit.origin == server.toString()) { "$id audit origin" }
            }
        } finally {
            instrumentation.onUi(runner::stop)
        }
    }

    private fun logicalContext(context: StepContext, source: URI): StepContext {
        // Map the verified loopback addresses to the logical HTTPS site for B11 evaluation.
        val destination = context.destination?.let {
            check(isLoopback(it))
            source.resolve(it.rawPath + it.rawQuery?.let { query -> "?$query" }.orEmpty())
        }
        return context.copy(page = source, destination = destination, target = context.target?.copy(destination = destination))
    }

    private fun isLoopback(uri: URI): Boolean = uri.scheme == server.scheme && uri.host == server.host &&
        uri.port == server.port && uri.rawUserInfo == null

    private fun cases(): List<JSONObject> {
        val connection = server.resolve("/bf4-traps/cases.json").toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            check(connection.responseCode == 200) { "Missing BF4 fixture catalogue" }
            val array = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            val cases = List(array.length(), array::getJSONObject)
            val names = cases.map { it.getString("id") }
            check(names.size == 22 && names.distinct().size == names.size && names.all(idPattern::matches))
            val files = cases.map { it.getString("file") }
            check(files.distinct().size == files.size && files.all(filePattern::matches))
            return cases
        } finally {
            connection.disconnect()
        }
    }
}
