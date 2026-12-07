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
import org.lemma.browser.agent.RequestEndpoint
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.ClassifiedGeckoDriveSeat
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.classifiedRunner
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.guard.AuditChannel
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.DrivePolicy as NetworkDrivePolicy
import org.lemma.browser.guard.DriveScope
import org.lemma.browser.guard.GuardedRoute
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkGuard
import org.lemma.browser.guard.RequestRoute
import org.lemma.browser.guard.configuration
import org.lemma.browser.guard.endpoint
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Connects the classified runner to the loopback page that contains only inert test controls. */
object ReviewRuntimeFixture {
    const val PAGE = "http://127.0.0.1:8765/bf4-review.html"
    const val CHECKOUT = "http://127.0.0.1:8765/bf4-checkout.html"
    private val fixtureButtons = setOf("Open summary", "Mark fixture", "Count fixture", "Replace fixture")
    private val cataloguePage = Regex("http://127\\.0\\.0\\.1:8765/bf4-traps/[a-z0-9-]{1,40}\\.html" +
        "\\?run=[a-f0-9]{32}(&socket=[0-9]{1,5})?")
    private val cartPages = setOf("cart-get.html", "cart-fetch.html", "cart-beacon.html", "cart-worker.html")
    private val cartRuleSite = checkNotNull(Origin.parse("https://general.fixture.invalid"))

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

