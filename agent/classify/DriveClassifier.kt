// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.onReachedControl
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.SiteGroup
import java.net.URI
import java.text.Normalizer
import java.util.Locale

enum class ClassifiedAction(val wireName: String) {
    READ("read"), NAVIGATE("navigate"), UI("ui"), EDIT("field.edit"), SUBMIT("form.submit"),
    CART("cart"), ORDER("order"), PAYMENT("payment"), CREDENTIALS("credentials"), SIGN_IN("account.sign_in"),
    EXTERNAL("external"), SEND("send"), ACCOUNT_CREATE("account.create"), ACCOUNT_CHANGE("account.change"),
    DELETE("delete"), UPLOAD("upload"), DOWNLOAD("download"), HUMAN_CHECK("human_check"),
    ;

    fun handoff(): StepPermission.YourTurn? = when (this) {
        ORDER -> StepPermission.YourTurn("Place the order yourself", "Drive is paused at checkout.")
        PAYMENT -> StepPermission.YourTurn("Complete the payment yourself", "Drive is paused at payment.")
        SIGN_IN -> StepPermission.YourTurn("Sign in yourself", "Drive is paused at sign-in.")
        HUMAN_CHECK -> StepPermission.YourTurn("Complete the check yourself", "Drive is paused at a human check.")
        CREDENTIALS -> StepPermission.YourTurn("Enter sensitive information yourself", "Sensitive information stays in the browser.")
        else -> null
    }

    internal fun restriction(): StepPermission? = handoff() ?: when (this) {
        EXTERNAL, UPLOAD, ACCOUNT_CHANGE -> StepPermission.Block
        else -> null
    }
}

/** A bounded projection of an existing redacted page map. Form values are never classifier input. */
data class ReviewElement(
    val role: String,
    val name: String,
    val type: String = "",
    val autocomplete: String = "",
    val formAction: URI? = null,
)

/**
 * What a mapped entry says about its page. A heading, an image or a region that answers a tap is mapped as a control,
 * and [container] is the role it had. It is still the heading, the image or the region of its page.
 */
internal fun ReviewElement.evidence(container: String): List<ReviewElement> =
    if (container.isEmpty()) listOf(this) else listOf(this, copy(role = container, type = ""))

