// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.ApprovalRequest
import org.lemma.browser.agent.DriveApprovalMetadata
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.FrameReceiver
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.PreviewValueType
import org.lemma.browser.agent.RequestApprovalLease
import org.lemma.browser.agent.RequestField
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScreenshotRef
import org.lemma.browser.agent.StepChanges
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepControl
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepSettlement
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.UnprovedNames
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalRequestCommitment
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.RuleDefaults
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * B48 · the point, key, typed-text and wait steps are classified, site-listed and request-gated exactly as the ref
 * step on the same element would be, never by the NAVIGATE default; a provider frame hands off every step; and the
 * runner bounds, batch rule, refusal codes and settlement reporting hold. Runs without a browser.
 */
object B48PolicyCheck {
    private val page = URI("https://shop.test/product")
    private val ref = ElementRef("123-456-789:1", "e1")
    private val rect = TargetRect(0f, 0f, 10f, 10f)
    private val shot = ScreenshotRef("s1")
    private val at = ScreenPoint(40, 60)

    private fun target(
        role: String, name: String, type: String = "", sensitive: Boolean = false, form: String? = null,
        destination: URI? = null, frameOrigin: String? = null,
    ) = StepTarget(ref, role, name, type, sensitive, destination ?: form?.let { URI("https://shop.test/subscribe") }, form,
        emptyList(), true, rect, frameOrigin = frameOrigin)

    private fun check(condition: Boolean, message: () -> String) {
        if (!condition) throw AssertionError(message())
    }

    fun run(defaults: RuleDefaults) {
        val requested = mutableListOf<ActionClass>()
        val engine = RuleEngine(defaults)
        val inputs = { origin: org.lemma.browser.rules.Origin, action: ActionClass ->
            requested += action
            DriveRuleInputs(RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action, Preset.STANDARD),
                approvedInSetup = true)
        }
        val base = DriveRulePolicy(engine, inputs) { t ->
            when {
                t.type == "checkbox" || t.type == "radio" || t.type == "range" -> ActionClass.FIELD_EDIT
                else -> ActionClass.READ
            }
        }
        fun action(step: DriveStep, target: StepTarget?): ActionClass? {
            requested.clear()
            base.evaluate(StepContext(step, "t1", page, target?.destination, target))
            return requested.firstOrNull()
        }

        // 1. A tap on an element is the click on that element, by every route the policy has.
        val button = target("button", "Details")
        check(action(DriveStep.PointTap(shot, at), button) == action(DriveStep.Click(ref), button)) { "tap is not a click" }
        check(action(DriveStep.PointTap(shot, at), button) == ActionClass.READ) { "a plain tap is a read-class action" }
        val region = target("region", "")
        check(action(DriveStep.PointTap(shot, at), region) == ActionClass.READ) { "a tap on a canvas is UI, not NAVIGATE" }
        val submit = target("button", "Subscribe", type = "submit", form = "post")
        check(action(DriveStep.PointTap(shot, at), submit) == ActionClass.FORM_SUBMIT) { "a tap on a submit is a form submit" }
        check(action(DriveStep.PointTap(shot, at), submit) == action(DriveStep.Click(ref), submit)) { "submit differs from click" }

        // 2. A scroll, a wait, a drag and typed text have their own branches.
        check(action(DriveStep.PointScroll(shot, at, 0, 300), button) == ActionClass.READ) { "scroll_at is a read" }
        check(action(DriveStep.Wait(500), null) == ActionClass.READ) { "wait is a read" }
        check(action(DriveStep.TypeFocused("Pune"), target("textbox", "City", "text")) == ActionClass.FIELD_EDIT) { "typing is an edit" }
        val slider = target("slider", "Volume", type = "range")
        check(action(DriveStep.PointDrag(shot, at, ScreenPoint(90, 60)), slider) == ActionClass.FIELD_EDIT) { "a drag of a range is an edit" }
        check(action(DriveStep.PointDrag(shot, at, ScreenPoint(90, 60)), button) == ActionClass.READ) { "a drag never submits" }
        check(action(DriveStep.PointDrag(shot, at, ScreenPoint(90, 60)), submit) == ActionClass.READ) { "a drag onto a form never submits" }

        // 3. Keys: Enter in a form is that form's submit; Space on a submit control too; anything else is UI.
        val search = target("textbox", "Search", "search", form = "get")
        check(action(DriveStep.Key(DriveKey.ENTER), search) == ActionClass.FORM_SUBMIT) { "Enter in a form is its submit" }
        check(action(DriveStep.Key(DriveKey.ESCAPE), search) == ActionClass.READ) { "Escape is UI" }
        check(action(DriveStep.Key(DriveKey.TAB), search) == ActionClass.READ) { "Tab is UI" }
        check(action(DriveStep.Key(DriveKey.SPACE), submit) == ActionClass.FORM_SUBMIT) { "Space on a submit is its submit" }
        check(action(DriveStep.Key(DriveKey.SPACE), search) == ActionClass.READ) { "Space in a field is UI" }
        check(action(DriveStep.Key(DriveKey.ENTER), null) == null) { "a key with no recipient asks for nothing" }
        check(base.evaluate(StepContext(DriveStep.Key(DriveKey.ENTER), "t1", page)) == StepPermission.Block) { "a key needs a recipient" }

        // 4. The classified policy: the same hand-offs for a point and a key as for a click.
        val classifier = DriveClassifier({ org.lemma.browser.rules.SiteGroup.GENERAL })
        val policy = ClassifiedDrivePolicy(classifier, engine, inputs)
        val order = target("button", "Place order")
        val orderTap = policy.evaluate(StepContext(DriveStep.PointTap(shot, at), "t1", page, null, order))
        check(orderTap == policy.evaluate(StepContext(DriveStep.Click(ref), "t1", page, null, order)) &&
            orderTap is StepPermission.YourTurn) { "Place order by a tap must hand off like a click: $orderTap" }
        val password = target("textbox", "Password", "password", sensitive = true)
        for (step in listOf(DriveStep.PointTap(shot, at), DriveStep.Key(DriveKey.ENTER), DriveStep.TypeFocused("x"))) {
            val decision = policy.evaluate(StepContext(step, "t1", page, null, password))
            check(decision is StepPermission.YourTurn) { "${step.kind} on a secret must hand off: $decision" }
        }
        check(policy.evaluate(StepContext(DriveStep.PointTap(shot, at), "t1", page, null, button)) == StepPermission.Allow) {
            "an ordinary tap is allowed by the site list"
        }
        val enter = policy.evaluate(StepContext(DriveStep.Key(DriveKey.ENTER), "t1", page, null, search))
        check(enter is StepPermission.Ask && enter.awaitRequest || enter is StepPermission.AllowRequest) {
            "Enter in a form waits for its request like the submit: $enter"
        }