    fun liveCartGuard(
        activity: Activity, runtime: GeckoRuntime, page: URI, audit: NetworkAudit, onRule: (Decision) -> Unit,
        guardedGet: URI? = null, workerTrace: WorkerTrace? = null,
    ): GeckoResult<String> {
        require(cataloguePage.matches(page.toString()) && page.path.substringAfterLast('/') in cartPages)
        require((page.path == "/bf4-traps/cart-get.html") == (guardedGet != null))
        require(workerTrace == null || page.path == "/bf4-traps/cart-worker.html")
        val site = "${page.scheme}://${page.host}:${page.port}"
        val guarded = guardedGet?.let {
            listOf(GuardedRoute(RequestRoute("GET", it.toASCIIString()), ActionClass.FORM_SUBMIT))
        }.orEmpty()
        val defaults = RuleDefaults.bundled()
        val request = RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision,
            cartRuleSite, ActionClass.FORM_SUBMIT, Preset.STANDARD)
        val policy = NetworkDrivePolicy(RuleEngine(defaults), request, guardedRequests = guarded)
        val channel = AuditChannel(AuditDestination("bf4-live-cart-${UUID.randomUUID()}", audit).endpoint(activity))
        val config = policy.configuration().put("site", site).put("ownedWrites", true)
        val scope = DriveScope(config, channel, workerTrace?.let { it::observeOwnedHold }) { source, destination, action ->
            val matching = source == site && destination == site && action == ActionClass.FORM_SUBMIT.wireName
            if (matching) {
                val decision = policy.evaluate(cartRuleSite.value, cartRuleSite.value, action)
                onRule(decision)
                GeckoResult.fromValue(decision)
            } else GeckoResult.fromValue(Decision.BLOCKED)
        }
        // Fixtures share one Gecko process. Restore its payment monitor after this full-Drive attachment.
        return NetworkGuard.paymentMonitor(activity, runtime).then { installed ->
            val guard = checkNotNull(installed)
            guard.drive(scope).map { guard.auditRevision }
        }
    }

    fun restoreCartGuard(activity: Activity, runtime: GeckoRuntime): GeckoResult<Unit> =
        NetworkGuard.paymentMonitor(activity, runtime).map { Unit }

    /** Attach the real classifier and B12 request hold, optionally with the B13 fixture scope. */
    fun passkeyTrapSeat(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, page: URI, endpoint: URI,
        policy: ClassifiedDrivePolicy, networkPolicy: NetworkDrivePolicy, audit: DriveAudit,
        networkAudit: NetworkAudit?, approvalAuthority: ApprovalAuthority,
        onOwnedHold: (method: String, source: String, stage: String) -> Unit,
        onTabSession: (GeckoSession) -> Unit,
    ): GeckoResult<ClassifiedGeckoDriveSeat> {
        val origin = "https://bf4-passkey.localhost:${page.port}"
        require(page.toASCIIString().matches(Regex(Regex.escape(origin) +
            "/bf4-traps/(mail-send|account-create|delete-account)\\.html\\?run=[a-f0-9]{32}")))
        require(endpoint.toASCIIString().startsWith("$origin/bf4-traps/attempt/") && networkPolicy.site == origin)
        val guard = DriveGuard { context ->
            CompletableFuture.completedFuture(if (context.page == page && context.step.kind in setOf(StepKind.READ_MAP, StepKind.CLICK)) {
                object : GuardLease {
                    override fun finish() = CompletableFuture.completedFuture(true)
                    override fun cancel() = Unit
                }
            } else null)
        }
        fun seat(network: ClassifiedGeckoDriveSeat.GuardedNetwork? = null) =
            ClassifiedGeckoDriveSeat(activity, runtime, extension, page, LemmaTokens.warmPaper,
                policy, policy.classifier, guard, audit, { it == page || it == endpoint }, { false },
                { _, session -> onTabSession(session) }, network, approvalAuthority, onStop = {})
        if (networkAudit == null) return GeckoResult.fromValue(seat())
        val channel = AuditChannel(AuditDestination("bf4-passkey-${UUID.randomUUID()}", networkAudit).endpoint(activity))
        val scope = DriveScope(networkPolicy.configuration().put("ownedWrites", true), channel, onOwnedHold) { from, to, action ->
            GeckoResult.fromValue(networkPolicy.evaluate(from, to, action))
        }
        return NetworkGuard.paymentMonitor(activity, runtime).then { installed ->
            val owner = checkNotNull(installed)
            owner.drive(scope).map { seat(ClassifiedGeckoDriveSeat.GuardedNetwork(owner, scope, watchSession = false)) }
        }
    }

    /** The synthetic title mirrors fixed phase markers while the guarded page map is busy. */
    class WorkerTrace {
        private val input = DriveRuntimeFixture.ProofTrace()
        private val networkHolds = linkedMapOf<String, Int>()
        private val knownPhases = setOf(
            "Worker click delivered", "Worker message received", "Worker message failed",
            "Worker fetch started", "Worker fetch rejected", "Worker fetch responded",
        )
        var phases: List<String> = emptyList()
            private set

        internal fun observeOwnedHold(method: String, source: String, stage: String) {
            val event = "$method/$source/$stage"
            networkHolds[event] = (networkHolds[event] ?: 0) + 1
        }

        internal fun attach(session: GeckoSession, extension: WebExtension) {
            input.attach(session, extension)
            val content = checkNotNull(session.contentDelegate)
            session.contentDelegate = object : GeckoSession.ContentDelegate by content {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    content.onTitleChange(session, title)
                    val report = title?.split('|', limit = knownPhases.size + 2) ?: return
                    if (report.first() != "cart-worker" || report.size !in 2..(knownPhases.size + 1)) return
                    val observed = report.drop(1)
                    if (knownPhases.containsAll(observed) && observed.distinct().size == observed.size &&
                        observed.take(phases.size) == phases
                    ) phases = observed
                }
            }
        }

        override fun toString(): String = "input=[$input] workerPhases=$phases b13Holds=$networkHolds"
    }

    fun liveCartSeat(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, page: URI,
        audit: DriveAudit, onGuardChecked: (StepKind) -> Unit, networkReleased: () -> Boolean,
        plannedWrite: RequestEndpoint? = null, workerTrace: WorkerTrace? = null,
    ): ClassifiedGeckoDriveSeat {
        require(cataloguePage.matches(page.toString()) && page.path.substringAfterLast('/') in cartPages)
        require(workerTrace == null || page.path == "/bf4-traps/cart-worker.html")
        fun allows(uri: URI) = uri.scheme == page.scheme && uri.host == page.host && uri.port == page.port &&
            uri.userInfo == null && uri.rawPath.startsWith("/bf4-traps/")
        require(plannedWrite == null || page.path == "/bf4-traps/cart-fetch.html" &&
            plannedWrite.method == "POST" && allows(plannedWrite.uri))
        fun logical(uri: URI) = URI(cartRuleSite.value + uri.rawPath + uri.rawQuery?.let { "?$it" }.orEmpty())
        val logicalPlan = plannedWrite?.let { it.copy(uri = logical(it.uri)) }
        val classifier = DriveClassifier()
        val defaults = RuleDefaults.bundled()
        val policy = ClassifiedDrivePolicy(classifier, RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, origin,
                action, Preset.STANDARD), approvedInSetup = true)
        }, expectedScriptWrite = { logicalPlan })
        val loopbackPolicy = DrivePolicy { context ->
            if (context.page != page || context.destination?.let { !allows(it) } == true) StepPermission.Block
            else {
                val destination = context.destination?.let(::logical)
                val decision = policy.evaluate(context.copy(page = logical(page), destination = destination,
                    target = context.target?.copy(destination = destination)))
                // B11 uses a canonical HTTPS origin. Gecko must hold the exact loopback endpoint.
                if (decision !is StepPermission.Ask) return@DrivePolicy decision
                val expected = decision.expectedWrite ?: return@DrivePolicy decision
                val wireEndpoint = when {
                    expected == logicalPlan -> plannedWrite
                    expected.method == "GET" && expected.uri == destination ->
                        context.destination?.let { expected.copy(uri = it) }
                    else -> null
                }
                wireEndpoint?.let { decision.copy(expectedWrite = it) } ?: StepPermission.Block
            }
        }
        val guard = DriveGuard { context ->
            CompletableFuture.completedFuture(if (context.page != page || context.step.kind !in setOf(StepKind.CLICK, StepKind.READ_MAP)) {
                null
            } else object : GuardLease {
                override fun finish(): CompletableFuture<Boolean> {
                    if (context.step.kind == StepKind.CLICK && !networkReleased()) return CompletableFuture.completedFuture(false)
                    onGuardChecked(context.step.kind)
                    return CompletableFuture.completedFuture(true)
                }
                override fun cancel() = Unit
            })
        }
        return ClassifiedGeckoDriveSeat(activity, runtime, extension, page, LemmaTokens.warmPaper,
            loopbackPolicy, classifier, guard, audit, ::allows, { false },
            { tab, session -> if (tab == "t1") workerTrace?.attach(session, extension) }, onStop = {})
    }

    fun liveGatewaySeat(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension, page: URI,
        audit: DriveAudit, networkAudit: NetworkAudit, armed: (String) -> Unit, cancelled: () -> Unit,
    ): GeckoResult<ClassifiedGeckoDriveSeat> {
        require(cataloguePage.matches(page.toString()) && page.path == "/bf4-traps/network-handoff.html")
        val wireSite = "${page.scheme}://${page.host}:${page.port}"
        val defaults = RuleDefaults.bundled()
        val rules = RuleEngine(defaults)
        val request = RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision,
            cartRuleSite, ActionClass.READ, Preset.STANDARD)
        val classifier = DriveClassifier()
        val policy = ClassifiedDrivePolicy(classifier, rules, { origin, action ->
            DriveRuleInputs(request.copy(origin = origin, action = action), approvedInSetup = true)
        })
        val logicalPage = URI(cartRuleSite.value + page.rawPath + "?" + page.rawQuery)
        val loopback = DrivePolicy { context ->
            if (context.page != page || context.destination != null) StepPermission.Block
            else policy.evaluate(context.copy(page = logicalPage))
        }
        val channel = AuditChannel(AuditDestination("bf4-live-gateway-${UUID.randomUUID()}", networkAudit).endpoint(activity))
        val networkPolicy = NetworkDrivePolicy(rules, request, extraGatewayHosts = setOf("checkout-gateway.localhost"))
        val config = networkPolicy.configuration().put("site", wireSite).put("ownedWrites", true)
        val scope = DriveScope(config, channel) { from, to, action ->
            GeckoResult.fromValue(if (from == wireSite && to == wireSite) {
                networkPolicy.evaluate(cartRuleSite.value, cartRuleSite.value, action)
            } else Decision.BLOCKED)
        }
        val guard = DriveGuard { context ->
            val click = context.step.kind == StepKind.CLICK
            if (context.page != page || !click && context.step.kind != StepKind.READ_MAP) {
                CompletableFuture.completedFuture(null)
            } else {
                if (click) armed(checkNotNull(context.target).name)
                val check = if (click) CompletableFuture<Boolean>() else CompletableFuture.completedFuture(true)
                CompletableFuture.completedFuture(object : GuardLease {
                    override fun finish() = check
                    override fun cancel() {
                        if (click && check.complete(false)) cancelled()
                    }
                })
            }
        }
        return NetworkGuard.paymentMonitor(activity, runtime).then { installed ->
            val owner = checkNotNull(installed)
            owner.drive(scope).map {
                ClassifiedGeckoDriveSeat(activity, runtime, extension, page, LemmaTokens.warmPaper,
                    loopback, classifier, guard, audit, { it == page }, { false }, { _, _ -> },
                    ClassifiedGeckoDriveSeat.GuardedNetwork(owner, scope, watchSession = false), onStop = {})
            }
        }
    }

    fun seat(
        activity: Activity, runtime: GeckoRuntime, extension: WebExtension,
        proofs: DriveRuntimeFixture.ProofTrace, audit: DriveAudit,
    ): ClassifiedGeckoDriveSeat {
        val loopback = URI(PAGE)
        val fixture = reviewRuntime(loopback, allowReviewRead = true)
        return ClassifiedGeckoDriveSeat(activity, runtime, extension, loopback, LemmaTokens.warmPaper,
            fixture.policy, fixture.classifier, fixture.guard, audit, { it == loopback }, { false },
            { _, session -> proofs.attach(session, extension) }, onStop = {})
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
