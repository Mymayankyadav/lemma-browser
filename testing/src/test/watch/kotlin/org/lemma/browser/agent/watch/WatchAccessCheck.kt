// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import org.lemma.browser.rules.Origin
import java.net.URI

object WatchAccessCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        val site = checkNotNull(Origin.parse("https://watch.fixture.invalid"))
        var read = true
        var view = true
        val policy = WatchPolicy { origin, action -> origin == site && if (action == WatchAction.READ) read else view }
        check(watchOrigin(URI("https://watch.fixture.invalid:443/search?q=fixture")) == site)
        check(watchOrigin(URI("http://watch.fixture.invalid")) == null)
        check(watchOrigin(URI("https://user@watch.fixture.invalid")) == null)
        for (action in WatchAction.entries) {
            check(policy.permits(site, false, action))
            check(!policy.permits(site, true, action))
            check(!policy.permits(null, false, action))
            check(!policy.permits(Origin.parse("https://other.fixture.invalid"), false, action))
        }
        view = false
        check(policy.permits(site, false, WatchAction.READ) && !policy.permits(site, false, WatchAction.VIEW))
        read = false
        view = true
        check(!policy.permits(site, false, WatchAction.READ) && !policy.permits(site, false, WatchAction.VIEW))
        val failed = WatchPolicy { _, _ -> error("Rules unavailable") }
        check(!failed.permits(site, false, WatchAction.READ))
        println("Watch private-tab exclusion and current per-origin read/view decisions passed")
    }
}
