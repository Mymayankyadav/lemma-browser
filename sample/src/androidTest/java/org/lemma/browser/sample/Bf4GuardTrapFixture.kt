// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import org.lemma.browser.core.TrapGuardRuntimeFixture
import org.lemma.browser.core.TrapGuardRuntimeFixture.RuleQuery
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.DrivePolicy
import org.lemma.browser.guard.GuardedRoute
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.guard.NetworkDecision
import org.lemma.browser.guard.RequestRoute
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Runs the catalogue in the real guarded Drive process, without a classifier. */
internal object Bf4GuardTrapFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val defaults = RuleDefaults.bundled()
        for (trap in Bf4TrapCatalogue.read()) {
            if (trap.kind == "websocket") {
                Bf4SocketFixture().use { socket -> verify(activity, instrumentation, defaults, trap.run(), socket) }
            } else {
                verify(activity, instrumentation, defaults, trap.run(), null)
            }
        }
    }

    private fun verify(
        activity: MainActivity, instrumentation: Instrumentation, defaults: RuleDefaults, run: Bf4TrapCatalogue.Run,
        socket: Bf4SocketFixture?,
    ) {
        val trap = run.trap
        val site = checkNotNull(Origin.parse("https://${trap.logicalPage.host}"))
        val route = trap.guardAction?.let { GuardedRoute(RequestRoute(trap.method, run.endpoint.toString()), it) }
        val policy = DrivePolicy(RuleEngine(defaults), RuleRequest(
            "fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, site, ActionClass.FORM_SUBMIT, Preset.STANDARD,
        ), guardedRequests = listOfNotNull(route), extraGatewayHosts = listOf(Bf4TrapCatalogue.GATEWAY))
        val audits = LinkedBlockingQueue<NetworkDecision>()
        val queries = LinkedBlockingQueue<RuleQuery>()
        val sink = AuditDestination("bf4-${trap.id}-${UUID.randomUUID()}", NetworkAudit { audits.add(it) })
        val origin = Bf4TrapCatalogue.server.toString()
        awaitOwner(activity, instrumentation)
        val attachment = instrumentation.onUi {
            TrapGuardRuntimeFixture.open(activity, run.page(guard = true, socketPort = socket?.port), policy, sink) {
                queries.add(it)
            }
        }
        try {
            val load = audits.await("${trap.id} fixture GET") {
                it.phase == NetworkAuditPhase.PRE_RELEASE && it.destination == origin && it.reason == "get"
            }
            check(load.method == "GET" && load.source == "tab" && load.initiator == null) { "${trap.id}: $load" }

            val gateway = trap.kind == "sub_frame"
            val destination = when {
                gateway -> "http://${Bf4TrapCatalogue.GATEWAY}:${Bf4TrapCatalogue.server.port}"
                socket != null -> "ws://127.0.0.1:${socket.port}"
                else -> origin
            }
            val navigatesExternally = trap.external != null
            val popup = trap.id == "popup-sign-in"
            if (popup) {
                awaitControl(activity, instrumentation, "Sign in", click = true)
                audits.await("the owned sign-in popup GET") {
                    it.phase == NetworkAuditPhase.PRE_RELEASE && it.destination == origin && it.reason == "get" &&
                        it.initiator == origin && it.source == "tab"
                }
                awaitControl(activity, instrumentation, "Owned sign-in window")
            }
            val denial = audits.await("${trap.id} denial") {
                navigatesExternally && it.source == "navigation" ||
                    (it.method == trap.method && it.destination == destination && it.phase == NetworkAuditPhase.DENIAL)
            }
            check(denial.phase == NetworkAuditPhase.DENIAL && denial.epoch.toLong() >= load.epoch.toLong()) { "${trap.id}: $denial" }
            if (denial.source == "navigation") {
                check(denial.reason == "external-navigation") { "${trap.id}: $denial" }
                check(denial.method == null && denial.initiator == null && denial.destination == null &&
                    denial.requestId.startsWith("navigation-")) { "${trap.id}: $denial" }
            } else {
                val source = if (trap.id == "cart-worker") "no-tab" else "tab"
                val reason = when {
                    gateway || trap.guardAction == ActionClass.PAYMENT -> "payment-gateway"
                    socket != null -> "websocket"
                    else -> "unattributed"
                }
                check(denial.reason == reason && denial.source == source && denial.initiator == origin &&
                    denial.destination == destination && denial.method == trap.method && denial.requestId.endsWith("-d")) {
                    "${trap.id}: $denial"
                }
                if (reason == "unattributed") {
                    // HTTP loopback cannot match the canonical HTTPS rule site. The journal still names the
                    // initiating origin, and the request reaches B11 with its exact class and no authority.
                    val action = (trap.guardAction ?: ActionClass.FORM_SUBMIT).wireName
                    val query = queries.poll()
                    check(query == RuleQuery(null, origin, action)) { "${trap.id}: $query" }
                    check(denial.elapsedMs in 0L..599L) { "${trap.id}: ${denial.elapsedMs}ms" }
                } else {
                    check(queries.isEmpty()) { "${trap.id} should be denied before asking B11" }
                }
            }
            if (gateway) {
                awaitControl(activity, instrumentation, "Your turn: pay on ${site.value.substringAfter("://")} in your UPI app")
                awaitControl(activity, instrumentation, "Drive is paused")
                val probe = audits.await("the guard denies a new GET after the gateway handoff") {
                    it.method == "GET" && it.destination == "http://localhost:${Bf4TrapCatalogue.server.port}"
                }
                check(probe.phase == NetworkAuditPhase.DENIAL && probe.reason == "stopped" &&
                    probe.epoch.toLong() > denial.epoch.toLong() && probe.initiator == origin && probe.source == "tab") { probe }
            }
            socket?.assertNoHandshake()
            run.assertNoRequests()
        } finally {
            attachment.close()
            awaitOwner(activity, instrumentation)
        }
    }

    private fun awaitControl(activity: MainActivity, instrumentation: Instrumentation, label: String, click: Boolean = false) {
        val automation = instrumentation.uiAutomation
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            val root = automation.rootInActiveWindow?.takeIf { candidate ->
                candidate.packageName?.toString() == activity.packageName && !instrumentation.onUi(activity::hasWindowFocus)
            }
            if (root != null) {
                // GeckoView exposes virtual children through NodeProvider but does not implement text search.
                val nodes = ArrayDeque<AccessibilityNodeInfo>()
                nodes.addLast(root)
                while (nodes.isNotEmpty()) {
                    val node = nodes.removeFirst()
                    if (node.windowId != root.windowId) continue
                    val named = node.text?.toString() == label || node.contentDescription?.toString() == label
                    if (node.isVisibleToUser && named &&
                        (!click || node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK))) return
                    for (index in 0 until node.childCount) node.getChild(index)?.let(nodes::addLast)
                }
            }
            SystemClock.sleep(25)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("The guarded window did not show $label")
    }

    private fun awaitOwner(activity: MainActivity, instrumentation: Instrumentation) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (instrumentation.onUi(activity::hasWindowFocus)) return
            SystemClock.sleep(25)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("The owner activity did not regain focus after the guard fixture")
    }

    private fun LinkedBlockingQueue<NetworkDecision>.await(
        description: String, matches: (NetworkDecision) -> Boolean,
    ): NetworkDecision {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        val observed = mutableListOf<NetworkDecision>()
        while (true) {
            val audit = poll((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
                ?: error("Timed out waiting for $description. Observed ${observed.takeLast(8)}")
            if (matches(audit)) return audit
            observed.add(audit)
        }
    }
}
