// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

object ProviderOriginsTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val payment = listOf("stripe.com", "api.razorpay.com", "secure.payu.in", "securegw.paytm.in",
            "mercury.phonepe.com", "www.paypal.com", "checkoutshopper-live.adyen.com", "assets.braintreegateway.com",
            "frames.checkout.com", "payments.cashfree.com", "api.juspay.in")
        val signIn = listOf("accounts.google.com", "appleid.apple.com", "login.microsoftonline.com",
            "login.live.com", "www.facebook.com/login", "github.com/login")
        val human = listOf("www.google.com/recaptcha/api2/anchor", "recaptcha.net", "hcaptcha.com",
            "challenges.cloudflare.com", "client-api.arkoselabs.com", "funcaptcha.com")
        for ((kind, hosts) in listOf(ProviderOrigins.Kind.PAYMENT to payment,
            ProviderOrigins.Kind.SIGN_IN to signIn, ProviderOrigins.Kind.HUMAN_CHECK to human)) {
            for (host in hosts) {
                val address = "https://$host"
                check(ProviderOrigins.kind(address) == kind) { address }
                check(ProviderOrigins.isProvider(address))
                check(ProviderOrigins.handoff(address) != null)
            }
        }
        for (address in listOf("https://stripe.com.evil.example", "https://notstripe.com",
            "https://accounts.google.com.evil.example", "https://hcaptcha.com.evil.example",
            "https://stripe.com@evil.example", "https://github.com/login-extra", "https://google.com/recaptcha-extra",
            "https://github.com/user/repo", "not a URL")) {
            check(!ProviderOrigins.isProvider(address)) { address }
        }
        check(ProviderOrigins.handoff("https://challenges.cloudflare.com") == ClassifiedAction.HUMAN_CHECK.handoff())
        check(ProviderOrigins.handoff("https://github.com") == ClassifiedAction.SIGN_IN.handoff())
    }
}
