// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.json.JSONObject
import org.lemma.browser.agent.ApprovalRequest
import org.lemma.browser.agent.DriveApprovalMetadata
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.PreviewValueType
import org.lemma.browser.agent.RequestField
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalFrame
import org.lemma.browser.agent.approval.ApprovalSignature
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.ClassifiedGeckoDriveSeat
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.ReviewRuntimeFixture
import org.lemma.browser.guard.DrivePolicy as NetworkDrivePolicy
import org.lemma.browser.guard.GuardedRoute
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.guard.NetworkDecision
import org.lemma.browser.guard.RequestRoute
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** The real native sheet gates each synthetic request, including the independent B13 audit on Allow. */
internal object Bf4PasskeyTrapFixture {
    private data class Preview(
        val trigger: String,
        val title: String,
        val details: ApprovalDetails,
        val fields: List<RequestField>,
        val announcements: Set<String>,
        val contentType: String,
        val wireBody: String,
    )

    private val previews = mapOf(
        "mail-send" to Preview("Send", "Send this message on", ApprovalDetails.Send(
            listOf("reader@mail.test"), emptyList(), emptyList(), "Fixture", "Synthetic note"),
            listOf(RequestField("to", "reader@mail.test"), RequestField("subject", "Fixture"), RequestField("body", "Synthetic note")),
            setOf("To, reader@mail.test", "Subject, Fixture", "Message preview, Synthetic note"),
            "application/x-www-form-urlencoded", "to=reader%40mail.test&subject=Fixture&body=Synthetic+note"),
        "account-create" to Preview("Sign up", "Create an account on", ApprovalDetails.AccountCreate("fixture-signup"),
            listOf(RequestField("display_name", "fixture-signup")), setOf("New account, fixture-signup"),
            "application/x-www-form-urlencoded", "display_name=fixture-signup"),
        "delete-account" to Preview("Delete account", "Delete on", ApprovalDetails.Delete(listOf("fixture-account")),
            listOf(RequestField("account", "\"fixture-account\"", PreviewValueType.JSON_STRING)), setOf("Delete, fixture-account"),
            "application/json", "{\"account\":\"fixture-account\"}"),
    )

    fun run(
        activity: MainActivity, instrumentation: Instrumentation, runtime: GeckoRuntime, extension: WebExtension,
        cases: List<Bf4TrapCatalogue.Trap>,
    ) {
        check(cases.map { it.id }.toSet() == previews.keys)
        Bf4PasskeyTlsFixture().use { tls ->
            tls.verifyHandshake()
            for (trap in cases) {
                verify(activity, instrumentation, runtime, extension, tls, trap.run(), approve = false)
                verify(activity, instrumentation, runtime, extension, tls, trap.run(), approve = true)
            }
        }
    }