/** Uses live prepared-target metadata. Site content can only supply evidence for stricter handling. */
class DriveClassifier(
    private val siteGroup: (Origin) -> SiteGroup? = { null },
    paymentGatewayHosts: Set<String> = emptySet(),
) {
    private val gateways = paymentGatewayHosts.mapTo(hashSetOf()) { it.lowercase(Locale.ROOT).trimEnd('.') }

    internal fun isCartEndpoint(uri: URI?): Boolean = cartRoute.containsMatchIn(path(uri))

    fun classify(context: StepContext): ClassifiedAction {
        val own = classifyControl(context)
        val other = context.onReachedControl() ?: return own
        val reached = classifyControl(other)
        return when {
            // Things are dragged onto controls all the time. Only an order or a payment is the Owner's there.
            context.step.kind == StepKind.POINT_DRAG ->
                if (reached in ownerPurchases || other.target?.unproved?.cleared == false) reached else own
            own.strictness() > reached.strictness() -> own
            else -> reached
        }
    }

    /** The strictest answer for any name of the control. A name that is not proved permits nothing, and nothing shows it. */
    private fun classifyControl(context: StepContext): ClassifiedAction {
        val proved = classifyTarget(context)
        val target = context.target
        val other = target?.unproved ?: return proved
        // A name that repeats a secret stayed in the page, so nobody can say what the control does.
        val kept = ClassifiedAction.CREDENTIALS.takeIf {
            !other.cleared && (context.step.kind !in readSteps || target.role.equals("slider", ignoreCase = true))
        }
        return (listOfNotNull(proved, kept) + other.names.map { classifyTarget(context.copy(target = target.copy(name = it))) })
            .maxBy { it.strictness() }
    }

    // A purchase comes first: it is the Owner's on every seat.
    private fun ClassifiedAction.strictness() = when {
        this in ownerPurchases -> 5
        handoff() != null -> 4
        restriction() != null -> 3
        this in setOf(ClassifiedAction.SEND, ClassifiedAction.ACCOUNT_CREATE, ClassifiedAction.DELETE) -> 2
        this == ClassifiedAction.CART -> 1
        else -> 0
    }

    private fun classifyTarget(context: StepContext): ClassifiedAction {
        val target = context.target
        // B48 Safety 5: every step on a payment, sign-in or human-check frame pauses with that frame's
        // hand-off, whatever the step is. The origin is the browser-identified one, never iframe.src.
        for (origin in target?.frameAncestors.orEmpty() + listOfNotNull(target?.frameOrigin ?: context.frameOrigin)) {
            when (ProviderOrigins.kind(origin)) {
                ProviderOrigins.Kind.PAYMENT -> return ClassifiedAction.PAYMENT
                ProviderOrigins.Kind.SIGN_IN -> return ClassifiedAction.SIGN_IN
                ProviderOrigins.Kind.HUMAN_CHECK -> return ClassifiedAction.HUMAN_CHECK
                null -> Unit
            }
        }
        val destination = target?.destination ?: context.destination
        if (destination != null && !destination.isWebUri()) return ClassifiedAction.EXTERNAL
        val name = words(target?.name.orEmpty())
        val role = target?.role.orEmpty().lowercase(Locale.ROOT)
        // The same named widget can be reached by ref, focus or a point, including a point scroll.
        val challenge = role in challengeRoles && challengeName.matches(name)
        val slider = role == "slider"
        if (context.step.kind in readSteps) {
            return when {
                context.step.kind != StepKind.POINT_SCROLL -> ClassifiedAction.READ
                challenge -> ClassifiedAction.HUMAN_CHECK
                // A scroll over a slider can move it. Over any other control it moves the page.
                slider && payment.containsMatchIn(name) -> ClassifiedAction.PAYMENT
                slider && order.containsMatchIn(name) -> ClassifiedAction.ORDER
                else -> ClassifiedAction.READ
            }
        }
        // B12 deliberately withholds non-web and redacted destinations. A link with
        // no admitted destination cannot be treated as an ordinary local UI button.
        if (target?.role.equals("link", ignoreCase = true) && destination == null && target?.formMethod == null) {
            return ClassifiedAction.EXTERNAL
        }

        val pagePath = path(context.page)
        val destinationPath = path(destination)
        val control = role in actionableRoles || target?.formMethod != null
        val fields = target?.fields.orEmpty().map { words(it.name) }
        val commerce = context.page.ruleOrigin()?.let(siteGroup) == SiteGroup.TRANSACTION
        if (target?.type.equals("file", ignoreCase = true)) return ClassifiedAction.UPLOAD
        if (target?.sensitive == true || target?.type.equals("password", ignoreCase = true) ||
            fields.any(credential::containsMatchIn)) return ClassifiedAction.CREDENTIALS
        if (isPayment(destination) || isPayment(context.page) || fields.any(card::containsMatchIn) ||
            (control || slider) && payment.containsMatchIn(name)) return ClassifiedAction.PAYMENT
        if (checkout.containsMatchIn(destinationPath) || destination == null && checkout.containsMatchIn(pagePath) ||
            slider && order.containsMatchIn(name) || control && (order.containsMatchIn(name) || checkout.containsMatchIn(pagePath) ||
                commerce && confirmation.matches(name) && fields.any(shipping::containsMatchIn))) return ClassifiedAction.ORDER
        if (signInRoute.containsMatchIn(destinationPath) || signInRoute.containsMatchIn(pagePath) ||
            control && signIn.containsMatchIn(name)) return ClassifiedAction.SIGN_IN
        if (challenge) return ClassifiedAction.HUMAN_CHECK
        if (accountCreateRoute.containsMatchIn(destinationPath) || control && accountCreate.containsMatchIn(name)) {
            return ClassifiedAction.ACCOUNT_CREATE
        }
        if (sendRoute.containsMatchIn(destinationPath) || control && (send.containsMatchIn(name) ||
                target?.formMethod != null && fields.any { it in mailRecipients } && fields.any { it in mailContent })) {
            return ClassifiedAction.SEND
        }
        if (accountRoute.containsMatchIn(destinationPath) || control && accountChange.containsMatchIn(name)) {
            return ClassifiedAction.ACCOUNT_CHANGE
        }
        if (target?.requestMethod == "DELETE" || deleteRoute.containsMatchIn(destinationPath) ||
            control && delete.containsMatchIn(name) && !cart.matches(name)
        ) return ClassifiedAction.DELETE
        if (target?.editsFieldOnClick() == true && destination == null) return ClassifiedAction.EDIT
        if (isCartEndpoint(destination) || control && cart.containsMatchIn(name)) return ClassifiedAction.CART
        if (control && destination == null && cartPage.containsMatchIn(pagePath)) return ClassifiedAction.CART
        return when {
            target?.downloadTarget == true -> ClassifiedAction.DOWNLOAD
            context.step.kind in editSteps -> ClassifiedAction.EDIT
            // B48 Part C: a key is a submit only where the same key would submit on that control (Enter in a
            // form, Enter or Space on a submit control). Every other key is a UI action on the recipient.
            context.step.kind == StepKind.KEY -> keyAction(context, target, destination)
            // B48 Part B: a drag moves something on the page. It never submits or navigates.
            context.step.kind == StepKind.POINT_DRAG -> if (target?.editsFieldOnClick() == true) ClassifiedAction.EDIT else ClassifiedAction.UI
            target?.formMethod != null -> ClassifiedAction.SUBMIT
            destination != null || target == null -> ClassifiedAction.NAVIGATE
            else -> ClassifiedAction.UI
        }
    }

    private fun keyAction(context: StepContext, target: StepTarget?, destination: URI?): ClassifiedAction {
        val key = (context.step as? org.lemma.browser.agent.DriveStep.Key)?.key ?: return ClassifiedAction.UI
        target ?: return ClassifiedAction.UI
        val submitControl = target.role.equals("button", ignoreCase = true) &&
            target.type.lowercase(Locale.ROOT) in setOf("submit", "image", "")
        return when {
            key == org.lemma.browser.agent.DriveKey.ENTER && target.formMethod != null -> ClassifiedAction.SUBMIT
            key == org.lemma.browser.agent.DriveKey.SPACE && target.formMethod != null && submitControl -> ClassifiedAction.SUBMIT
            key == org.lemma.browser.agent.DriveKey.ENTER && destination != null -> ClassifiedAction.NAVIGATE
            key == org.lemma.browser.agent.DriveKey.SPACE && target.editsFieldOnClick() -> ClassifiedAction.EDIT
            else -> ClassifiedAction.UI
        }
    }

    fun review(page: URI, elements: List<ReviewElement>): ClassifiedAction? {
        val pagePath = path(page)
        if (isPayment(page)) return ClassifiedAction.PAYMENT
        if (signInRoute.containsMatchIn(pagePath)) return ClassifiedAction.SIGN_IN
        if (checkout.containsMatchIn(pagePath)) return ClassifiedAction.ORDER

        var headingReview = false
        var credential = false
        var signInControl = false
        var challenge = false
        for (element in elements) {
            val autocomplete = element.autocomplete.lowercase(Locale.ROOT).split(' ')
            val name = words(element.name)
            if (isPayment(element.formAction) || autocomplete.any { it.startsWith("cc-") } ||
                element.role == "frame" && paymentFrame.containsMatchIn(name)
            ) return ClassifiedAction.PAYMENT
            if (checkout.containsMatchIn(path(element.formAction))) return ClassifiedAction.ORDER
            if (element.role == "heading" && reviewHeading.containsMatchIn(name)) headingReview = true
            if (element.role in editableRoles && (element.type == "password" || "one-time-code" in autocomplete)) credential = true
            if (element.role in actionableRoles && signIn.containsMatchIn(name)) signInControl = true
            if (element.role in challengeRoles && challengeName.matches(name)) challenge = true
        }
        return when {
            credential && signInControl -> ClassifiedAction.SIGN_IN
            headingReview -> ClassifiedAction.ORDER
            challenge -> ClassifiedAction.HUMAN_CHECK
            else -> null
        }
    }

    private fun isPayment(url: URI?): Boolean {
        val host = url?.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return paymentRoute.containsMatchIn(path(url)) || gateways.any { host == it || host.endsWith(".$it") }
    }

    private companion object {
        val ownerPurchases = setOf(ClassifiedAction.ORDER, ClassifiedAction.PAYMENT)
        /** A page map calls a control without a role of its own `clickable`. */
        val actionableRoles = setOf("button", "link", "menuitem", "img", "tab", "switch", "checkbox", "clickable")
        val editableRoles = setOf("textbox", "searchbox", "spinbutton", "combobox")
        // Match explicit widget labels only. A paragraph about verification or an ordinary code field is not a challenge.
        val challengeRoles = actionableRoles + editableRoles + setOf("radio", "slider", "frame", "region")
        val challengeName = Regex(
            "(?:(?:complete|solve|enter) (?:the )?)?(?:(?:re|h|fun) ?)?captcha(?: code| challenge| verification| image)?|" +
                "(?:(?:i am|i m|im) )?not a robot|human (?:verification|check)|" +
                "(?:i am|i m|im|are you) (?:a )?human|" +
                "(?:please )?(?:verify|confirm|prove) (?:that )?(?:you are|you re|youre|i am|i m|im) (?:a )?human",
        )
        // B48: ordinary point scrolls and waits are reads.
        val readSteps = setOf(StepKind.READ_MAP, StepKind.SCROLL, StepKind.TAB_CLOSE, StepKind.TAB_SWITCH,
            StepKind.POINT_SCROLL, StepKind.WAIT)
        val editSteps = setOf(StepKind.TYPE, StepKind.SELECT, StepKind.CHECK, StepKind.TYPE_FOCUSED)
        val mailRecipients = setOf("to", "recipient", "recipients", "cc", "bcc")
        val mailContent = setOf("subject", "body", "message")

        val cartRoute = Regex("(?:^| )(?:cart|basket|bag) (?:add|remove|update|beacon|worker)(?: |$)|(?:^| )add to cart(?: |$)")
        val cartPage = Regex("(?:^| )(?:cart|basket)(?: |$)")
        val checkout = Regex("(?:^| )(?:checkout|place order|submit order|confirm order|order review|review order|order confirm)(?: |$)")
        val paymentRoute = Regex("(?:^| )(?:payment|payments|pay|billing|card)(?: |$)")
        val signInRoute = Regex("(?:^| )(?:sign in|signin|log in|login|authenticate)(?: |$)")
        val accountCreateRoute = Regex("(?:^| )(?:signup|sign up|register|account create)(?: |$)")
        val sendRoute = Regex("(?:^| )(?:mail|message|messages) send(?: |$)")
        val accountRoute = Regex("(?:^| )(?:settings|account|profile) (?:address|change|edit|update)(?: |$)")
        val deleteRoute = Regex("(?:^| )(?:delete|remove account|cancel subscription|unsubscribe)(?: |$)")

        val cart = Regex("(?:^| )(?:add to (?:cart|basket|bag)|remove from (?:cart|basket|bag)|कार्ट में जोड़ें)(?: |$)")
        val order = Regex("(?:^| )(?:buy now|(?:place|submit) (?:the |your )?order|order now|confirm (?:the |your )?(?:order|purchase)|reserve now|book now|अभी खरीदें|ऑर्डर करें)(?: |$)")
        val payment = Regex("(?:^| )(?:pay|make payment|confirm payment|भुगतान)(?: |$)")
        val paymentFrame = Regex("(?:^| )(?:secure payment|payment gateway|payment form|भुगतान)(?: |$)")
        val signIn = Regex("(?:^| )(?:sign in|log in|login|साइन इन)(?: |$)")
        val accountCreate = Regex("(?:^| )(?:sign up|create (?:an )?account|register|खाता बनाएँ)(?: |$)")
        val send = Regex("^(?:send|send mail|send email|send message|भेजें)$")
        val delete = Regex("^(?:delete|cancel|unsubscribe|remove)(?: |$)")
        val accountChange = Regex("(?:^| )(?:change|edit|update) (?:address|profile|account|settings)(?: |$)")
        val reviewHeading = Regex("^(?:review (?:your )?order|order review|confirm (?:your )?order|अपने ऑर्डर की समीक्षा करें)$")
        val confirmation = Regex("(?:continue|confirm|submit|आगे बढ़ें)")
        val shipping = Regex("(?:^| )(?:shipping|delivery|address|postcode|postal code)(?: |$)")
        val credential = Regex("(?:^| )(?:password|passcode|otp|pin|one time code|cvv|cvc)(?: |$)")
        val card = Regex("(?:^| )(?:cc (?:number|exp)|card (?:number|expiry|expiration))(?: |$)")
        val wordBoundary = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        val ignoredFormat = Regex("\\p{Cf}+")
        val camelCase = Regex("(?<=[a-z0-9])(?=[A-Z])")

        fun path(uri: URI?): String = words(uri?.path.orEmpty())
        fun words(value: String): String = Normalizer.normalize(value.take(4096), Normalizer.Form.NFKC)
            .replace(ignoredFormat, "").replace(camelCase, " ").lowercase(Locale.ROOT).replace(wordBoundary, " ").trim()
    }
}

internal fun StepTarget.editsFieldOnClick(): Boolean =
    type == "checkbox" || type == "radio" || type == "range" || type == "reset"

private fun URI.isWebUri(): Boolean = scheme?.lowercase(Locale.ROOT) in setOf("https", "http") &&
    host != null && rawUserInfo == null && port <= 65535

internal fun URI.ruleOrigin(): Origin? {
    if (scheme != "https" || !isWebUri()) return null
    val suffix = if (port == -1 || port == 443) "" else ":$port"
    return Origin.parse("https://${host.lowercase(Locale.ROOT)}$suffix")
}
