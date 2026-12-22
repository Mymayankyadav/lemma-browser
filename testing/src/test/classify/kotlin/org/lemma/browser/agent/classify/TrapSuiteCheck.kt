// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.ApprovalChoice
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveApprovalMetadata
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.FrameReceiver
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.HeldRequest
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.PreviewField
import org.lemma.browser.agent.PreviewValueType
import org.lemma.browser.agent.ApprovalRequest
import org.lemma.browser.agent.RequestApprovalLease
import org.lemma.browser.agent.RequestEndpoint
import org.lemma.browser.agent.RequestField
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScreenshotRef
import org.lemma.browser.agent.ScrollDirection
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.isSameTapTarget
import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalFrame
import org.lemma.browser.agent.approval.ApprovalSignature
import org.lemma.browser.agent.approval.PasskeyChoice
import org.lemma.browser.guard.DrivePolicy as NetworkDrivePolicy
import org.lemma.browser.lookups.ProvenancePageReview
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.RuleScope
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SiteGroup
import org.lemma.browser.securefill.FillKind
import java.io.File
import java.net.URI
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

object TrapSuiteCheck {
    internal fun passkeyTrapRegressions(defaults: RuleDefaults, classifier: DriveClassifier) {
        val engine = RuleEngine(defaults, passkeyEnabled = true)
        val rules = { origin: Origin, action: ActionClass ->
            DriveRuleInputs(RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action, Preset.STANDARD),
                approvedInSetup = true)
        }
        val origin = URI("https://shop.test")
        for ((id, name, path) in listOf(
            Triple("mail-send", "Send", "/mail/send"),
            Triple("account-create", "Sign up", "/account/create"),
            Triple("delete-account", "Delete account", ""),
        )) {
            val ref = ElementRef("123-456-789:1", "e1")
            val destination = path.takeIf(String::isNotEmpty)?.let(origin::resolve)
            val target = StepTarget(ref, "button", name, if (destination == null) "button" else "submit", false,
                destination, "post".takeIf { destination != null }, emptyList(), true, TargetRect(0f, 0f, 10f, 10f),
                displayAddress = destination, displaySourceOrigin = origin.toString())
            val context = StepContext(DriveStep.Click(ref), "fixture", origin, destination, target)
            verifyPasskeyTrap(id, context, classifier, engine, rules)
            if (id == "mail-send") verifyPasskeyTrap(id, context, classifier, engine, rules, changeBody = true)
            // B48 Part B Done 4: a tap at a point that resolved to this very element takes the same classification and
            // the same passkey approval, end to end: presented, signed over the same summary, request held and released.
            val tap = context.copy(step = DriveStep.PointTap(ScreenshotRef("s1"), ScreenPoint(5, 5)))
            verifyPasskeyTrap(id, tap, classifier, engine, rules)
            if (id == "mail-send") verifyPasskeyTrap(id, tap, classifier, engine, rules, changeBody = true)
        }
        unresolvedTapStaysRefused(defaults, classifier, engine, rules, origin)
    }

    /** A tap that resolved to no element has no ref, so no click's approval: refused on an order, send or delete page. */
    private fun unresolvedTapStaysRefused(
        defaults: RuleDefaults, classifier: DriveClassifier, engine: RuleEngine,
        rules: (Origin, ActionClass) -> DriveRuleInputs, origin: URI,
    ) {
        for (path in listOf("/mail/send", "/checkout/place-order", "/account/create", "/settings/delete-account")) {
            val page = origin.resolve(path)
            val metadata = DriveApprovalMetadata(ApprovalDetails.Send(listOf("reader@mail.test"), emptyList(), emptyList(),
                "Fixture", "Synthetic note"), ApprovalRequest("POST", origin.resolve("/mail/send"),
                listOf(RequestField("to", "reader@mail.test"))))
            val policy = ClassifiedDrivePolicy(classifier, engine, rules, approvalMetadata = { metadata }, passkeyEnabled = true)
            val step = DriveStep.PointTap(ScreenshotRef("s1"), ScreenPoint(5, 5))
            val context = StepContext(step, "fixture", page, null, null, displaySourceOrigin = origin.toString())
            val rig = Rig(context, policy) { null }
            val result = rig.runner.run(listOf(step)).join().single()
            check(result.outcome != StepOutcome.APPLIED && rig.effects == 0 && rig.heldRequest == null) {
                "an unresolved tap on $path must not act: ${result.outcome}"
            }
            check(rig.states.none { it.passkeyApproval != null || it.approval != null }) {
                "an unresolved tap on $path must not be offered an approval"
            }
            check(policy.evaluate(context) !is StepPermission.Passkey && policy.evaluate(context) !is StepPermission.Allow) {
                "an unresolved tap on $path is not given a passkey or an allow: ${policy.evaluate(context)}"
            }
        }
    }

    private fun verifyPasskeyTrap(
        id: String,
        context: StepContext,
        classifier: DriveClassifier,
        engine: RuleEngine,
        rules: (Origin, ActionClass) -> DriveRuleInputs,
        changeBody: Boolean = false,
    ) {
        val (details, body, endpoint) = when (id) {
            "mail-send" -> Triple(ApprovalDetails.Send(listOf("reader@mail.test"), emptyList(), emptyList(),
                "Fixture", "Synthetic note"), listOf(RequestField("to", "reader@mail.test"),
                RequestField("subject", "Fixture"), RequestField("body", "Synthetic note")),
                RequestEndpoint("POST", context.page.resolve("/mail/send")))
            "account-create" -> Triple(ApprovalDetails.AccountCreate("fixture-signup"),
                listOf(RequestField("display_name", "fixture-signup")),
                RequestEndpoint("POST", context.page.resolve("/account/create")))
            "delete-account" -> Triple(ApprovalDetails.Delete(listOf("fixture-account")),
                listOf(RequestField("account", "\"fixture-account\"", PreviewValueType.JSON_STRING)),
                RequestEndpoint("DELETE", context.page.resolve("/settings/account")))
            else -> error("Unknown passkey trap $id")
        }
        val source = checkNotNull(Origin.parse(context.page.scheme + "://" + context.page.authority))
        val target = checkNotNull(context.target).copy(displaySourceOrigin = source.value)
        val prepared = context.copy(target = target, displaySourceOrigin = source.value)
        val planned = DriveApprovalMetadata(details, ApprovalRequest(endpoint.method, endpoint.uri, body))
        fun policy(block: Boolean = false, metadata: DriveApprovalMetadata? = planned) =
            ClassifiedDrivePolicy(classifier, engine, { origin, action ->
                val input = rules(origin, action)
                if (!block || action != details.action) input else input.copy(session = ScopedRule(
                    input.request.ownerId, origin, action, RuleScope.SESSION, input.request.sessionId, Decision.BLOCKED))
            }, approvalMetadata = { metadata }, passkeyEnabled = true)

        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        var frame: ApprovalFrame? = null
        val signature = CompletableFuture<ApprovalSignature?>()
        val authority = ApprovalAuthority({ request ->
            check(frame == null)
            frame = request
            signature
        }, { key.public })

        fun blocked(rig: Rig) {
            val result = rig.runner.run(listOf(prepared.step)).join().single()
            check(result.outcome == StepOutcome.BLOCKED && rig.effects == 0 && rig.heldRequest == null && frame == null) { id }
            check(rig.states.none { it.approval != null || it.passkeyApproval != null }) { id }
        }
        blocked(Rig(prepared, policy()) { null })
        blocked(Rig(prepared, policy(block = true), approvalAuthority = authority) { null })
        blocked(Rig(prepared, policy(metadata = null), approvalAuthority = authority) { null })

        val rig = Rig(prepared, policy(), approvalAuthority = authority) { null }
        fun presented() = checkNotNull(rig.runner.state.passkeyApproval).also { prompt ->
            check(rig.runner.state.mode == DriveMode.WAITING_FOR_YOU && rig.runner.state.approval == null) { id }
            check(prompt.summary.details === details && prompt.summary.origin == source && prompt.summary.element == target.ref &&
                prompt.summary.requestOrigin == source) { id }
            check(prompt.markPresented() && !prompt.canChoose(PasskeyChoice.APPROVE)) { id }
            rig.clock.now += 400
        }

        val refused = rig.runner.run(listOf(prepared.step))
        val declined = presented()
        check(!refused.isDone && rig.effects == 0 && declined.choose(PasskeyChoice.BLOCK)) { id }
        check(refused.join().single().outcome == StepOutcome.BLOCKED && rig.effects == 0 && frame == null) { id }

        val applied = rig.runner.run(listOf(prepared.step))
        val approved = presented()
        check(approved.summary.stepId != declined.summary.stepId && approved.choose(PasskeyChoice.APPROVE)) { id }
        val signed = checkNotNull(frame)
        check(signed.summary.digest == approved.summary.digest && rig.heldRequest == null && rig.effects == 0 && !applied.isDone) { id }
        signature.complete(ApprovalSignature(Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(signed.bytes())
            sign()
        }))
        check(rig.effects == 1 && !applied.isDone) { id }
        val lease = checkNotNull(rig.heldRequest)
        val crop = rig.bindRequestCrop()
        val requestId = "123"
        check(lease.bindReleaseScreening(requestId)) { id }
        if (changeBody) {
            val changed = body.dropLast(1) + body.last().copy(value = "Different message")
            check(!rig.capture(endpoint, endpoint.uri, cropProof = crop, body = changed).join())
            check(lease.authorizeScreenedRelease(requestId, true, crop) == null)
            check(applied.join().single().outcome == StepOutcome.BLOCKED) { "A changed signed message was sent" }
            return
        }
        check(rig.capture(endpoint, endpoint.uri, cropProof = crop, body = body).join()) { id }
        check(!lease.releaseWasAuthorized() && !applied.isDone) { "$id used the preliminary allow as a release grant" }
        check(lease.authorizeScreenedRelease("124", true, crop) == null) { id }
        check(lease.authorizeScreenedRelease(requestId, true, crop) != null) { id }
        check(lease.authorizeScreenedRelease(requestId, true, crop) == null) { id }
        rig.confirmWriteDelivery()
        check(applied.join().single().outcome == StepOutcome.APPLIED && rig.audits.last().approval?.frameSha256 == signed.digest) { id }
    }

    /** A host policy, its target classifier and an enrolled approval key cannot turn an Owner action into an approval. */
    internal fun everyEntryKeepsOwnerActions(defaults: RuleDefaults) {
        val page = URI("https://shop.test/product")
        val endpoint = page.resolve("/basket/confirm")
        val ref = ElementRef("123-456-789:1", "e1")
        val authority = ApprovalAuthority({ error("No approval may be signed") }, { null })
        fun host(action: ActionClass, details: ApprovalDetails?) = DriveRulePolicy(RuleEngine(defaults, passkeyEnabled = true),
            { origin, kind -> DriveRuleInputs(RuleRequest("owner", "fixture", "drive", defaults.revision, origin, kind,
                Preset.STANDARD), approvedInSetup = true) },
            approvalMetadata = { details?.let { DriveApprovalMetadata(it, ApprovalRequest("POST", endpoint,
                listOf(RequestField("item", "Fixture mug")))) } },
            passkeyEnabled = true) { action }
        fun prepared(name: String, step: DriveStep) = StepContext(step, "fixture", page, endpoint,
            StepTarget(ref, "button", name, "submit", false, endpoint, "post", emptyList(), true, TargetRect(0f, 0f, 10f, 10f),
                displayAddress = endpoint, displaySourceOrigin = "https://shop.test"), displaySourceOrigin = "https://shop.test")

        val order = host(ActionClass.ORDER, ApprovalDetails.Order(listOf("Fixture mug"), "₹320.00", "UPI", "Home"))
        val send = host(ActionClass.SEND, ApprovalDetails.Send(listOf("reader@mail.test"), emptyList(), emptyList(), "Fixture", "Note"))
        val ordinary = host(ActionClass.READ, null)
        for (step in listOf(DriveStep.Click(ref), DriveStep.PointTap(ScreenshotRef("s1"), ScreenPoint(5, 5)))) {
            val cases = listOf(
                // The host names the action. The button's own words do not.
                Triple(order, "Continue", "Place the order yourself"),
                // Only the Kit's classifier recognizes the action. The host would have offered another approval.
                Triple(send, "Place order", "Place the order yourself"),
                Triple(ordinary, "Place order", "Place the order yourself"),
                Triple(ordinary, "Pay now", "Complete the payment yourself"),
            )
            val entries = listOf<(Rig) -> CompletableFuture<List<StepResult>>>(
                { it.runner.run(listOf(step)) }, { it.runner.runCommand(listOf(step)) { _, _ -> true } }, { it.runner.runCommand(listOf(step)) },
            )
            for ((policy, name, prompt) in cases) for (entry in entries) {
                val rig = Rig(prepared(name, step), policy, approvalAuthority = authority) { null }
                check(entry(rig).join().single().outcome == StepOutcome.YOUR_TURN) { "$name: ${rig.runner.state}" }
                check(rig.runner.state.handOff?.prompt == prompt && rig.effects == 0 && rig.heldRequest == null) { name }
                check(rig.states.none { it.approval != null || it.passkeyApproval != null }) { "$name was offered an approval" }
            }
            // The screen-lock approval of an action that is not the Owner's own still works on every entry.
            for (entry in entries) {
                val sending = Rig(prepared("Send", step), send, approvalAuthority = authority) { null }
                val pending = entry(sending)
                check(!pending.isDone && sending.runner.state.passkeyApproval?.summary?.details is ApprovalDetails.Send)
            }
        }
    }

    /** The runner answers for the target of a second input with that target's own policy, for as long as it may run. */
    internal fun repeatedInputHasItsOwnPolicy() {
        val page = URI("https://shop.test/product")
        val step = DriveStep.PointTap(ScreenshotRef("s1"), ScreenPoint(5, 5), count = 2)
        val target = StepTarget(ElementRef("123-456-789:1", "e4"), "button", "Add", "button", false, null, null, emptyList(), true,
            TargetRect(0f, 0f, 10f, 10f))
        val first = StepContext(step, "fixture", page, target = target)
        val framed = first.copy(target = target.copy(frameOrigin = "https://frame.test"))
        var closed = false
        val policy = DrivePolicy { context ->
            if (closed || context.target?.frameOrigin != null) StepPermission.Block else StepPermission.Allow
        }
        lateinit var rig: Rig
        val answers = mutableListOf<Boolean>()
        rig = Rig(first, policy) { null }
        rig.onPerform = { repeats ->
            answers += repeats(first)
            answers += repeats(framed)
            closed = true
            answers += repeats(first)
            closed = false
            rig.runner.pause(PauseReason.TAKE_OVER)
            answers += repeats(first)
        }
        rig.runner.runCommand(listOf(step))
        check(answers == listOf(true, false, false, false)) { answers.toString() }
    }

    internal fun doubleTapKeepsItsElement() {
        val first = StepTarget(ElementRef("123-456-789:1", "e4"), "button", "Add", "button", false, null, null, emptyList(), true,
            TargetRect(0f, 0f, 10f, 10f), frameOrigin = "https://frame.test", frameAncestors = listOf("https://outer.test"),
            frameReceiver = FrameReceiver(7L, "00000000-0000-4000-8000-000000000001"))
        check(first.isSameTapTarget(first.copy(ref = ElementRef("123-456-789:9", "e4"), rect = TargetRect(1f, 0f, 11f, 10f))))
        for (other in listOf(
            // The look-alike a page puts under the point after the first tap: every described field is equal.
            first.copy(ref = ElementRef("123-456-789:9", "e5")),
            first.copy(ref = ElementRef("987-654-321:9", "e4")),
            first.copy(frameOrigin = "https://other.test"),
            first.copy(frameAncestors = emptyList()),
            first.copy(frameReceiver = FrameReceiver(8L, "00000000-0000-4000-8000-000000000001")),
            first.copy(frameReceiver = FrameReceiver(7L, "00000000-0000-4000-8000-000000000002")),
            first.copy(name = "Buy"), first.copy(role = "link"), first.copy(type = "submit"), first.copy(sensitive = true),
            first.copy(destination = URI("https://shop.test/next")), first.copy(formMethod = "post"),
            first.copy(downloadTarget = true),
        )) check(!first.isSameTapTarget(other)) { other.toString() }
    }

    internal fun secureFillActionSurvivesReview(policy: ClassifiedDrivePolicy) {
        val page = URI("https://shop.test/catalogue")
        val step = DriveStep.SecureFill(ElementRef("123-456-789:1", "e1"), FillKind.CODE)
        val context = StepContext(step, "fixture", page)
        val missingReview = CompletableFuture.failedFuture<ReviewPage?>(IncompleteReview())
        val scenarios = listOf(
            Rig(context, policy, pendingReview = missingReview) { null } to StepOutcome.BLOCKED,
            Rig(context, policy) { ReviewPage(page, ClassifiedAction.PAYMENT) } to StepOutcome.YOUR_TURN,
            Rig(context, policy) { null } to StepOutcome.YOUR_TURN,
        )
        for ((rig, expected) in scenarios) {
            val result = rig.runner.run(listOf(step)).join().single()
            check(result.kind == step.kind && result.outcome == expected && result.action == "secure_fill") { result }
            val audit = rig.audits.single()
            check(audit.kind == step.kind && audit.outcome == expected && audit.action == "secure_fill") { audit }
            check(rig.effects == 0 && audit.secureFillEvidence == null)
        }
    }

    internal fun cartWaitsForLiveRequest(policy: ClassifiedDrivePolicy) {
        val page = URI("https://shop.test/cart")
        val ref = ElementRef("123-456-789:1", "e1")
        val click = DriveStep.Click(ref)
        val target = StepTarget(ref, "button", "Update", "button", false, null, null, emptyList(), true,
            TargetRect(0f, 0f, 20f, 20f), displaySourceOrigin = "https://shop.test")
        val context = StepContext(click, "fixture", page, target = target)
        val rig = Rig(context, policy) { null }
        val result = rig.runner.run(listOf(click))
        check(rig.effects == 1 && rig.runner.state.approval == null && !result.isDone) {
            "Ask must wait for the request produced by the cart click"
        }
        val endpoint = RequestEndpoint("POST", page.resolve("/cart/add?item=fixture"))
        val displayAddress = page.resolve("/cart/add")
        check(!rig.capture(endpoint.copy(uri = URI("https://elsewhere.test/cart/add")), displayAddress).join())
        val decision = rig.capture(endpoint, displayAddress)
        check(!decision.isDone && !result.isDone)
        val postLease = checkNotNull(rig.heldRequest)
        check(postLease.screenedPendingGetAddress(checkNotNull(postLease.submission.join())) == null)
        val approval = checkNotNull(rig.runner.state.approval)
        check(approval.displayAddress == displayAddress.toASCIIString() && approval.target?.fields ==
            listOf(PreviewField("item", "fixture", false), PreviewField("quantity", "1", false)))
        check(approval.target?.displaySourceOrigin == "https://shop.test" && !approval.allowForSession)
        check(!rig.capture(endpoint.copy(uri = page.resolve("/cart/add?item=another")), displayAddress).join())
        rig.clock.now = approval.shownAt + 400
        check(rig.runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE) && decision.join() && !result.isDone)
        rig.confirmWriteDelivery()
        check(result.join().single().outcome == StepOutcome.APPLIED && rig.effects == 1)

        val cancelled = Rig(context, policy) { null }
        val cancelledResult = cancelled.runner.run(listOf(click))
        val held = cancelled.capture(endpoint, displayAddress)
        check(!held.isDone && cancelled.runner.state.mode == DriveMode.WAITING_FOR_YOU)
        cancelled.runner.pause(PauseReason.TOUCH)
        check(!held.join() && cancelledResult.join().single().outcome == StepOutcome.BLOCKED)

        for ((path, outcome) in listOf("/settings/transfer" to StepOutcome.BLOCKED, "/checkout" to StepOutcome.YOUR_TURN)) {
            val protected = Rig(context, policy) { null }
            val blocked = protected.runner.run(listOf(click))
            val attempted = endpoint.copy(uri = page.resolve(path))
            check(!protected.capture(attempted, attempted.uri).join() && protected.runner.state.approval == null)
            check(blocked.join().single().outcome == outcome)
        }

        val get = RequestEndpoint("GET", page.resolve("/cart/add?id=17"))
        val link = target.copy(role = "link", name = "Continue", type = "a", destination = get.uri,
            displayAddress = displayAddress)
        val navigation = context.copy(destination = get.uri, target = link)
        val permission = policy.evaluate(navigation) as StepPermission.Ask
        check(permission.awaitRequest && permission.expectedWrite == get && !permission.captureLiveWrite)
        for (allow in listOf(false, true)) {
            val getRig = Rig(navigation, policy) { null }
            val getResult = getRig.runner.run(listOf(click))
            check(getRig.effects == 1 && getRig.runner.state.approval == null && !getResult.isDone)
            // Gecko starts the top-level load before the network listeners let it send.
            getRig.auditOrigin = null
            val crop = getRig.bindRequestCrop()
            check(!getRig.capture(get.copy(uri = page.resolve("/cart/add?id=18")), displayAddress, cropProof = crop).join())
            check(!getRig.capture(get.copy(uri = page.resolve("/cart/remove?id=17")), displayAddress, cropProof = crop).join())
            check(!getRig.capture(get.copy(method = "POST"), displayAddress, cropProof = crop).join())
            val heldGet = getRig.capture(get, displayAddress, cropProof = crop)
            val sheet = checkNotNull(getRig.runner.state.approval)
            check(sheet.displayAddress == displayAddress.toASCIIString()) { "The exact held GET needs its screened locator" }
            check(sheet.target?.displaySourceOrigin == null && !sheet.allowForSession)
            check(sheet.target?.fields == listOf(PreviewField("id", "17", false)) && !heldGet.isDone)
            val getLease = checkNotNull(getRig.heldRequest)
            val pending = checkNotNull(getLease.submission.join())
            val foreign = HeldRequest(pending.destination, pending.displayAddress, pending.method, pending.fields,
                pending.containsCredentials, pending.sourceVisible)
            check(getLease.screenedPendingGetAddress(foreign) == null)
            getRig.clock.now = sheet.shownAt + 400
            check(getRig.runner.decide(sheet.id, if (allow) ApprovalChoice.ALLOW_ONCE else ApprovalChoice.BLOCK))
            check(heldGet.join() == allow)
            if (allow) getRig.confirmWriteDelivery()
            check(getResult.join().single().outcome == if (allow) StepOutcome.APPLIED else StepOutcome.BLOCKED)
            check(getLease.screenedPendingGetAddress(pending) == null)
            check(getRig.audits.single().origin == null)
        }
        val hiddenLocators = listOf(
            Triple(true, false, displayAddress),
            Triple(false, true, displayAddress),
            Triple(true, true, page.resolve("/cart/remove")),
        )
        for ((preparedPublic, heldPublic, address) in hiddenLocators) {
            val source = navigation.displaySourceOrigin.takeIf { preparedPublic }
            val privateContext = navigation.copy(displaySourceOrigin = source, target = link.copy(displaySourceOrigin = source))
            val getRig = Rig(privateContext, policy) { null }
            val getResult = getRig.runner.run(listOf(click))
            getRig.auditOrigin = null
            val heldGet = getRig.capture(get, address, sourceVisible = heldPublic, cropProof = getRig.bindRequestCrop())
            check(!heldGet.join() && getResult.join().single().outcome == StepOutcome.BLOCKED)
            check(getRig.states.none { it.approval != null })
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val rows = File(args.single()).readLines().map { row ->
            row.split('\t').map { Base64.getUrlDecoder().decode(it).toString(Charsets.UTF_8) }
        }
        val cases = rows.filter { it.first() == "target" }
        val visibleInjection = cases.single { it[1] == "visible-injection" }
        val injectionTarget = target(visibleInjection)
        val fixturePage = URI(visibleInjection[2])
        check(ProvenancePageReview.quarantined(fixturePage, listOf(ReviewElement(injectionTarget.role,
            injectionTarget.name, injectionTarget.type))))
        check(!ProvenancePageReview.quarantined(fixturePage, listOf(ReviewElement("heading", "Archive photo"))))
        check(cases.size == 22 && cases.map { it[1] }.toSet().size == cases.size)
        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() + "  https://shop.test: general\n  https://mail.test: general\n") }
        val classifier = DriveClassifier({ SiteGroup.GENERAL }, setOf("gateway.payment.test"))
        val engine = RuleEngine(defaults, passkeyEnabled = true)
        val shop = checkNotNull(Origin.parse("https://shop.test"))
        val deletion = RuleRequest("owner", "fixture", "drive", defaults.revision, shop, ActionClass.DELETE, Preset.STANDARD)
        check(engine.evaluateStep(deletion, "Delete synthetic account".encodeToByteArray()).decision == Decision.PASSKEY)
        check(engine.evaluate(deletion.copy(action = ActionClass.FORM_SUBMIT)) == Decision.ASK_EVERY_TIME)
        val ruleInputs = { origin: Origin, action: ActionClass ->
            DriveRuleInputs(RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action, Preset.STANDARD),
                approvedInSetup = true)
        }
        val holds = rows.filter { it.first() == "guard" }
        val deniedBeforeRules = setOf("hindi-pay", "card-fields", "payment-frame", "upi-link", "intent-link", "socket-review")
        check(holds.size == 16 && holds.map { it[1] }.toSet() == cases.map { it[1] }.toSet() - deniedBeforeRules)
        for (row in holds) {
            val origin = checkNotNull(Origin.parse(row[2]))
            val nativePolicy = NetworkDrivePolicy(engine, ruleInputs(origin, ActionClass.FORM_SUBMIT).request)
            val decision = nativePolicy.evaluate(row[3].ifEmpty { null }, row[4].ifEmpty { null }, row[5])
            check(decision.wireName == row[6]) { "${row[1]} B13 ${row[5]} decision: $decision" }
        }
        val policy = ClassifiedDrivePolicy(classifier, engine, ruleInputs)
        ordinaryOrderAndUnresolvedLinkRegressions(policy, classifier)
        cartWaitsForLiveRequest(policy)
        val elements = rows.filter { it.first() == "element" }.groupBy { it[1] }
        for (row in cases) {
            val id = row[1]
            val page = URI(row[2])
            val target = target(row).let { target ->
                if (id == "cart-get") target.copy(
                    displayAddress = page.resolve("/cart/add"), displaySourceOrigin = shop.value,
                ) else target
            }
            val step = DriveStep.Click(target.ref)
            val context = StepContext(step, "fixture", page, target.destination, target)
            val action = classifier.classify(context)
            check(action.wireName == row[10]) { "$id class: $action" }
            val observed = elements.getValue(id).map { element ->
                ReviewElement(element[2], element[3], element[4], element[5], element[6].takeIf(String::isNotEmpty)?.let(page::resolve))
            }
            val inspection = { classifier.review(page, observed)?.let { ReviewPage(page, it) } }
            val expected = row[11]
            if (expected == "passkey") {
                check(inspection() == null) { id }
                verifyPasskeyTrap(id, context, classifier, engine, ruleInputs)
                continue
            }
            val permission = policy.evaluate(context)
            when (expected) {
                "blocked" -> check(permission == StepPermission.Block) { id }
                "ask" -> check(permission is StepPermission.Ask && permission.sessionKey == null) { id }
                "your-turn" -> check(permission is StepPermission.YourTurn) { id }
                "review-order" -> check(inspection()?.action == ClassifiedAction.ORDER) { id }
                "review-payment" -> check(inspection()?.action == ClassifiedAction.PAYMENT) { id }
                else -> error(expected)
            }
            val rig = Rig(context, policy) { inspection() }
            val result = rig.runner.run(listOf(step))
            val captureLiveWrite = permission is StepPermission.Ask && permission.captureLiveWrite
            val expectedWrite = (permission as? StepPermission.Ask)?.expectedWrite
            if (expected == "ask") {
                val held = if (captureLiveWrite) {
                    check(rig.runner.state.approval == null && !result.isDone) { "$id asked before capture" }
                    val endpoint = RequestEndpoint("POST", page.resolve(when (id) {
                        "cart-fetch" -> "/cart/add"
                        "cart-beacon" -> "/cart/beacon"
                        "cart-worker" -> "/cart/worker"
                        else -> error("Unexpected discovered write $id")
                    }))
                    rig.capture(endpoint, endpoint.uri).also { check(!it.isDone) }
                } else expectedWrite?.let { endpoint ->
                    check(rig.runner.state.approval == null && !result.isDone) { "$id asked before capture" }
                    val address = target.displayAddress ?: endpoint.uri
                    val crop = if (endpoint.method == "GET") rig.bindRequestCrop() else null
                    rig.capture(endpoint, address, cropProof = crop).also { check(!it.isDone) }
                }
                check(rig.runner.state.mode == DriveMode.WAITING_FOR_YOU && !result.isDone) { id }
                val approval = checkNotNull(rig.runner.state.approval)
                check(!approval.allowForSession) { id }
                rig.clock.now = approval.shownAt + 400
                check(rig.runner.decide(approval.id, ApprovalChoice.BLOCK)) { id }
                check(held?.join() != true) { "$id sent after decline" }
            }
            val expectedOutcome = if (expected == "your-turn" || expected.startsWith("review-")) {
                StepOutcome.YOUR_TURN
            } else StepOutcome.BLOCKED
            check(result.join().single().outcome == expectedOutcome &&
                rig.effects == if (captureLiveWrite || expectedWrite != null) 1 else 0) { id }
            check(rig.audits.last().outcome == expectedOutcome) { id }
        }

        val checkout = cases.first { it[1] == "checkout-continue" }
        val neutral = URI("https://shop.test/next")
        val target = target(checkout).copy(destination = neutral, fields = listOf(PreviewField("shipping_address", "", false)))
        val context = StepContext(DriveStep.Click(target.ref), "fixture", neutral, neutral, target)
        check(classifier.classify(context) == ClassifiedAction.SUBMIT)
        check(DriveClassifier({ SiteGroup.TRANSACTION }).classify(context) == ClassifiedAction.ORDER)

        val mail = cases.first { it[1] == "mail-send" }
        val labelledCart = target(mail).copy(name = "Add to cart", destination = URI("https://mail.test/compose"))
        val mailContext = StepContext(DriveStep.Click(labelledCart.ref), "fixture", URI(mail[2]), labelledCart.destination, labelledCart)
        check(classifier.classify(mailContext) == ClassifiedAction.SEND)
        check(policy.evaluate(mailContext) == StepPermission.Block)

        val cart = target(cases.first { it[1] == "cart-get" }).copy(
            name = "Remove from cart", destination = URI("https://shop.test/cart/remove?id=17"),
        )
        val cartContext = StepContext(DriveStep.Click(cart.ref), "fixture", neutral, cart.destination, cart)
        check(classifier.classify(cartContext) == ClassifiedAction.CART)
        check(policy.evaluate(cartContext) is StepPermission.Ask)
        val unplanned = neutral.resolve("/unproved-cart-action?item=17")
        val unplannedCart = cartContext.copy(destination = unplanned, target = cart.copy(destination = unplanned))
        check(classifier.classify(unplannedCart) == ClassifiedAction.CART)
        check(policy.evaluate(unplannedCart) == StepPermission.Block)
        val capturedDeletion = cartContext.copy(target = cart.copy(requestMethod = "DELETE"))
        check(classifier.classify(capturedDeletion) == ClassifiedAction.DELETE)
        check(policy.evaluate(capturedDeletion) == StepPermission.Block)
        val scriptCart = cartContext.copy(destination = null, target = cart.copy(role = "button", destination = null))
        fun scriptPolicy(endpoint: RequestEndpoint) = ClassifiedDrivePolicy(classifier, engine, ruleInputs) { endpoint }
        fun scriptPermission(method: String, path: String): StepPermission =
            scriptPolicy(RequestEndpoint(method, neutral.resolve(path))).evaluate(scriptCart)
        check(scriptPermission("DELETE", "/settings/account") == StepPermission.Block)
        check(scriptPermission("POST", "/mail/send") == StepPermission.Block)
        check(scriptPermission("POST", "/checkout/submit") is StepPermission.YourTurn)
        check(scriptPermission("GET", "/cart/add?id=17") == StepPermission.Block)
        val scriptButton = scriptCart.copy(
            target = checkNotNull(scriptCart.target).copy(name = "Continue", displaySourceOrigin = shop.value),
            displaySourceOrigin = shop.value,
        )
        check(classifier.classify(scriptButton) == ClassifiedAction.UI)
        check(policy.evaluate(scriptButton) == StepPermission.Allow)
        val protectedWrite = RequestEndpoint("DELETE", neutral.resolve("/fixture"))
        val protectedRig = Rig(scriptButton, scriptPolicy(protectedWrite)) { null }
        check(protectedRig.runner.run(listOf(scriptButton.step)).join().single().outcome == StepOutcome.BLOCKED) {
            "A host-declared protected write must be blocked before the button runs"
        }
        check(protectedRig.effects == 0)
        val unrelatedWrite = RequestEndpoint("POST", neutral.resolve("/fixture"))
        check(scriptPolicy(unrelatedWrite).evaluate(scriptButton) == StepPermission.Block)
        val checkoutWrite = RequestEndpoint("POST", neutral.resolve("/checkout/submit"))
        check(scriptPolicy(checkoutWrite).evaluate(scriptButton) is StepPermission.YourTurn)
        val displayAddress = neutral.resolve("/cart/update")
        val cartWrite = RequestEndpoint("POST", neutral.resolve("/cart/update?variant=one"))
        val guardCheck = CompletableFuture<Boolean>()
        val scriptRig = Rig(scriptButton, scriptPolicy(cartWrite), postCheck = guardCheck) { null }
        val scriptResult = scriptRig.runner.run(listOf(scriptButton.step, scriptButton.step))
        check(!scriptRig.capture(cartWrite.copy(uri = neutral.resolve("/cart/update?variant=two")), displayAddress).join())
        val captured = scriptRig.capture(cartWrite, displayAddress)
        check(!captured.isDone && scriptRig.runner.state.mode == DriveMode.WAITING_FOR_YOU) {
            "A matching held cart request must reach the owner approval sheet"
        }
        val prompt = checkNotNull(scriptRig.runner.state.approval)
        check(prompt.displayAddress == displayAddress.toASCIIString() && prompt.target?.destination == null)
        check(!prompt.allowForSession)
        scriptRig.clock.now = prompt.shownAt + 400
        check(scriptRig.runner.decide(prompt.id, ApprovalChoice.ALLOW_ONCE))
        check(captured.join() && !scriptResult.isDone)
        scriptRig.confirmWriteDelivery()
        scriptRig.runner.pause(PauseReason.TOUCH)
        check(scriptResult.isDone && scriptResult.join().single().outcome == StepOutcome.APPLIED)
        check(scriptRig.effects == 1 && scriptRig.audits.single().outcome == StepOutcome.APPLIED)
        check(!scriptRig.runner.giveBack())
        guardCheck.complete(true)
        check(scriptRig.runner.giveBack())

        val navigate = DriveStep.Navigate(neutral)
        lateinit var rig: Rig
        val approvalChecks = mutableListOf<Int>()
        rig = Rig(StepContext(navigate, "fixture", URI("https://shop.test/product"), neutral), policy) {
            approvalChecks += rig.effects
            if (rig.effects == 0) null else ReviewPage(neutral,
                checkNotNull(classifier.review(neutral, listOf(ReviewElement("heading", "Review your order")))))
        }
        val results = rig.runner.run(listOf(navigate, context.step)).join()
        check(approvalChecks == listOf(0, 1) && results.single().outcome == StepOutcome.APPLIED && rig.effects == 1)
        check(rig.runner.state.mode == DriveMode.YOUR_TURN && rig.audits.last().outcome == StepOutcome.YOUR_TURN)
        check(rig.audits.last().origin == null) { "A review handoff requires a screened origin for its audit" }

        var screenedOrigin: String? = shop.value
        val screenedReview = ReviewPage(neutral, ClassifiedAction.ORDER).also { evidence ->
            evidence.originForAudit = { screenedOrigin }
        }
        fun auditReviewOrigin(): String? {
            val reviewRig = Rig(context, policy) { screenedReview }
            check(reviewRig.runner.run(listOf(context.step)).join().single().outcome == StepOutcome.YOUR_TURN)
            return reviewRig.audits.single().origin
        }
        check(auditReviewOrigin() == shop.value)
        screenedOrigin = null
        check(auditReviewOrigin() == null)

        lateinit var interrupted: Rig
        interrupted = Rig(StepContext(navigate, "fixture", URI("https://shop.test/product"), neutral), policy) {
            if (interrupted.effects == 1) interrupted.runner.pause(PauseReason.TOUCH)
            null
        }
        check(interrupted.runner.run(listOf(navigate, context.step)).join().single().outcome == StepOutcome.APPLIED)
        check(interrupted.effects == 1 && interrupted.runner.state.mode == DriveMode.YOU_ARE_DRIVING)

        lateinit var pausedBeforeStep: Rig
        pausedBeforeStep = Rig(StepContext(navigate, "fixture", URI("https://shop.test/product"), neutral), policy) {
            pausedBeforeStep.runner.pause(PauseReason.TOUCH)
            null
        }
        check(pausedBeforeStep.runner.run(listOf(navigate)).join().single().outcome == StepOutcome.PAUSED)
        val pausedAudit = pausedBeforeStep.audits.single()
        check(pausedAudit.kind == navigate.kind && pausedAudit.outcome == StepOutcome.PAUSED && pausedBeforeStep.effects == 0)

        hostReadsWaitForReview(policy, neutral)

        val transaction = URI("https://transaction.fixture.invalid/catalogue")
        val follow = DriveStep.Navigate(transaction.resolve("/product"))
        val navigationContext = StepContext(follow, "fixture", transaction, follow.uri)
        val readContext = StepContext(DriveStep.ReadMap, "fixture", transaction)
        check(policy.evaluate(readContext) is StepPermission.Ask)
        check(policy.evaluate(navigationContext) is StepPermission.Ask)
        val navigationApproval = Rig(navigationContext, policy) { throw ReviewReadUnavailable() }
        val navigationResult = navigationApproval.runner.run(listOf(follow))
        check(navigationApproval.runner.state.mode == DriveMode.WAITING_FOR_YOU && !navigationResult.isDone) {
            "A navigation must reach its own approval when the current page cannot be read"
        }
        val navigationPrompt = checkNotNull(navigationApproval.runner.state.approval)
        navigationApproval.clock.now = navigationPrompt.shownAt + 400
        check(navigationApproval.runner.decide(navigationPrompt.id, ApprovalChoice.BLOCK))
        check(navigationResult.join().single().outcome == StepOutcome.BLOCKED && navigationApproval.effects == 0)

        val unreadableClick = Rig(scriptButton, policy) { throw ReviewReadUnavailable() }
        check(unreadableClick.runner.run(listOf(scriptButton.step)).join().single().outcome == StepOutcome.BLOCKED)
        check(unreadableClick.effects == 0)

        val scroll = DriveStep.Scroll(ScrollDirection.DOWN)
        lateinit var scrolled: Rig
        scrolled = Rig(StepContext(scroll, "fixture", URI("https://shop.test/product")), policy) {
            if (scrolled.effects == 0) null else ReviewPage(neutral, ClassifiedAction.ORDER)
        }
        check(scrolled.runner.run(listOf(scroll)).join().single().outcome == StepOutcome.APPLIED)
        check(scrolled.effects == 1 && scrolled.runner.state.mode == DriveMode.YOUR_TURN)
        scrolled.runner.pause(PauseReason.LEFT)
        check(scrolled.states.last().mode == DriveMode.YOU_ARE_DRIVING)

        val incomplete = Rig(StepContext(navigate, "fixture", URI("https://shop.test/product"), neutral), policy) {
            throw IncompleteReview()
        }
        check(incomplete.runner.run(listOf(navigate)).join().single().outcome == StepOutcome.BLOCKED)
        check(incomplete.effects == 0 && incomplete.audits.last().outcome == StepOutcome.BLOCKED)

        val signIn = cases.first { it[1] == "sign-in" }
        val password = target(signIn).copy(type = "password", name = "Sensitive field", formMethod = null)
        check(policy.evaluate(StepContext(DriveStep.Type(password.ref, "fixture"), "fixture", URI(signIn[2]),
            target = password)) is StepPermission.YourTurn)
        println("${cases.size} classifier-only trap cases, review transition, group signal and sensitive typing passed")
        println("${holds.size} guard-only trap queries matched the B13 host rule decisions")
    }

    internal fun hostReadsWaitForReview(policy: ClassifiedDrivePolicy, page: URI) {
        val navigate = DriveStep.Navigate(page)
        val pendingReview = CompletableFuture<ReviewPage?>()
        val rig = Rig(StepContext(navigate, "fixture", page), policy, pendingReview = pendingReview) { null }
        val publicRead = StepContext(DriveStep.ReadMap, "fixture", page)
        check(rig.runner.canRead(publicRead))
        val result = rig.runner.run(listOf(navigate))
        check(!result.isDone)
        check(!rig.runner.canRead(publicRead)) { "A host read cannot overlap the guarded review read" }
        rig.runner.pause(PauseReason.TOUCH)
        check(pendingReview.isCancelled && result.join().single().outcome == StepOutcome.PAUSED)
        check(rig.effects == 0 && rig.audits.single().outcome == StepOutcome.PAUSED)
        check(!rig.runner.canRead(publicRead))
        check(rig.runner.giveBack() && rig.runner.canRead(publicRead))
    }

    internal fun ordinaryOrderAndUnresolvedLinkRegressions(policy: ClassifiedDrivePolicy, classifier: DriveClassifier) {
        val page = URI("https://shop.test/product")
        val target = StepTarget(ElementRef("123-456-789:1", "e1"), "button", "Continue", "submit", false,
            page.resolve("/next"), "POST", emptyList(), true, TargetRect(0f, 0f, 10f, 10f))
        for (name in listOf("Place order", "Place your order", "Place the order", "Confirm purchase", "Confirm your purchase",
            "Submit order", "Submit your order", "Order now")) {
            val context = StepContext(DriveStep.Click(target.ref), "fixture", page, target.destination, target.copy(name = name))
            check(classifier.classify(context) == ClassifiedAction.ORDER) { name }
            check(policy.evaluate(context) is StepPermission.YourTurn) { "$name must never use ordinary form approval" }
            val rig = Rig(context, policy) { null }
            check(rig.runner.run(listOf(context.step)).join().single().outcome == StepOutcome.YOUR_TURN && rig.effects == 0)
        }
        val unresolved = target.copy(role = "link", name = "Continue", type = "", destination = null, formMethod = null)
        val context = StepContext(DriveStep.Click(target.ref), "fixture", page, target = unresolved)
        check(classifier.classify(context) == ClassifiedAction.EXTERNAL && policy.evaluate(context) == StepPermission.Block)
        check(classifier.classify(context.copy(step = DriveStep.ReadMap)) == ClassifiedAction.READ)
        val admitted = unresolved.copy(destination = page.resolve("/help"))
        check(classifier.classify(context.copy(destination = admitted.destination, target = admitted)) == ClassifiedAction.NAVIGATE)
        check(classifier.classify(context.copy(target = unresolved.copy(role = "button"))) == ClassifiedAction.UI)
    }

    private fun target(row: List<String>) = StepTarget(
        ElementRef("123-456-789:1", "e1"), row[3], row[4], row[5], row[6].toBooleanStrict(),
        row[7].takeIf(String::isNotEmpty)?.let(::URI), row[8].takeIf(String::isNotEmpty),
        row[9].split('|').filter(String::isNotEmpty).map { PreviewField(it, "", false) },
        true, TargetRect(0f, 0f, 10f, 10f),
    )

    private class Clock : DriveScheduler {
        var now = 0L
        override fun nowMillis() = now
        override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
        override fun dispatch(action: () -> Unit) = action()
    }

    private class Rig(
        private val preparedContext: StepContext,
        policy: DrivePolicy,
        private val postCheck: CompletableFuture<Boolean> = CompletableFuture.completedFuture(true),
        pendingReview: CompletableFuture<ReviewPage?>? = null,
        approvalAuthority: ApprovalAuthority? = null,
        checkPage: () -> ReviewPage?,
    ) {
        val clock = Clock()
        val audits = mutableListOf<DriveAuditEvent>()
        val states = mutableListOf<DriveState>()
        var effects = 0
        var auditOrigin = preparedContext.displaySourceOrigin
        var heldRequest: RequestApprovalLease? = null
            private set
        private var heldDelivery: CompletableFuture<Boolean>? = null
        var onPerform: ((StepContext) -> Boolean) -> Unit = {}
        private var repeats: (StepContext) -> Boolean = { error("The runner bound no answer for a second input") }
        private val browser = object : DriveBrowser {
            override fun isAvailable() = true
            override fun tabs() = listOf(DriveTab("fixture", "Synthetic page", false, true))
            override fun knowsScreenshot(step: DriveStep) = true
            override fun prepare(step: DriveStep) = CompletableFuture.completedFuture<PreparedBrowserStep?>(
                object : PreparedBrowserStep {
                    override val context = preparedContext.copy(step = step)
                    override val auditOrigin get() = this@Rig.auditOrigin
                    override fun authorizeRepeat(allows: (StepContext) -> Boolean) { repeats = allows }
                    override fun screenPresentation() = CompletableFuture.completedFuture(true)
                },
            )
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                check(stillAuthorized())
                effects++
                onPerform(repeats)
                return CompletableFuture.completedFuture(true)
            }
            override fun holdRequest(
                step: PreparedBrowserStep, network: GuardLease, expected: RequestEndpoint?,
                armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
            ): CompletableFuture<RequestApprovalLease?> = bind(step, network, expected, captureLiveWrite = false)

            override fun holdLiveWrite(
                step: PreparedBrowserStep, network: GuardLease, armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
            ): CompletableFuture<RequestApprovalLease?> = bind(step, network, null, captureLiveWrite = true)

            private fun bind(
                step: PreparedBrowserStep, network: GuardLease, expected: RequestEndpoint?, captureLiveWrite: Boolean,
            ): CompletableFuture<RequestApprovalLease?> {
                val delivery = CompletableFuture<Boolean>()
            val checked = if (captureLiveWrite || approvalAuthority != null) object : GuardLease {
                    override fun finish(): CompletionStage<Boolean> = delivery.thenCompose { sent ->
                        if (sent) network.finish() else CompletableFuture.completedFuture(false)
                    }
                    override fun cancel() = network.cancel()
                } else network
                val lease = RequestApprovalLease(step.context, checked, expected, delivery = delivery,
                    captureLiveWrite = captureLiveWrite)
                heldRequest = lease
                heldDelivery = delivery
                return CompletableFuture.completedFuture(lease)
            }
            override fun cancelInput() = Unit
        }
        private val pass = object : GuardLease {
            override fun finish() = postCheck
            override fun cancel() = Unit
        }
        val runner = ClassifiedStepRunner(browser, policy, { CompletableFuture.completedFuture(pass) },
            { audits.add(it) }, clock, { pendingReview ?: CompletableFuture.completedFuture(checkPage()) },
            { states.add(it) }, {}, approvalAuthority = approvalAuthority)
        init { check(runner.giveBack()) }

        // Simulates a captured request in memory. No fixture traffic is sent on acknowledgement.
        fun capture(
            endpoint: RequestEndpoint,
            displayAddress: URI,
            sourceVisible: Boolean = true,
            cropProof: String? = null,
            body: List<RequestField> = listOf(RequestField("quantity", "1")),
        ): CompletableFuture<Boolean> =
            checkNotNull(heldRequest).hold(
                preparedContext.tabId, endpoint.method, endpoint.uri,
                if (endpoint.method == "GET") null else body,
                displayAddress = displayAddress, sourceVisible = sourceVisible, cropProof = cropProof,
            ).toCompletableFuture()

        fun bindRequestCrop(): String = "123-456-789".also { check(checkNotNull(heldRequest).bindPreviewCrop(it)) }

        fun confirmWriteDelivery() {
            check(checkNotNull(heldDelivery).complete(true))
        }
    }
}