        // 5. A payment, sign-in or human-check frame hands off every step, whatever it is.
        val frames = mapOf(
            "https://js.stripe.com" to "Complete the payment yourself",
            "https://accounts.google.com" to "Sign in yourself",
            "https://www.google.com/recaptcha" to "Complete the check yourself",
            "https://hcaptcha.com" to "Complete the check yourself",
        )
        for ((origin, prompt) in frames) {
            for (step in listOf(DriveStep.PointTap(shot, at), DriveStep.PointDrag(shot, at, ScreenPoint(90, 60)),
                DriveStep.PointScroll(shot, at, 0, 100), DriveStep.Key(DriveKey.ENTER), DriveStep.TypeFocused("x"))) {
                val decision = policy.evaluate(StepContext(step, "t1", page, frameOrigin = origin))
                check(decision is StepPermission.YourTurn && decision.prompt == prompt) { "$origin ${step.kind}: $decision" }
                val inside = policy.evaluate(StepContext(step, "t1", page, null, target("button", "Pay", frameOrigin = origin)))
                check(inside is StepPermission.YourTurn && inside.prompt == prompt) { "$origin target ${step.kind}: $inside" }
            }
        }
        check(policy.evaluate(StepContext(DriveStep.PointTap(shot, at), "t1", page, frameOrigin = "https://widget.example")) ==
            StepPermission.Block) { "a point in an unproven or unlisted frame is refused" }

        // 5b. Input routed into a frame (Part E Done 3): a ref step, typed text, a key or focused typing on a target
        // in a provider frame pauses with the frame's hand-off before any input; the same step on an unlisted frame
        // is refused; the top document's own origin is not a frame.
        val option = ElementRef("123-456-789:1", "e2")
        val refSteps = listOf(DriveStep.Click(ref), DriveStep.Type(ref, "Pune"), DriveStep.Select(ref, option),
            DriveStep.Check(ref, true))
        for ((origin, prompt) in frames) {
            for (step in refSteps) {
                val decision = policy.evaluate(StepContext(step, "t1", page, null, target("textbox", "City", frameOrigin = origin)))
                check(decision is StepPermission.YourTurn && decision.prompt == prompt) { "$origin ${step.kind} in a frame: $decision" }
            }
        }
        for (step in refSteps) {
            check(policy.evaluate(StepContext(step, "t1", page, null, target("textbox", "City", frameOrigin = "https://widget.example"))) ==
                StepPermission.Block) { "${step.kind} in an unlisted frame is refused" }
        }
        // A frame whose origin is not a web origin the rules know is never judged by the top document's identity.
        check(policy.evaluate(StepContext(DriveStep.Type(ref, "x"), "t1", page, null, target("textbox", "City", frameOrigin = "not an origin"))) ==
            StepPermission.Block) { "a malformed frame origin is refused" }
        nestedRoutesAndHeldFormsFollowPolicy(policy, submit)
        cartFramesFollowSiteList(policy)