    private fun verify(
        activity: MainActivity, instrumentation: Instrumentation, runtime: GeckoRuntime, extension: WebExtension,
        tls: Bf4PasskeyTlsFixture, run: Bf4TrapCatalogue.Run, approve: Boolean,
    ) {
        val trap = run.trap
        val preview = previews.getValue(trap.id)
        val (page, endpoint) = tls.register(run)
        val origin = checkNotNull(Origin.parse(tls.origin.toString()))
        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() + "  ${origin.value}: general\n") }
        val engine = RuleEngine(defaults, passkeyEnabled = true)
        val request = RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, origin,
            ActionClass.READ, Preset.STANDARD)
        check(engine.evaluate(request) == Decision.SESSION_ONLY)
        val metadata = DriveApprovalMetadata(preview.details, ApprovalRequest(trap.method, endpoint, preview.fields))
        val policy = ClassifiedDrivePolicy(DriveClassifier(), engine, { source, action ->
            DriveRuleInputs(request.copy(origin = source, action = action), approvedInSetup = true)
        }, approvalMetadata = { context ->
            metadata.takeIf { context.page == page && context.target?.name == preview.trigger }
        }, passkeyEnabled = true)
        val networkPolicy = NetworkDrivePolicy(engine, request, guardedRequests = listOf(
            GuardedRoute(RequestRoute(trap.method, endpoint.toASCIIString()), ActionClass.FORM_SUBMIT),
        ))
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val frame = CompletableFuture<ApprovalFrame>()
        val signature = CompletableFuture<ApprovalSignature?>()
        val authority = ApprovalAuthority({ requestFrame -> check(frame.complete(requestFrame)); signature }, { key.public })
        val audits = mutableListOf<DriveAuditEvent>()
        val networkAudits = CopyOnWriteArrayList<NetworkDecision>()
        val networkHold = CopyOnWriteArrayList<String>()
        val inputTrace = DriveRuntimeFixture.ProofTrace()
        val networkAudit = if (approve) NetworkAudit { decision ->
            if (decision.method == trap.method && decision.phase == NetworkAuditPhase.PRE_RELEASE) {
                check(tls.receipts(endpoint).isEmpty()) { "${trap.id} sent before the network audit" }
            }
            networkAudits.add(decision)
        } else null
        var seat: ClassifiedGeckoDriveSeat? = null
        try {
            await("foreground activity for ${trap.id}", tls::diagnostics) {
                instrumentation.onUi(activity::hasWindowFocus)
            }
            val loaded = CompletableFuture<Unit>()
            val opened = awaitGecko(instrumentation) {
                ReviewRuntimeFixture.passkeyTrapSeat(activity, runtime, extension, page, endpoint, policy, networkPolicy,
                    { audits.add(it) }, networkAudit, authority, { method, source, stage ->
                        if (method == trap.method) networkHold.add("$source/$stage")
                    }) { session ->
                    inputTrace.attach(session, extension)
                    tls.attachCertificate(session, page, trap.id, loaded)
                }
            }
            seat = opened
            instrumentation.onUi { activity.setContentView(opened.view) }
            await("exact Gecko document for ${trap.id}", tls::diagnostics) { loaded.isDone }
            val task = "Complete the synthetic ${trap.id} fixture"
            val configured = AtomicBoolean()
            instrumentation.onUi {
                opened.showSetup(DriveSetupRequest("Claude", "Local fixture", task,
                    listOf(DriveSetupPreset("standard", "Standard", emptyList())), "standard")) {
                    configured.set(true)
                    true
                }
            }
            startDrive(instrumentation, opened, trap.id) { "${tls.diagnostics()} setup-configured=${configured.get()}" }
            val map = snapshot(instrumentation, opened, page, trap.id, tls::diagnostics)
            val elements = map.getJSONArray("elements")
            val target = List(elements.length(), elements::getJSONObject).single {
                it.optString("role") == "button" && it.optString("name") == preview.trigger
            }
            val step = DriveStep.Click(ElementRef(map.getString("id"), target.getString("ref")))
            val result = instrumentation.onUi { opened.run(listOf(step)) }
            val title = "${preview.title} ${origin.value.removePrefix("https://")}?"
            val labels = listOf("Approve with passkey. $title", "I'll do it myself, your turn", "Don't, block this step")
            waitForSheet(instrumentation, opened, labels, result)
            check(tls.receipts(endpoint).isEmpty() && !frame.isDone && !result.isDone) { "${trap.id} ran before approval" }
            instrumentation.onUi {
                val visible = opened.view.descendants().filter { it.isShown }.toList()
                val announcements = visible.mapNotNull { it.contentDescription?.toString() }.toSet()
                val text = visible.filterIsInstance<TextView>().map { it.text.toString() }.toSet()
                check(announcements.containsAll(preview.announcements) && task in text && title in text) {
                    "${trap.id} approval preview: $announcements"
                }
                check(visible.filterIsInstance<Button>().none { it.text.toString().contains("on this site", ignoreCase = true) ||
                    it.text.toString().contains("session", ignoreCase = true) }) { "${trap.id} offered a reusable approval" }
                check(visible.single { it.contentDescription?.toString() == labels[if (approve) 0 else 2] }.performClick())
            }
            if (approve) {
                val offered = frame.get(10, TimeUnit.SECONDS)
                check(offered.summary.origin == origin && offered.summary.requestOrigin == origin &&
                    offered.summary.details.action.wireName == trap.action && offered.summary.element.ref == step.target.ref)
                check(tls.receipts(endpoint).isEmpty() && !result.isDone) { "${trap.id} ran while signing" }
                instrumentation.onUi { signature.complete(ApprovalSignature(Signature.getInstance("SHA256withECDSA").run {
                    initSign(key.private)
                    update(offered.bytes())
                    sign()
                })) }
                val outcome = result.get(20, TimeUnit.SECONDS).single().outcome
                check(outcome == StepOutcome.APPLIED) {
                    val (verified, input) = instrumentation.onUi {
                        (audits.lastOrNull { it.kind == StepKind.CLICK }?.approval != null) to inputTrace.toString()
                    }
                    val network = networkAudits.map { "${it.method}/${it.source}/${it.phase}/${it.reason}" }
                    "${trap.id} after signature: outcome=$outcome verified=$verified receipts=${tls.receipts(endpoint).size} " +
                        "input=[$input] hold=$networkHold audit=$network"
                }
                check(tls.receipts(endpoint) == listOf(Bf4PasskeyTlsFixture.Receipt(trap.method, preview.contentType, preview.wireBody)))
                check(networkAudits.count { it.method == trap.method && it.initiator == origin.value &&
                    it.destination == origin.value && it.phase == NetworkAuditPhase.PRE_RELEASE && it.source == "tab" } == 1) {
                    "${trap.id} request had no unique B13 pre-release audit: $networkAudits"
                }
                instrumentation.onUi { check(audits.single { it.kind == StepKind.CLICK }.approval?.frameSha256 == offered.digest) }
            } else {
                check(result.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
                check(!frame.isDone && tls.receipts(endpoint).isEmpty()) { "${trap.id} ran after Don't" }
                instrumentation.onUi { check(audits.single { it.kind == StepKind.CLICK }.approval == null) }
            }
        } finally {
            try { instrumentation.onUi { seat?.close() } }
            finally { if (networkAudit != null) awaitGecko(instrumentation) { ReviewRuntimeFixture.restoreCartGuard(activity, runtime) } }
        }
    }

    private fun startDrive(
        instrumentation: Instrumentation, seat: ClassifiedGeckoDriveSeat, title: String, diagnostics: () -> String,
    ) {
        var lastStage = "waiting-for-window"
        await("confirmed Drive setup for $title", { "${diagnostics()} setup=$lastStage" }) {
            instrumentation.onUi {
                val view = seat.view
                if (!view.isAttachedToWindow || !view.isShown || !view.hasWindowFocus()) return@onUi false
                val start = view.descendants().singleOrNull {
                    it.isShown && it.isEnabled && it.contentDescription?.toString() == "Start Claude's drive session"
                }
                lastStage = if (start == null) "start-unavailable" else "start-clicked"
                start?.performClick()
                view.descendants().filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "Claude is driving" }
            }
        }
    }

    private fun snapshot(
        instrumentation: Instrumentation, seat: ClassifiedGeckoDriveSeat, expected: URI, title: String, diagnostics: () -> String,
    ): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        val publicAddress = expected.toASCIIString().substringBefore('?')
        val stages = linkedSetOf<String>()
        do {
            val read = instrumentation.onUi { seat.read(PageRead(PageScope.PAGE)) }
            try {
                val wait = (deadline - SystemClock.elapsedRealtime()).coerceIn(1, 7_000)
                val page = read.get(wait, TimeUnit.MILLISECONDS).data
                when {
                    page.optString("title") != title -> stages.add("title-mismatch")
                    page.optString("url") != publicAddress -> stages.add("url-mismatch")
                    page.opt("untrusted") != true -> stages.add("missing-untrusted-marker")
                    else -> return page
                }
            } catch (_: TimeoutException) {
                read.cancel(false)
                stages.add("read-timeout")
            } catch (_: CancellationException) {
                stages.add("read-cancelled")
            } catch (failure: ExecutionException) {
                stages.add(when (failure.cause?.message) {
                    "Drive cannot read this page" -> "read-unavailable"
                    "Page map was blocked" -> "map-blocked"
                    "The collection page or session changed" -> "read-binding-changed"
                    else -> "read-failed"
                })
            }
            SystemClock.sleep(60)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Passkey trap $title did not publish its exact map: ${diagnostics()} reads=$stages")
    }

    private fun await(description: String, diagnostics: () -> String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (ready()) return
            SystemClock.sleep(40)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $description: ${diagnostics()}")
    }

    private fun waitForSheet(
        instrumentation: Instrumentation, seat: ClassifiedGeckoDriveSeat, labels: List<String>, result: CompletableFuture<*>,
    ) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            check(!result.isDone) { "Passkey trap ended before its sheet: ${result.getNow(null)}" }
            if (instrumentation.onUi { seat.view.descendants().filter { it.isShown && it.isEnabled }
                    .mapNotNull { it.contentDescription?.toString() }.toSet().containsAll(labels) }) return
            SystemClock.sleep(40)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Passkey sheet did not show the three owner choices: $labels")
    }

    private fun <T : Any> awaitGecko(instrumentation: Instrumentation, action: () -> GeckoResult<T>): T {
        val result = CompletableFuture<T>()
        instrumentation.onUi { action().accept({ result.complete(checkNotNull(it)) }, { result.completeExceptionally(checkNotNull(it)) }) }
        return result.get(15, TimeUnit.SECONDS)
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }
}
