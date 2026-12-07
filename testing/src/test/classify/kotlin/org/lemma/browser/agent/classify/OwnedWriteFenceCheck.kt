// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.OwnedWriteFence
import org.lemma.browser.agent.RequestEndpoint
import java.net.URI
import java.util.concurrent.CompletableFuture

internal object OwnedWriteFenceCheck {
    private val page = URI("https://shop.fixture.invalid/cart")
    private val request = OwnedWriteFence.Request("42", "POST", page.resolve("/cart/add?item=fixture"), 17)

    fun run() {
        val get = request.copy(method = "GET", uri = page.resolve("/cart/add?id=17"))
        for (planned in listOf(false, true)) {
            val endpoint = if (planned) RequestEndpoint("GET", get.uri) else null
            val fence = OwnedWriteFence(page, false, { true }, { CompletableFuture.completedFuture(true) }, {}, endpoint)
            check(fence.bind(17) && fence.activate())
            val network = fence.observe(get, "get")
            val captured = fence.capture(get, false)
            if (planned) {
                check(captured.join() && !network.isDone)
                val released = fence.release()
                check(network.join() && !released.isDone)
                fence.auditCompleted("get", true)
                check(released.join())
            } else check(!captured.join() && !network.join())
        }
        for (candidate in listOf(get.copy(uri = page.resolve("/cart/add?id=18")),
            get.copy(method = "POST"), get.copy(tab = -1))) {
            val fence = OwnedWriteFence(page, true, { true }, { error("A changed planned GET must not reach rules") }, {},
                RequestEndpoint("GET", get.uri))
            check(fence.bind(17) && fence.activate())
            check(!fence.observe(candidate, "get").join())
        }
        for (method in listOf("POST", "DELETE")) {
            val exact = request.copy(method = method, uri = page.resolve("/account/change?id=fixture"))
            val endpoint = RequestEndpoint(method, exact.uri)
            val fence = OwnedWriteFence(page, false, { true }, { CompletableFuture.completedFuture(true) }, {},
                endpoint, requiresPasskey = true)
            check(fence.bind(17) && fence.activate())
            val vote = fence.observe(exact, "2")
            check(fence.capture(exact, false).join() && !vote.isDone)
            val released = fence.release()
            check(vote.join() && !released.isDone)
            fence.auditCompleted("2", true)
            check(released.join())

            for (candidate in listOf(exact.copy(tab = -1), exact.copy(tab = 18), exact.copy(method = "PATCH"),
                exact.copy(uri = page.resolve("/account/change?id=other")))) {
                val exactFence = OwnedWriteFence(page, true, { true }, { error("Mismatched request reached rules") }, {},
                    endpoint, requiresPasskey = true)
                check(exactFence.bind(17) && exactFence.activate())
                check(!exactFence.observe(candidate, "2").join())
            }
        }
        val delete = request.copy(method = "DELETE")
        val unsigned = OwnedWriteFence(page, false, { true }, { error("Unsigned DELETE reached rules") }, {},
            RequestEndpoint(delete.method, delete.uri))
        check(unsigned.bind(17) && unsigned.activate())
        check(!unsigned.observe(delete, "2").join())

        for (worker in listOf(false, true)) for (browserFirst in listOf(false, true)) {
            var checks = 0
            val fence = OwnedWriteFence(page, worker, { true }, { checks++; CompletableFuture.completedFuture(true) }, {})
            check(fence.bind(17) && fence.activate())
            val actual = request.copy(tab = if (worker) -1 else 17)
            val admitted = if (browserFirst) fence.capture(actual, worker) else null
            if (admitted != null) check(!admitted.isDone)
            val network = fence.observe(actual, "7")
            val preview = admitted ?: fence.capture(actual, worker)
            check(preview.join() && !network.isDone && checks == 1)
            val released = fence.release()
            check(network.join() && !released.isDone && checks == 2 && fence.mayAudit("7"))
            check(!fence.mayAudit("8"))
            fence.auditCompleted("7", true)
            check(released.join())
            check(!fence.observe(actual, "8").join())
        }
        val bad = listOf(request.copy(id = "43"), request.copy(method = "DELETE"), request.copy(tab = 18),
            request.copy(uri = URI("https://other.fixture.invalid/cart/add")), request.copy(tab = -1))
        for (candidate in bad) {
            var checks = 0
            val fence = OwnedWriteFence(page, false, { true }, { checks++; CompletableFuture.completedFuture(true) }, {})
            check(fence.bind(17) && fence.activate())
            val network = fence.observe(request, "1")
            check(!fence.capture(candidate, false).join() && !network.join() && checks == 0)
        }
        for (denial in listOf("policy", "epoch", "audit", "cancel")) {
            var current = true
            var checks = 0
            val fence = OwnedWriteFence(page, true, { current }, {
                CompletableFuture.completedFuture(++checks == 1 || denial != "policy")
            }, {})
            check(fence.bind(17) && fence.activate())
            val network = fence.observe(request, "1")
            check(fence.capture(request, false).join())
            val released = fence.release()
            if (denial == "epoch") current = false
            if (denial == "cancel") fence.cancel()
            fence.auditCompleted("1", denial != "audit")
            check(!released.join())
            if (denial == "policy") check(!network.join())
        }
        for (throwing in listOf(false, true)) {
            val blocked = OwnedWriteFence(page, false, { true }, {
                if (throwing) throw IllegalStateException("Policy unavailable")
                CompletableFuture.completedFuture(false)
            }, {})
            check(blocked.bind(17) && blocked.activate())
            val held = blocked.observe(request, "1")
            check(!blocked.capture(request, false).join() && !held.join())
            check(!blocked.release().join() && !blocked.mayAudit("1"))
        }
        val slowPolicy = CompletableFuture<Boolean>()
        val closed = OwnedWriteFence(page, false, { true }, { slowPolicy }, {})
        check(!closed.activate() && closed.bind(17) && closed.activate())
        val network = closed.observe(request, "1")
        val preview = closed.capture(request, false)
        check(!preview.isDone && !network.isDone)
        closed.cancel()
        slowPolicy.complete(true)
        check(!preview.join() && !network.join() && !closed.release().join())

        val missing = OwnedWriteFence(page, false, { true }, { error("Missing peer cannot authorize") }, {})
        check(missing.bind(17) && missing.activate())
        val orphan = missing.capture(request, false)
        check(!orphan.isDone)
        missing.cancel()
        check(!orphan.join())
    }
}
