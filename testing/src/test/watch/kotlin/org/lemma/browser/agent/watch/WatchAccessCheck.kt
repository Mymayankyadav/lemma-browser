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
        checkGuardedDispatch()
        checkAttemptAudit()
        println("Watch origin rules and guard dispatch order, refusal and cancellation passed")
    }

    private fun checkGuardedDispatch() {
        val events = mutableListOf<String>()
        val allowed = WatchDispatch()
        check(!allowed.finish()) { "A reply without a lease and dispatch cannot publish a view result" }
        events += "armed"
        check(allowed.arm(true) { events.add("dispatch") })
        check(!allowed.arm(true) { error("Duplicate mutation") })
        check(allowed.finish())
        events += "settled"
        check(events == listOf("armed", "dispatch", "settled"))
        check(!allowed.finish())

        val unavailable = WatchDispatch()
        check(unavailable.refuse())
        check(!unavailable.arm(true) { error("Denial must never dispatch") })
        check(!unavailable.finish())

        val revoked = WatchDispatch()
        check(!revoked.arm(false) { error("A lease cannot replace current view permission") })
        check(!revoked.arm(true) { error("A revoked command must not be resumed") })
        check(!revoked.finish())

        val takenOver = WatchDispatch()
        takenOver.cancel()
        check(!takenOver.arm(true) { error("A late lease after Stop must never dispatch") })

        val oldDocument = WatchDispatch()
        check(oldDocument.arm(true) { true })
        oldDocument.cancel()
        check(!oldDocument.finish()) { "Late settlement from the previous document must not publish" }

        val disconnected = WatchDispatch()
        check(!disconnected.arm(true) { false })
        check(!disconnected.finish())
    }

    private fun checkAttemptAudit() {
        for (retirement in listOf("pause", "close", "document change", "permission revoked", "guard lost", "canceled")) {
            val events = mutableListOf<String>()
            val pending = WatchDispatch { events += "audit attempt" }
            check(pending.arm(true) { events += "DOM changed"; true })
            pending.cancel()
            events += "failure: $retirement"
            check(events == listOf("audit attempt", "DOM changed", "failure: $retirement"))
            check(!pending.finish())
            check(!pending.arm(true) { error("A retired action cannot dispatch twice") })
            check(events.count { it == "audit attempt" } == 1)
        }
        var dispatched = false
        val unavailable = WatchDispatch { error("Audit unavailable") }
        check(!unavailable.arm(true) { dispatched = true; true })
        check(!dispatched && !unavailable.finish())

        lateinit var reentrant: WatchDispatch
        reentrant = WatchDispatch { reentrant.cancel() }
        check(!reentrant.arm(true) { error("Retirement during audit must prevent dispatch") })
    }
}
