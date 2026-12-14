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

    fun kind(origin: String): Kind? {
        val uri = runCatching { URI(origin) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") ||
            uri.rawUserInfo != null || uri.port > 65535) return null
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
        val path = uri.path.orEmpty()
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
        Kind.HUMAN_CHECK -> StepPermission.YourTurn("Complete the check yourself", "Drive is paused at a human check.")
        null -> null
    }
}