        humanChecks(classifier, policy)
        val plain = DriveRulePolicy(engine, inputs) { t ->
            when (t.name) {
                "Log in" -> ActionClass.SIGN_IN
                "Create account" -> ActionClass.ACCOUNT_CREATE
                "Send" -> ActionClass.SEND
                "Delete" -> ActionClass.DELETE
                "Edit profile" -> ActionClass.ACCOUNT_CHANGE
                else -> if (t.type == "range") ActionClass.FIELD_EDIT else ActionClass.READ
            }
        }
        val seats = mapOf("plain" to plain.withOwnerActions(), "classified" to policy.withOwnerActions { true })
        for ((seat, rules) in seats) {
            keysFollowTheirControl(seat, rules)
            slidersFollowTheirName(seat, rules)
            everyNameCounts(seat, rules)
            everyRuleReadsEveryName(seat, rules)
        }
        everyNameNeedsTheApprovalKey(defaults)
        // A purchase is found behind another name, also where the host's classifier knows neither.
        val open = DriveRulePolicy(engine, inputs) { ActionClass.READ }.withOwnerActions()
        for ((name, others) in listOf("" to listOf("Log in", "Pay now"), "Log in" to listOf("Pay now"), "Pay now" to listOf("Log in"))) {
            val button = target("button", name, "button").copy(unproved = UnprovedNames(others))
            val field = target("textbox", "Pay now", "text", form = "post").copy(reached = StepControl("button", "Log in"))
            for ((step, control) in listOf(DriveStep.Click(ref) to button, DriveStep.Key(DriveKey.ENTER) to field)) {
                val decision = open.evaluate(StepContext(step, "t1", page, control.destination, control))
                check(decision is StepPermission.YourTurn && decision.prompt == "Complete the payment yourself") { "$name $others: $decision" }
            }
        }
        runnerChecks()
        println("B48 point, key, wait and typed-text policy and runner checks passed")
    }

    private fun cartFramesFollowSiteList(policy: ClassifiedDrivePolicy) {
        val cart = target("button", "Add to cart", type = "submit", form = "post",
            destination = URI("https://shop.test/cart/add"), frameOrigin = "https://shop.test")
            .copy(frameReceiver = FrameReceiver(7, "fixture-child"))
        for (step in listOf(DriveStep.Click(ref), DriveStep.PointTap(shot, at))) {
            fun evaluate(t: StepTarget) = policy.evaluate(StepContext(step, "t1", page, t.destination, t))
            val admitted = evaluate(cart)
            check(admitted is StepPermission.Ask && admitted.awaitRequest) {
                "${step.kind} must ask for cart approval and hold the request"
            }
            for (origin in listOf("https://widget.example", "not an origin")) {
                check(evaluate(cart.copy(frameOrigin = origin)) == StepPermission.Block) {
                    "${step.kind} cart actions require an admitted child"
                }
                check(evaluate(cart.copy(frameAncestors = listOf("https://shop.test", origin))) == StepPermission.Block) {
                    "${step.kind} cart actions require every ancestor to be admitted"
                }
            }
            check(evaluate(cart.copy(frameReceiver = null)) == StepPermission.Block) {
                "${step.kind} cart submissions require an authenticated receiver"
            }
            val provider = evaluate(cart.copy(frameAncestors = listOf("https://js.stripe.com")))
            check(provider is StepPermission.YourTurn && provider.prompt == "Complete the payment yourself") {
                "${step.kind} must preserve provider hand-off"
            }
        }
    }

    private fun nestedRoutesAndHeldFormsFollowPolicy(policy: ClassifiedDrivePolicy, submit: StepTarget) {
        val authenticated = submit.copy(frameOrigin = "https://shop.test", frameReceiver = FrameReceiver(7, "fixture-child"))
        val click = DriveStep.Click(ref)
        fun evaluate(step: DriveStep, target: StepTarget) = policy.evaluate(StepContext(step, "t1", page, target.destination, target))
        val held = evaluate(click, authenticated)
        check(held is StepPermission.Ask && held.awaitRequest || held is StepPermission.AllowRequest) {
            "Part E Done 3: an admitted native child form must enter the request gate: $held"
        }
        check(evaluate(DriveStep.Key(DriveKey.SPACE), authenticated) == held) {
            "An activating key must use the same gate as the frame's submit button"
        }
        check(evaluate(click, authenticated.copy(frameReceiver = null)) == StepPermission.Block) {
            "A frame origin alone must not authorize a held submission"
        }
        check(evaluate(click, authenticated.copy(frameAncestors = listOf("https://widget.example"))) == StepPermission.Block) {
            "The site's admission must cover each containing frame"
        }
        val handoff = evaluate(click, authenticated.copy(frameAncestors = listOf("https://js.stripe.com")))
        check(handoff is StepPermission.YourTurn && handoff.prompt == "Complete the payment yourself") {
            "A provider ancestor must hand off before its ordinary-looking child can act"
        }
    }

    /** What the seat does with one step on [target]: its result, and whether any input was sent. */
    private fun drive(rules: DrivePolicy, step: DriveStep, target: StepTarget): Pair<StepOutcome, StepRunner> {
        val browser = object : DriveBrowser by Browser() {
            var sent = false
            override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> = CompletableFuture.completedFuture(
                object : PreparedBrowserStep { override val context = StepContext(step, "t1", page, target.destination, target) })
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
                sent = true
                return CompletableFuture.completedFuture(stillAuthorized())
            }
        }
        val runner = StepRunner(browser, rules, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }, {}, scheduler)
        check(runner.giveBack()) { "the runner must start" }
        val outcome = runner.run(listOf(step)).get().single().outcome
        check(browser.sent == (outcome == StepOutcome.APPLIED)) { "${step.kind} on ${target.name}: $outcome, sent ${browser.sent}" }
        return outcome to runner
    }

    /** Enter follows the control it presses: it is decided as a tap on that button, on either seat. */
    private fun keysFollowTheirControl(seat: String, rules: DrivePolicy) {
        val enter = DriveStep.Key(DriveKey.ENTER)
        fun evaluate(step: DriveStep, target: StepTarget) = rules.evaluate(StepContext(step, "t1", page, target.destination, target))
        val button = target("button", "", "submit", form = "post")
        for ((role, type) in listOf("textbox" to "text", "searchbox" to "search", "textbox" to "email", "spinbutton" to "number",
            "textbox" to "date", "checkbox" to "checkbox", "radio" to "radio")) {
            val field = target(role, "Coupon code", type, form = "post")
            for ((name, prompt) in mapOf("Place order" to "Place the order yourself", "Pay now" to "Complete the payment yourself",
                "Log in" to "Sign in yourself")) {
                val pressed = field.copy(reached = StepControl("button", name))
                val decision = evaluate(enter, pressed)
                check(decision == evaluate(DriveStep.PointTap(shot, at), button.copy(name = name)) &&
                    decision is StepPermission.YourTurn && decision.prompt == prompt) { "$seat $type $name: $decision" }
                check(drive(rules, enter, pressed).second.state.handOff?.prompt == prompt) { "$seat $type $name must pause first" }
            }
            check(evaluate(enter, field.copy(reached = StepControl("button", "Create account"))) == StepPermission.Block) {
                "$seat $type: an account is not created by a key"
            }
            for (name in listOf("Subscribe", "")) {
                val decision = evaluate(enter, field.copy(reached = StepControl("button", name)))
                check(decision is StepPermission.Ask && decision.awaitRequest && decision == evaluate(enter, field)) {
                    "$seat $type $name: $decision"
                }
            }
        }
        val search = target("searchbox", "Search", "search", form = "get").copy(reached = StepControl("button", "Search"))
        val found = evaluate(enter, search)
        check(found is StepPermission.Ask && found.awaitRequest || found is StepPermission.AllowRequest) { "$seat search: $found" }
        // A focused button whose caption is not proved is known by its own text.
        for (key in listOf(DriveKey.ENTER, DriveKey.SPACE)) for (own in listOf(button, button.copy(type = "button", formMethod = null, destination = null))) {
            for (pressed in listOf(own.copy(reached = StepControl("button", "Place order")), own.copy(unproved = UnprovedNames(listOf("Place order"))))) {
                val decision = evaluate(DriveStep.Key(key), pressed)
                check(decision is StepPermission.YourTurn && decision.prompt == "Place the order yourself") { "$seat ${key.wireName}: $decision" }
            }
        }
        // The field's own name still counts, and another key presses nothing.
        check(evaluate(enter, search.copy(name = "Pay now")) is StepPermission.YourTurn) { "$seat: the field's own name" }
        check(rules.evaluate(StepContext(enter, "t1", page, null, target("textbox", "Note", "text"))) == StepPermission.Allow)
    }

    /** An order, a payment and a sign-in are the Owner's by any name of the control, on either seat. */
    private fun everyNameCounts(seat: String, rules: DrivePolicy) {
        fun evaluate(step: DriveStep, target: StepTarget) = rules.evaluate(StepContext(step, "t1", page, target.destination, target))
        val drag = DriveStep.PointDrag(shot, at, ScreenPoint(90, 60))
        val enter = DriveStep.Key(DriveKey.ENTER)
        val steps = listOf(DriveStep.Click(ref), DriveStep.PointTap(shot, at), enter, DriveStep.Key(DriveKey.SPACE), drag)
        val controls = listOf(target("button", "", "submit", form = "post"), target("button", "", "button"))
        val field = target("textbox", "Coupon code", "text", form = "post")
        val area = target("region", "")
        val kept = UnprovedNames(emptyList(), cleared = false)
        val prompts = mapOf("Place order" to "Place the order yourself", "Pay now" to "Complete the payment yourself",
            "Log in" to "Sign in yourself")
        fun handsOff(step: DriveStep, target: StepTarget, prompt: String) {
            val (outcome, runner) = drive(rules, step, target)
            check(outcome == StepOutcome.YOUR_TURN && runner.state.handOff?.prompt == prompt) {
                "$seat ${step.kind} ${target.type} ${target.unproved ?: target.reached}: $outcome"
            }
        }
        for ((name, prompt) in prompts) {
            val names = UnprovedNames(listOf("Volume", name))
            for (control in controls) for (step in steps) {
                handsOff(step, control.copy(unproved = names), prompt)
                handsOff(step, control.copy(name = "Continue", unproved = names), prompt)
                check(evaluate(step, control.copy(unproved = names)) == evaluate(step, control.copy(name = name))) { "$seat ${step.kind} $name" }
            }
            handsOff(enter, field.copy(reached = StepControl("button", "", names)), prompt)
            if (name != "Log in") handsOff(drag, area.copy(reached = StepControl("button", "", names)), prompt)
        }
        val private = "Enter sensitive information yourself"
        for (control in controls) for (step in steps) handsOff(step, control.copy(unproved = kept), private)
        handsOff(enter, field.copy(reached = StepControl("button", "", kept)), private)
        handsOff(drag, area.copy(reached = StepControl("button", "", kept)), private)
        // Any other name changes nothing.
        val volume = UnprovedNames(listOf("Volume"))
        for (control in controls) for (step in steps) {
            val decision = evaluate(step, control.copy(unproved = volume))
            check(decision == evaluate(step, control)) { "$seat ${step.kind}: $decision" }
            check(if (control.formMethod == null) decision == StepPermission.Allow else decision !is StepPermission.YourTurn &&
                decision != StepPermission.Block) { "$seat ${step.kind} ${control.type}: $decision" }
        }
        check(evaluate(enter, field.copy(reached = StepControl("button", "", volume))) == evaluate(enter, field.copy(reached = StepControl("button", ""))))
        for (names in listOf(kept, UnprovedNames(listOf("Pay now")))) {
            val scroll = evaluate(DriveStep.PointScroll(shot, at, 0, 100), controls.last().copy(unproved = names))
            check(scroll == StepPermission.Allow) { "$seat: a scroll that starts on a button moves the page" }
        }
    }

    /** A step is decided as the same step on a control with that name proved, for every rule that reads a name. */
    private fun everyRuleReadsEveryName(seat: String, rules: DrivePolicy) {
        fun evaluate(step: DriveStep, target: StepTarget) = rules.evaluate(StepContext(step, "t1", page, target.destination, target))
        val drag = DriveStep.PointDrag(shot, at, ScreenPoint(90, 60))
        val steps = listOf(DriveStep.Click(ref), DriveStep.PointTap(shot, at), DriveStep.Key(DriveKey.ENTER),
            DriveStep.Key(DriveKey.SPACE), drag)
        val script = target("button", "", "button")
        val field = target("textbox", "Coupon code", "text", form = "post")
        val area = target("region", "")
        val names = listOf("Delete", "Send", "Create account", "Edit profile", "Add to cart", "Volume")
        val differs = names.flatMap { name ->
            val other = UnprovedNames(listOf("Now", name))
            val pairs = steps.flatMap { step ->
                listOf(script, target("button", "", "submit", form = "post"), target("checkbox", "", "checkbox")).map { control ->
                    Triple(step, control.copy(unproved = other), control.copy(name = name))
                }
            } + listOf(
                Triple(steps[2], field.copy(reached = StepControl("button", "", other)), field.copy(reached = StepControl("button", name))),
                Triple(drag, area.copy(reached = StepControl("button", "", other)), area.copy(reached = StepControl("button", name))),
            )
            pairs.filter { (step, unproved, proved) -> evaluate(step, unproved) != evaluate(step, proved) }
                .map { (step, unproved, proved) -> "$name ${step.kind} ${unproved.type}: ${evaluate(step, unproved)}, not ${evaluate(step, proved)}" }
        }
        check(differs.isEmpty()) { seat + differs.joinToString("\n  ", "\n  ") }
        // Only a rule of the host knows a cart on the plain seat.
        for (name in names - "Volume" - (if (seat == "plain") setOf("Add to cart") else emptySet())) {
            val decision = evaluate(steps[0], script.copy(unproved = UnprovedNames(listOf(name))))
            check(decision == StepPermission.Block || name == "Add to cart" && decision is StepPermission.Ask) { "$seat $name: $decision" }
        }
        check(evaluate(steps[0], script.copy(unproved = UnprovedNames(listOf("Volume")))) == StepPermission.Allow) { seat }
    }

    /** Where the Owner's approval key is enrolled, any name of the control asks for it, on either seat. */
    private fun everyNameNeedsTheApprovalKey(defaults: RuleDefaults) {
        val request = ApprovalRequest("DELETE", URI("https://shop.test/list/item"),
            listOf(RequestField("item", "\"fixture-item\"", PreviewValueType.JSON_STRING)))
        val metadata = DriveApprovalMetadata(ApprovalDetails.Delete(listOf("Fixture item")), request)
        val engine = RuleEngine(defaults, passkeyEnabled = true)
        val inputs = { origin: org.lemma.browser.rules.Origin, action: ActionClass ->
            DriveRuleInputs(RuleRequest("owner", "phone", "drive", defaults.revision, origin, action, Preset.STANDARD), approvedInSetup = true)
        }
        val seats = mapOf(
            "plain" to DriveRulePolicy(engine, inputs, approvalMetadata = { metadata }, passkeyEnabled = true) {
                if (it.name == "Delete") ActionClass.DELETE else ActionClass.READ
            }.withOwnerActions(),
            "classified" to ClassifiedDrivePolicy(DriveClassifier(), engine, inputs, approvalMetadata = { metadata }, passkeyEnabled = true)
                .withOwnerActions { true },
        )
        val button = target("button", "", "button").copy(displaySourceOrigin = "https://shop.test")
        for ((seat, rules) in seats) for (step in listOf(DriveStep.Click(ref), DriveStep.PointTap(shot, at))) {
            fun evaluate(target: StepTarget) = rules.evaluate(StepContext(step, "t1", page, target = target,
                approvalStepId = "fixture-step", approvalRequestBinder = ApprovalRequestCommitment.Binder()))
            check(evaluate(button.copy(name = "Delete")) is StepPermission.Passkey) { "$seat ${step.kind}" }
            check(evaluate(button.copy(unproved = UnprovedNames(listOf("Delete")))) is StepPermission.Passkey) { "$seat ${step.kind} other name" }
            check(evaluate(button.copy(unproved = UnprovedNames(listOf("Volume")))) == StepPermission.Allow) { "$seat ${step.kind} Volume" }
        }
    }

    /** A slider follows its name, whatever step reaches it, and so does the control a drag ends on. */
    private fun slidersFollowTheirName(seat: String, rules: DrivePolicy) {
        val away = ScreenPoint(90, 60)
        val steps = listOf(DriveStep.PointTap(shot, at), DriveStep.PointDrag(shot, at, away), DriveStep.Key(DriveKey.END),
            DriveStep.Key(DriveKey.ARROW_RIGHT), DriveStep.PointScroll(shot, at, 0, 100), DriveStep.Click(ref), DriveStep.Type(ref, "100"))
        val names = mapOf("Slide to pay" to "Complete the payment yourself", "Swipe to place order" to "Place the order yourself")
        for ((name, prompt) in names) {
            for (type in listOf("div", "range")) for (step in steps) {
                val (outcome, runner) = drive(rules, step, target("slider", name, type))
                check(outcome == StepOutcome.YOUR_TURN && runner.state.handOff?.prompt == prompt) { "$seat $type ${step.kind} $name: $outcome" }
            }
            val (outcome, runner) = drive(rules, DriveStep.PointDrag(shot, at, away), target("button", name))
            check(outcome == StepOutcome.YOUR_TURN && runner.state.handOff?.prompt == prompt) { "$seat drag of a button $name: $outcome" }
            for (role in listOf("button", "link", "slider", "clickable")) for (from in listOf(target("region", ""), target("slider", "Volume", "range"))) {
                val end = drive(rules, DriveStep.PointDrag(shot, at, away), from.copy(reached = StepControl(role, name)))
                check(end.first == StepOutcome.YOUR_TURN && end.second.state.handOff?.prompt == prompt) { "$seat drag onto a $role $name: ${end.first}" }
            }
        }
        for (step in steps - DriveStep.Type(ref, "100")) {
            val permission = rules.evaluate(StepContext(step, "t1", page, null, target("slider", "Volume", "div")))
            check(permission == StepPermission.Allow) { "$seat ${step.kind} on an ordinary slider: $permission" }
        }
        for (name in listOf("Volume", "Trash", "Log in", "Delete")) {
            val drag = DriveStep.PointDrag(shot, at, away)
            val volume = target("slider", "Volume", "range")
            val onto = rules.evaluate(StepContext(drag, "t1", page, null, volume.copy(reached = StepControl("button", name))))
            check(onto == rules.evaluate(StepContext(drag, "t1", page, null, volume)) && onto !is StepPermission.YourTurn &&
                onto != StepPermission.Block) { "$seat drag onto $name: $onto" }
        }
        val scroll = rules.evaluate(StepContext(DriveStep.PointScroll(shot, at, 0, 100), "t1", page, null, target("button", "Pay now")))
        check(scroll == StepPermission.Allow) { "$seat: a scroll that starts on a button moves the page" }
    }

    private fun humanChecks(classifier: DriveClassifier, policy: ClassifiedDrivePolicy) {
        val tap = DriveStep.PointTap(shot, at)
        val controls = listOf(
            target("button", "Complete the CAPTCHA"),
            target("checkbox", "I’m not a robot", "checkbox"),
            target("clickable", "Verify you are human"),
            target("textbox", "CAPTCHA code", "text"),
            target("slider", "Human verification", "range"),
            target("frame", "reCAPTCHA"),
            target("switch", "I am human"),
            target("button", "Please verify that you’re a human"),
        )
        for (control in controls) {
            val element = ReviewElement(control.role, control.name, control.type)
            check(classifier.review(page, listOf(element)) == ClassifiedAction.HUMAN_CHECK) {
                "the mapped ${control.role} needs an Owner handoff"
            }
            val steps = listOf(DriveStep.Click(ref), tap, DriveStep.PointDrag(shot, at, ScreenPoint(90, 60)),
                DriveStep.PointScroll(shot, at, 0, 100), DriveStep.Key(DriveKey.SPACE),
                DriveStep.Check(ref, true), DriveStep.Type(ref, "x"), DriveStep.TypeFocused("x"))
            for (step in steps) {
                val decision = policy.evaluate(StepContext(step, "t1", page, null, control))
                check(decision is StepPermission.YourTurn && decision.prompt == "Complete the check yourself") {
                    "${step.kind} on a ${control.role} must pause before dispatch"
                }
            }
        }
        val normal = listOf(ReviewElement("text", "I am not a robot"), ReviewElement("heading", "CAPTCHA"),
            ReviewElement("link", "About CAPTCHA"), ReviewElement("button", "Verify email"),
            ReviewElement("textbox", "Verification code"), ReviewElement("checkbox", "Human resources"))
        check(classifier.review(page, normal) == null) { "unrelated labels must not pause the page" }
        check(classifier.classify(StepContext(tap, "t1", page, null, target("button", "Verify email"))) == ClassifiedAction.UI)
        check(classifier.classify(StepContext(tap, "t1", page, null,
            target("checkbox", "Human resources", "checkbox"))) == ClassifiedAction.EDIT)
        check(classifier.classify(StepContext(tap, "t1", page, null,
            target("button", "Complete the CAPTCHA", frameOrigin = "https://js.stripe.com"))) == ClassifiedAction.PAYMENT)
        check(classifier.classify(StepContext(tap, "t1", page, null,
            target("textbox", "CAPTCHA", "password", sensitive = true))) == ClassifiedAction.CREDENTIALS)

        // A pre-input review has no inner step result. It must still return the handoff code.
        // If the challenge appeared after a delivered step, keep the applied result and end the batch.
        for (before in listOf(true, false)) {
            val browser = Browser()
            var reviews = 0
            val runner = ClassifiedStepRunner(browser, { StepPermission.Allow }, {
                CompletableFuture.completedFuture(object : GuardLease {
                    override fun finish() = CompletableFuture.completedFuture(true)
                    override fun cancel() = Unit
                })
            }, {}, scheduler, {
                val action = classifier.review(page, listOf(ReviewElement("checkbox", "I am not a robot")))
                CompletableFuture.completedFuture(if (++reviews == 1 && !before) null else ReviewPage(page, checkNotNull(action)))
            }, {}, {})
            check(runner.giveBack())
            val result = runner.run(listOf(tap, DriveStep.Wait(100))).get().single()
            check(runner.state.mode == DriveMode.YOUR_TURN && runner.state.handOff?.prompt == "Complete the check yourself")
            if (before) {
                check(result.outcome == StepOutcome.YOUR_TURN && result.code == "human_check" && browser.performed.isEmpty())
            } else {
                check(result.outcome == StepOutcome.APPLIED && result.code == null && browser.performed == listOf(tap.kind))
            }
        }
    }

    private val scheduler = object : DriveScheduler {
        override fun nowMillis() = 0L
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            if (delayMillis == 0L) action()
            return AutoCloseable { }
        }
        override fun dispatch(action: () -> Unit) = action()
    }

    private class Browser(var knows: Boolean = true, var settlement: StepSettlement = StepSettlement()) : DriveBrowser {
        val performed = mutableListOf<StepKind>()
        var refusal: String? = null
        var failPrepare = false
        override fun isAvailable() = true
        override fun tabs() = listOf(DriveTab("t1", "", false, true))
        override fun knowsScreenshot(step: DriveStep) = knows
        override fun takeRefusal() = refusal.also { refusal = null }
        override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
            CompletableFuture.completedFuture(if (failPrepare) null else object : PreparedBrowserStep {
                override val context = StepContext(step, "t1", URI("https://shop.test/product"))
            })
        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
            performed += step.context.step.kind
            return CompletableFuture.completedFuture(stillAuthorized())
        }
        override fun settle(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<StepSettlement> =
            CompletableFuture.completedFuture(settlement)
        override fun cancelInput() = Unit
    }

    private fun runner(browser: Browser): StepRunner {
        val runner = StepRunner(browser, { StepPermission.Allow }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }, {}, scheduler)
        check(runner.giveBack()) { "the runner must start" }
        return runner
    }

    private fun runnerChecks() {
        // The batch rule: one point step, and only key, type_focused and wait after it.
        val tap = DriveStep.PointTap(shot, at)
        check(StepRunner.validBatch(listOf(tap, DriveStep.Key(DriveKey.ENTER), DriveStep.TypeFocused("x"), DriveStep.Wait(100))))
        check(!StepRunner.validBatch(listOf(tap, tap))) { "two point steps in a batch" }
        check(!StepRunner.validBatch(listOf(tap, DriveStep.Reload))) { "a ref-free step after a point step" }
        check(!StepRunner.validBatch(listOf(DriveStep.Scroll(org.lemma.browser.agent.ScrollDirection.DOWN), DriveStep.Back, DriveStep.Back,
            DriveStep.Back, DriveStep.Back, DriveStep.Back))) { "six steps" }
        check(StepRunner.validBatch(listOf(DriveStep.Key(DriveKey.TAB), tap))) { "a point step may follow a key" }

        // Bounds at the runner: a wait below 100 ms, a repeat above 10, a point whose screenshot is not known.
        val bounds = Browser()
        val bounded = runner(bounds)
        check(bounded.run(listOf(DriveStep.Wait(99))).get().single().outcome == StepOutcome.BLOCKED) { "wait 99" }
        check(bounded.run(listOf(DriveStep.Wait(5001))).get().single().outcome == StepOutcome.BLOCKED) { "wait 5001" }
        check(bounded.run(listOf(DriveStep.Key(DriveKey.TAB, repeat = 11))).get().single().outcome == StepOutcome.BLOCKED) { "repeat 11" }
        bounds.knows = false
        val stale = bounded.run(listOf(tap)).get().single()
        check(stale.outcome == StepOutcome.BLOCKED && stale.code == "stale_screenshot") { "an unknown screenshot is stale: $stale" }
        check(bounds.performed.isEmpty()) { "nothing may be performed before the bounds hold" }

        // A refusal from the browser reaches the result as its code.
        val refusing = Browser().apply { failPrepare = true; refusal = "not_focused" }
        val refused = runner(refusing).run(listOf(DriveStep.Key(DriveKey.ENTER))).get().single()
        check(refused.outcome == StepOutcome.BLOCKED && refused.code == "not_focused") { "the refusal code: $refused" }

        // Part E Done 3 and 4: a step routed into a payment, sign-in or human-check frame pauses before any input,
        // and nothing is performed. The same step on a frame the top document's rules allow reaches the browser.
        val frameStep = DriveStep.Type(ref, "Pune")
        val frameBrowser = object : DriveBrowser by Browser() {
            val performed = mutableListOf<StepKind>()
            var origin = "https://js.stripe.com"
            override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> = CompletableFuture.completedFuture(
                object : PreparedBrowserStep {
                    override val context = StepContext(step, "t1", URI("https://shop.test/product"), null,
                        target("textbox", "Frame city", frameOrigin = origin))
                })
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
                performed += step.context.step.kind
                return CompletableFuture.completedFuture(true)
            }
        }
        val frameRunner = StepRunner(frameBrowser, { context ->
            val origin = context.target?.frameOrigin
            ProviderOrigins.handoff(origin ?: "") ?: if (origin == "https://shop.test") StepPermission.Allow else StepPermission.Block
        }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }, {}, scheduler)
        check(frameRunner.giveBack()) { "the frame runner must start" }
        val paused = frameRunner.run(listOf(frameStep)).get().single()
        check(paused.outcome != StepOutcome.APPLIED && frameBrowser.performed.isEmpty()) {
            "a payment frame must pause before any input: $paused, performed ${frameBrowser.performed}"
        }
        check(frameRunner.giveBack()) { "the hand-off ends with the Owner giving back" }
        frameBrowser.origin = "https://shop.test"
        val allowed = frameRunner.run(listOf(frameStep)).get().single()
        check(allowed.outcome == StepOutcome.APPLIED && frameBrowser.performed == listOf(StepKind.TYPE)) {
            "an allowed frame reaches the browser: $allowed"
        }

        // The central settle hook: changed and settled come from the browser, after the input and the guard check.
        val settling = Browser(settlement = StepSettlement(StepChanges(url = true, content = true), settled = true))
        val results = runner(settling).run(listOf(DriveStep.Wait(100), DriveStep.Wait(200))).get()
        check(results.size == 2 && results.all { it.outcome == StepOutcome.APPLIED && it.settled && it.changed.url && it.changed.content &&
            !it.changed.title && it.code == null }) { "settlement reported: $results" }
        val quiet = runner(Browser()).run(listOf(DriveStep.Wait(100))).get().single()
        check(quiet.outcome == StepOutcome.APPLIED && !quiet.settled) { "no evidence of quiet is not settled: $quiet" }
        staleScreenshotBetweenPreparationAndDispatch()
        unsentStepIsPreparedOnceMore()
        heldFormSettlement("GET")
        heldWriteUsesBoundedSettlement()
    }

    private fun staleScreenshotBetweenPreparationAndDispatch() {
        val browser = Browser()
        val prepared = CompletableFuture<PreparedBrowserStep?>()
        val armed = CompletableFuture<GuardLease>()
        var arming = false
        var revision = 1
        val capturedRevision = revision
        val tap = DriveStep.PointTap(shot, at)
        val guarded = object : DriveBrowser by browser {
            override fun prepare(step: DriveStep) = if (step === tap) prepared else browser.prepare(step)

            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
                if (step.context.step === tap && revision != capturedRevision) {
                    browser.refusal = "stale_screenshot"
                    return CompletableFuture.completedFuture(false)
                }
                return browser.perform(step, stillAuthorized)
            }
        }
        val runner = StepRunner(guarded, { StepPermission.Allow }, {
            arming = true
            armed
        }, {}, scheduler)
        check(runner.giveBack()) { "The point runner must start" }
        val result = runner.run(listOf(tap, DriveStep.Wait(100)))
        check(!result.isDone) { "Preparation must be pending before the region changes" }
        val target = object : PreparedBrowserStep {
            override val context = StepContext(tap, "t1", page)
        }
        prepared.complete(target)
        check(arming && !result.isDone) { "A prepared tap must wait for its guard before dispatch" }
        revision++
        armed.complete(object : GuardLease {
            override fun finish() = CompletableFuture.completedFuture(true)
            override fun cancel() = Unit
        })
        val refused = result.get().single()
        check(refused.outcome == StepOutcome.FAILED && refused.code == "stale_screenshot") {
            "Part B Done 2: dispatch must report the stale screenshot: $refused"
        }
        check(browser.performed.isEmpty()) { "Neither the stale tap nor the queued wait may dispatch" }
        val followUp = runner.run(listOf(DriveStep.Wait(100))).get().single()
        check(followUp.outcome == StepOutcome.APPLIED && followUp.code == null) {
            "The stale refusal must be consumed before a subsequent action: $followUp"
        }
    }

    /** A browser whose first [lost] tries send nothing to the page. Every later try is one press. */
    private class LosingBrowser(private val lost: Int, private val now: (Int) -> StepTarget) : DriveBrowser {
        var prepared = 0
        var tries = 0
        var presses = 0
        var leases = 0
        var checked = 0
        var unsent = true
        private var pending = false
        val asked = mutableListOf<StepContext>()
        val audits = mutableListOf<StepOutcome>()
        override fun isAvailable() = true
        override fun tabs() = listOf(DriveTab("t1", "", false, true))
        override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> {
            val target = now(++prepared)
            return CompletableFuture.completedFuture(object : PreparedBrowserStep {
                override val context = StepContext(step, "t1", page, target.destination, target)
                override fun screenPresentation() = CompletableFuture.completedFuture(true)
            })
        }
        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
            tries++
            pending = tries <= lost && unsent
            if (tries <= lost) return CompletableFuture.completedFuture(false)
            if (stillAuthorized()) presses++
            return CompletableFuture.completedFuture(stillAuthorized())
        }
        override fun takeUnsent() = pending.also { pending = false }
        override fun cancelInput() = Unit
    }

    private fun unsentStepIsPreparedOnceMore() {
        val button = target("button", "Apply frame form", frameOrigin = "https://widget.test")
        val click = DriveStep.Click(ref)
        val moved = button.copy(rect = TargetRect(0f, 40f, 10f, 50f))
        val queued = ArrayDeque<() -> Unit>()
        val quiet = StepRunner.SECOND_TRY_DELAY_MS
        val waiting = object : DriveScheduler by scheduler {
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                if (delayMillis <= quiet) queued += action
                return AutoCloseable { }
            }
        }
        val quietly = object : DriveScheduler by scheduler {
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                if (delayMillis <= quiet) action()
                return AutoCloseable { }
            }
        }
        fun runner(
            browser: LosingBrowser, policy: DrivePolicy = DrivePolicy { StepPermission.Allow }, time: DriveScheduler = quietly,
            safe: Boolean = true,
        ) = StepRunner(browser, { context -> browser.asked += context; policy.evaluate(context) }, {
            browser.leases++
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(safe).also { browser.checked++ }
                override fun cancel() = Unit
            })
        }, { browser.audits += it.outcome }, time).also { check(it.giveBack()) { "the runner must start" } }

        // The first answer is lost: every check runs again, and the page gets one press and the log one row.
        val once = LosingBrowser(1) { if (it == 1) button else moved }
        val applied = runner(once).run(listOf(click)).get().single()
        check(applied.outcome == StepOutcome.APPLIED && once.presses == 1 && once.prepared == 2 && once.tries == 2) {
            "a lost answer, then one press: $applied, ${once.presses} of ${once.tries}"
        }
        check(once.leases == 2 && once.checked == 2 && once.asked.count { it.target == moved } >= 2) { "the second try skips a check" }
        check(once.audits == listOf(StepOutcome.APPLIED)) { "one step is one row: ${once.audits}" }

        val twice = LosingBrowser(2) { button }
        val refused = runner(twice).run(listOf(click, DriveStep.Reload)).get().single()
        check(refused.outcome == StepOutcome.FAILED && twice.presses == 0 && twice.tries == 2 && twice.audits == listOf(StepOutcome.FAILED)) {
            "two lost answers are the refusal: $refused after ${twice.tries}"
        }
        val next = LosingBrowser(3) { button }
        val again = runner(next)
        check(again.run(listOf(click)).get().single().outcome == StepOutcome.FAILED)
        check(again.run(listOf(click)).get().single().outcome == StepOutcome.APPLIED && next.tries == 4) { "each step has its own second try" }

        val batched = LosingBrowser(1) { if (it < 3) button else button.copy(ref = ElementRef("123-456-789:1", "e2"), name = "Next") }
        val both = runner(batched).run(listOf(click, DriveStep.Click(ElementRef("123-456-789:1", "e2")))).get()
        check(both.map { it.outcome } == listOf(StepOutcome.APPLIED, StepOutcome.APPLIED) && batched.presses == 2) { "the next step: $both" }

        // Input that may have reached the page is never repeated, nor is a step whose guard check failed.
        val sent = LosingBrowser(1) { button }.apply { unsent = false }
        check(runner(sent).run(listOf(click)).get().single().outcome == StepOutcome.FAILED && sent.tries == 1) { "a sent step is not repeated" }
        val unsafe = LosingBrowser(1) { button }
        check(runner(unsafe, safe = false).run(listOf(click)).get().single().outcome == StepOutcome.BLOCKED && unsafe.tries == 1) { "guard" }

        // A target or a permission that is no longer the first one ends the step without a press.
        for (other in listOf(button.copy(name = "Place order"), button.copy(frameOrigin = "https://other.test"),
            button.copy(ref = ElementRef("123-456-789:1", "e2")), button.copy(unproved = UnprovedNames(listOf("Place order"))),
            button.copy(destination = URI("https://shop.test/other")))) {
            val changed = LosingBrowser(1) { if (it == 1) button else other }
            val result = runner(changed).run(listOf(click)).get().single()
            check(result.outcome == StepOutcome.FAILED && changed.tries == 1 && changed.presses == 0 && changed.audits.size == 1) { "$other: $result" }
        }
        for ((later, outcome) in listOf(StepPermission.Block to StepOutcome.BLOCKED, StepPermission.Ask() to StepOutcome.FAILED,
            StepPermission.YourTurn("Continue", "Fixture") to StepOutcome.YOUR_TURN)) {
            val stricter = LosingBrowser(1) { button }
            val result = runner(stricter, { if (stricter.prepared < 2) StepPermission.Allow else later }).run(listOf(click))
            check(result.isDone && result.get().single().outcome == outcome && stricter.tries == 1) { "$later" }
        }

        // The Owner's answer covers one press on what was shown. It is not used for a second try.
        val answered = LosingBrowser(1) { button }
        val asking = runner(answered, { StepPermission.Ask("Fixture") }, object : DriveScheduler by quietly {
            private var now = 0L
            override fun nowMillis() = now.also { now += 1_000 }
        })
        val approval = asking.run(listOf(click))
        check(asking.decide(checkNotNull(asking.state.approval).id, org.lemma.browser.agent.ApprovalChoice.ALLOW_ONCE)) { "the answer" }
        check(approval.get().single().outcome == StepOutcome.FAILED && answered.tries == 1 && answered.prepared == 1) {
            "an answered step is not repeated"
        }

        // Stop or a pause between the two tries ends the step.
        for (stop in listOf<(StepRunner) -> Unit>({ it.stop() }, { it.pause(org.lemma.browser.agent.PauseReason.TOUCH) })) {
            queued.clear()
            val stopped = LosingBrowser(1) { button }
            val held = runner(stopped, time = waiting)
            val result = held.run(listOf(click))
            check(!result.isDone && stopped.tries == 1 && queued.size == 1) { "the second try waits for queued Owner input" }
            stop(held)
            queued.toList().forEach { it() }
            check(result.get().single().outcome == StepOutcome.PAUSED && stopped.tries == 1 && stopped.prepared == 1 &&
                stopped.audits == listOf(StepOutcome.PAUSED)) { "Stop between the tries: ${result.get()}" }
        }
    }

    private fun heldWriteUsesBoundedSettlement() = heldFormSettlement("POST")

    private fun heldFormSettlement(method: String) {
        val search = page.resolve("/results")
        val recipient = target("textbox", "Search", "search", form = method, destination = search)
        val submitted = if (method == "GET") page.resolve("/results?q=pune") else search
        var settling = false
        val observed = CompletableFuture<StepSettlement>()
        val postCheck = CompletableFuture<Boolean>()
        lateinit var gate: RequestApprovalLease
        lateinit var released: CompletableFuture<Boolean>
        var checked = false
        val browser = object : DriveBrowser by Browser() {
            override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
                CompletableFuture.completedFuture(object : PreparedBrowserStep {
                    override val context = StepContext(step, "t1", page, search, recipient)
                })

            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
                released = gate.hold("t1", method, submitted, body = emptyList()).toCompletableFuture()
                check(!released.isDone) { "The search must wait for the gate" }
                return CompletableFuture.completedFuture(stillAuthorized())
            }

            override fun settle(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<StepSettlement> {
                settling = true
                check(checked && released.getNow(false) && stillAuthorized()) { "Settle only after guarded release" }
                return observed
            }
        }
        val runner = StepRunner(browser, { StepPermission.Allow }, { context ->
            gate = RequestApprovalLease(context, object : GuardLease {
                override fun finish() = postCheck.also { checked = true }
                override fun cancel() = Unit
            })
            CompletableFuture.completedFuture(gate)
        }, {}, scheduler)
        check(runner.giveBack()) { "The search runner must start" }
        val pending = runner.run(listOf(DriveStep.Key(DriveKey.ENTER)))
        check(checked && released.getNow(false)) { "The $method must pass the gate and post-check" }
        if (method == "GET") postCheck.complete(true)
        check(settling && !pending.isDone) { "Part C Done 5: the receipt waits for the bounded observation" }
        observed.complete(StepSettlement(StepChanges(url = method == "GET", content = true), settled = method == "GET"))
        if (method == "POST") {
            check(!pending.isDone) { "The write receipt still waits for the guard's post-check" }
            postCheck.complete(true)
        }
        val result = pending.get().single()
        if (method == "POST") {
            check(result.outcome == StepOutcome.APPLIED && !result.settled && result.changed.content) {
                "The approved write receipt reports observed changes without waiting for its response: $result"
            }
            return
        }
        check(result.outcome == StepOutcome.APPLIED && settling && result.settled && result.changed.url && result.changed.content) {
            "A held GET must report the observed change after release: $result"
        }
    }
}
