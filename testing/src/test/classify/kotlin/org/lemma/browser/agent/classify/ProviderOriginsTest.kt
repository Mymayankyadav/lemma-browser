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

        // The test-only list (B48 Part B): empty, refused unless debuggable, loopback only, and it only ever adds a hand-off.
        val frame = "http://127.0.0.1:8766"
        check(ProviderOrigins.kind(frame) == null) { "the list starts empty" }
        check(!ProviderOrigins.setTestHumanCheckOrigins(listOf(frame), debuggable = false)) { "a release build refuses" }
        check(ProviderOrigins.kind(frame) == null) { "a refused call leaves the list empty" }
        for (bad in listOf("https://stripe.com", "http://127.0.0.1", "http://localhost:8766", "http://127.0.0.1:8766/path",
            "http://127.0.0.1:8766?x=1", "https://127.0.0.1:8766", "http://user@127.0.0.1:8766", "http://192.168.0.1:8766", "nonsense")) {
            check(!ProviderOrigins.setTestHumanCheckOrigins(listOf(frame, bad), debuggable = true)) { "refused: $bad" }
            check(ProviderOrigins.kind(frame) == null) { "a refused call leaves nothing behind: $bad" }
        }
        check(ProviderOrigins.setTestHumanCheckOrigins(listOf(frame), debuggable = true))
        check(ProviderOrigins.kind(frame) == ProviderOrigins.Kind.HUMAN_CHECK)
        check(ProviderOrigins.kind("$frame/") == ProviderOrigins.Kind.HUMAN_CHECK)
        check(ProviderOrigins.handoff(frame) == ClassifiedAction.HUMAN_CHECK.handoff())
        check(ProviderOrigins.kind("http://127.0.0.1:8767") == null) { "another port is not listed" }
        check(ProviderOrigins.kind("http://127.0.0.1:8765") == null)
        check(ProviderOrigins.kind("https://js.stripe.com") == ProviderOrigins.Kind.PAYMENT) { "production hosts are unchanged" }
        check(ProviderOrigins.kind("https://github.com") == ProviderOrigins.Kind.SIGN_IN) { "a bare origin stays conservative" }
        ProviderOrigins.clearTestHumanCheckOrigins()
        check(ProviderOrigins.kind(frame) == null) { "cleared" }
        check(ProviderOrigins.setTestHumanCheckOrigins(listOf(frame), debuggable = true))
        check(!ProviderOrigins.setTestHumanCheckOrigins(listOf(frame), debuggable = false))
        check(ProviderOrigins.kind(frame) == null) { "a later release call empties it" }
    }
}
