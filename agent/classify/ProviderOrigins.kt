// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.StepPermission
import java.net.URI
import java.util.Locale

/** Conservative provider boundary. An origin-only frame cannot prove which path it is displaying. */
object ProviderOrigins {
    private val paymentHosts = setOf(
        "stripe.com", "js.stripe.com", "checkout.stripe.com", "hooks.stripe.com", // Stripe
        "razorpay.com", "api.razorpay.com", "checkout.razorpay.com", // Razorpay
        "payu.in", "secure.payu.in", "payu.com", // PayU
        "paytm.com", "securegw.paytm.in", "securegw-stage.paytm.in", // Paytm
        "phonepe.com", "mercury.phonepe.com", "api.phonepe.com", // PhonePe
        "paypal.com", "www.paypal.com", "www.sandbox.paypal.com", // PayPal
        "adyen.com", "checkoutshopper-live.adyen.com", "checkoutshopper-test.adyen.com", // Adyen
        "braintreepayments.com", "assets.braintreegateway.com", "payments.braintree-api.com", // Braintree
        "checkout.com", "frames.checkout.com", "pay.checkout.com", // Checkout.com
        "cashfree.com", "payments.cashfree.com", "sdk.cashfree.com", // Cashfree
        "juspay.in", "api.juspay.in", "hypercheckout.juspay.in", // Juspay
    )
    private val signInHosts = setOf(
        "accounts.google.com", // Google
        "appleid.apple.com", // Apple
        "login.microsoftonline.com", // Microsoft
        "login.live.com", // Microsoft Live
    )
    private val humanHosts = setOf(
        "recaptcha.net", "www.recaptcha.net", // reCAPTCHA
        "hcaptcha.com", "www.hcaptcha.com", "newassets.hcaptcha.com", "assets.hcaptcha.com", // hCaptcha
        "challenges.cloudflare.com", // Cloudflare Turnstile
        "arkoselabs.com", "client-api.arkoselabs.com", // Arkose Labs
        "funcaptcha.com", "client-api.funcaptcha.com", // FunCaptcha
    )

    enum class Kind { PAYMENT, SIGN_IN, HUMAN_CHECK }

    /**
     * Test-only (specs/B48.md Part B): loopback origins, each `http://127.0.0.1:<port>`, that a device fixture asks to
     * be treated as a human-check frame so the hand-off can be exercised without a live CAPTCHA site. Empty at start,
     * and in a release build nothing ever fills it: production code has no caller, and [setTestHumanCheckOrigins]
     * refuses to run unless its caller states the app is debuggable (an instrumentation test reads that from its own
     * `ApplicationInfo`). It can only ADD a hand-off, never remove one, and it accepts only loopback origins, so even a
     * stray call cannot weaken a rule or name a real site.
     */
    @Volatile
    private var testHumanCheck: Set<String> = emptySet()

    /** Replace the test-only list. Returns false, and leaves the list empty, if [debuggable] is false or any entry is not a loopback origin. */
    fun setTestHumanCheckOrigins(origins: Collection<String>, debuggable: Boolean): Boolean {
        if (!debuggable) {
            testHumanCheck = emptySet()
            return false
        }
        val accepted = origins.map { loopbackOrigin(it) ?: run { testHumanCheck = emptySet(); return false } }.toSet()
        testHumanCheck = accepted
        return true
    }

    fun clearTestHumanCheckOrigins() {
        testHumanCheck = emptySet()
    }

    private fun loopbackOrigin(origin: String): String? {
        val uri = runCatching { URI(origin) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) != "http" || uri.rawUserInfo != null || uri.port !in 1..65535 ||
            uri.host != "127.0.0.1" || uri.path.orEmpty().let { it.isNotEmpty() && it != "/" } ||
            uri.rawQuery != null || uri.rawFragment != null) return null
        return "http://127.0.0.1:${uri.port}"
    }

    fun kind(origin: String): Kind? {
        val uri = runCatching { URI(origin) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") ||
            uri.rawUserInfo != null || uri.port > 65535) return null
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
        val path = uri.path.orEmpty()
        if (testHumanCheck.isNotEmpty() && loopbackOrigin(origin) in testHumanCheck) return Kind.HUMAN_CHECK
        fun matchesPath(prefix: String) = path.isEmpty() || path == "/" ||
            path == prefix || path.startsWith("$prefix/")
        return when {
            host in paymentHosts -> Kind.PAYMENT
            host in humanHosts -> Kind.HUMAN_CHECK
            // Google's reCAPTCHA. Treat a bare origin as potentially a challenge.
            host in setOf("google.com", "www.google.com") && matchesPath("/recaptcha") -> Kind.HUMAN_CHECK
            host in signInHosts -> Kind.SIGN_IN
            // Facebook and GitHub login. Bare frame origins are deliberately conservative.
            host in setOf("facebook.com", "www.facebook.com") && matchesPath("/login") -> Kind.SIGN_IN
            host == "github.com" && matchesPath("/login") -> Kind.SIGN_IN
            else -> null
        }
    }

    fun isProvider(origin: String): Boolean = kind(origin) != null

    fun handoff(origin: String): StepPermission.YourTurn? = when (kind(origin)) {
        Kind.PAYMENT -> ClassifiedAction.PAYMENT.handoff()
        Kind.SIGN_IN -> ClassifiedAction.SIGN_IN.handoff()
        Kind.HUMAN_CHECK -> ClassifiedAction.HUMAN_CHECK.handoff()
        null -> null
    }
}
