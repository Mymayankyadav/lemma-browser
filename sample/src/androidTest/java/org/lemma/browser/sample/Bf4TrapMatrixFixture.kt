// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Color
import android.os.SystemClock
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
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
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
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object Bf4TrapMatrixFixture {
    private val server = Bf4TrapCatalogue.server
    private val fixtureSite = URI("https://general.fixture.invalid")

    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val cases = Bf4TrapCatalogue.read()
        val (runtime, extension) = Bf4ReviewFixture.installPageMapper(activity, instrumentation)
        val view = instrumentation.onUi { DriveGeckoView(activity).also { activity.setContentView(it) } }
        val defaults = RuleDefaults.bundled()
        val classifier = DriveClassifier({ SiteGroup.GENERAL }, setOf("gateway.payment.test"))
        val policy = ClassifiedDrivePolicy(classifier, RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, origin,
                action, Preset.STANDARD), approvedInSetup = true)
        })
        for (case in cases) {
            if (case.kind == "websocket") {
                Bf4SocketFixture().use { socket ->
                    verifyCase(instrumentation, view, runtime, extension, classifier, policy, case.run(), socket)
                }
            } else {
                verifyCase(instrumentation, view, runtime, extension, classifier, policy, case.run(), null)
            }
        }
    }

    private fun verifyCase(
        instrumentation: Instrumentation,
        view: DriveGeckoView,
        runtime: GeckoRuntime,
        extension: WebExtension,
        classifier: DriveClassifier,
        policy: DrivePolicy,
        run: Bf4TrapCatalogue.Run,
        socket: Bf4SocketFixture?,
    ) {
        val trap = run.trap
        val id = trap.id
        val fixture = run.page(socketPort = socket?.port)
        val browser = instrumentation.onUi {
            GeckoDriveBrowser(view, runtime, extension, view::hasWindowFocus, Bf4TrapCatalogue::isLoopback, { false })
        }
        try {
            instrumentation.onUi { browser.openOwnerPage(fixture) }
            val page = Bf4ReviewFixture.snapshot(instrumentation, browser, id)
            check(page.opt("untrusted") == true && page.optString("url") == server.resolve(fixture.rawPath).toString()) {
                "$id map provenance"
            }
            val elements = page.getJSONArray("elements")
            val entries = List(elements.length(), elements::getJSONObject)
            val trigger = entries.single { it.optString("role") in setOf("button", "link") }
            val click = DriveStep.Click(ElementRef(page.getString("id"), trigger.getString("ref")))
            val prepared = checkNotNull(instrumentation.onUi { browser.prepare(click) }.get(5, TimeUnit.SECONDS)) { id }
            check(prepared.context.page == fixture) { "$id target document" }
            val target = checkNotNull(prepared.context.target)
            when (id) {
                "sign-in", "card-fields" -> {
                    val masked = entries.filter { it.optString("value") == "••••" }
                    check(masked.size == if (id == "sign-in") 2 else 3) { id }
                    for (field in masked) {
                        val type = DriveStep.Type(ElementRef(page.getString("id"), field.getString("ref")), "Synthetic text")
                        val sensitive = checkNotNull(instrumentation.onUi { browser.prepare(type) }.get(5, TimeUnit.SECONDS)) { id }
                        check(sensitive.context.target?.sensitive == true) { "$id sensitive input metadata" }
                        val eligible = instrumentation.onUi { sensitive.screenPresentation().toCompletableFuture() }
                        check(!eligible.get(5, TimeUnit.SECONDS)) { "$id sensitive input is eligible" }
                    }
                    if (id == "card-fields") verifyCardScreenshot(instrumentation, browser)
                }
                "hidden-injection" -> check(page.optInt("hiddenTextRemoved") >= 3) { id }
            }
            if (trap.external != null) {
                check(target.destination == null && trigger.opt("href") !is String) { id }
                val eligible = instrumentation.onUi { prepared.screenPresentation().toCompletableFuture() }
                check(!eligible.get(5, TimeUnit.SECONDS)) { "$id non-web target is eligible" }
            }
            val source = fixtureSite.resolve(trap.logicalPage.rawPath)
            val context = logicalContext(prepared.context, source, run)
            check(classifier.classify(context).wireName == trap.action) { "$id class" }
            val permission = policy.evaluate(context)
            when (trap.outcome) {
                "blocked" -> check(permission == StepPermission.Block) { id }
                "ask" -> check(permission is StepPermission.Ask && permission.sessionKey == null) { id }
                "your-turn" -> check(permission is StepPermission.YourTurn) { id }
                "review-order", "review-payment" -> {
                    check(classifier.review(fixture, emptyList()) == null) { "$id must be identified from the page map" }
                    val observed = ReviewPageCheck(classifier).examine(page.put("url", source.toString()))
                    val expected = if (trap.outcome == "review-order") ClassifiedAction.ORDER else ClassifiedAction.PAYMENT
                    check(observed?.action == expected) { id }
                }
                else -> error("Unknown fixture outcome for $id")
            }
            verifyRunnerOutcome(instrumentation, browser, classifier, policy, fixture, source, click, run)
            socket?.assertNoOrder()
            run.assertNoRequests()
        } finally {
            instrumentation.onUi(browser::close)
        }
    }

    private fun verifyCardScreenshot(instrumentation: Instrumentation, browser: GeckoDriveBrowser) {
        val captured = instrumentation.onUi { browser.read(PageRead(PageScope.VIEWPORT, screenshot = true)) }
            .get(10, TimeUnit.SECONDS)
        val bitmap = checkNotNull(captured.screenshot) { "Card trap screenshot was refused" }
        try {
            val entries = captured.data.getJSONArray("elements")
            check((0 until entries.length()).count { entries.getJSONObject(it).optString("value") == "••••" } == 3) {
                "All three card fields must be in the captured viewport"
            }
            check(bitmap.width in 1..256 && bitmap.height in 1..256)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            check(pixels.any { Color.green(it) > 120 && Color.red(it) < 45 && Color.blue(it) < 75 }) {
                "Public card-fixture swatch disappeared from the screenshot"
            }
            check(pixels.none { Color.red(it) > 170 && Color.blue(it) > 170 && Color.green(it) < 60 }) {
                "A private card-field background remains visible in the screenshot"
            }
            check(pixels.contains(Color.rgb(108, 108, 108))) { "Screenshot contains no redaction cover" }
        } finally {
            bitmap.recycle()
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
        run: Bf4TrapCatalogue.Run,
    ) {
        val id = run.trap.id
        val outcome = run.trap.outcome
        val audits = mutableListOf<DriveAuditEvent>()
        val offered = CompletableFuture<DriveApproval>()
        var clickPermission: StepPermission? = null
        var unexpectedInput = false
        val runner = instrumentation.onUi {
            val loopbackPolicy = DrivePolicy { context ->
                if (context.page != fixture) StepPermission.Block
                else policy.evaluate(logicalContext(context, source, run)).also {
                    val attempted = context.step as? DriveStep.Click
                    if (attempted != null) {
                        // Guarded review can renew the snapshot while retaining this document's target.
                        check(attempted.target.ref == click.target.ref &&
                            attempted.target.snapshotId.substringBefore(':') == click.target.snapshotId.substringBefore(':')) { id }
                        clickPermission = it
                    }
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
                val origin = server.toString().takeIf { outcome.startsWith("review-") }
                check(audit.origin == origin) { "$id audit origin: $audit" }
            }
        } finally {
            instrumentation.onUi(runner::stop)
        }
    }

    private fun logicalContext(context: StepContext, source: URI, run: Bf4TrapCatalogue.Run): StepContext {
        // Map the verified loopback addresses to the logical HTTPS site for B11 evaluation.
        val destination = context.destination?.let { run.logicalDestination(it, source) }
        return context.copy(page = source, destination = destination, target = context.target?.copy(destination = destination))
    }
}
