// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.payment

import java.net.URI
import java.util.Locale
import org.lemma.browser.agent.isWebUri

/** Keep the checkout and its return pages private for the lifetime of a Drive seat. */
internal class PaymentProvenance {
    class Tab {
        var restricted = false
        internal var departure: URI? = null
        internal var reachedDeparture = false
    }

    private val checkoutOrigins = mutableSetOf<String>()

    fun protect(tab: Tab, uri: URI?) {
        tab.restricted = true
        tab.departure = null
        tab.reachedDeparture = false
        paymentOrigin(uri)?.let(checkoutOrigins::add)
    }

    fun visit(tab: Tab, uri: URI?) {
        val origin = paymentOrigin(uri)
        if (tab.restricted && uri != null && tab.departure == uri && origin !in checkoutOrigins) {
            tab.reachedDeparture = true
        } else if (tab.restricted || origin in checkoutOrigins) {
            protect(tab, uri)
        }
    }

    fun restricted(tab: Tab, uri: URI?) = tab.restricted || paymentOrigin(uri) in checkoutOrigins

    fun beginDeparture(tab: Tab, uri: URI) {
        if (tab.restricted && paymentOrigin(uri)?.let { it !in checkoutOrigins } == true) tab.departure = uri
    }

    fun finishDeparture(tab: Tab, page: URI?, applied: Boolean) {
        if (tab.departure != null) {
            if (applied && tab.reachedDeparture && page == tab.departure && paymentOrigin(page) !in checkoutOrigins) {
                tab.restricted = false
            } else if (tab.reachedDeparture) {
                protect(tab, page)
            }
        }
        tab.departure = null
        tab.reachedDeparture = false
    }
}

internal fun paymentOrigin(uri: URI?): String? {
    if (uri == null || !uri.isWebUri()) return null
    val port = if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80
    return uri.scheme + "://" + uri.host.lowercase(Locale.ROOT) + ":" + port
}
