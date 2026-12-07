// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Joins two independent blocking listeners for one request. Its owner calls it on one dispatcher. */
internal class OwnedWriteFence(
    private val page: URI,
    private val mayOwnWorker: Boolean,
    private val current: () -> Boolean,
    private val evaluate: () -> CompletionStage<Boolean>,
    private val retired: () -> Unit,
    private val expected: RequestEndpoint? = null,
    val requiresPasskey: Boolean = false,
) {
    data class Request(val id: String, val method: String, val uri: URI, val tab: Int)

    private var ownerTab: Int? = null
    private var active = false
    private var closed = false
    private var checking = false
    private var releasing = false
    private var browser: Request? = null
    private var network: Request? = null
    var networkId: String? = null
        private set
    private val admitted = CompletableFuture<Boolean>()
    private val networkVote = CompletableFuture<Boolean>()
    private val audited = CompletableFuture<Boolean>()

    fun bind(tab: Int): Boolean {
        if (closed || ownerTab != null || tab < 0 || !current()) return false
        ownerTab = tab
        return true
    }

    fun activate(): Boolean {
        if (closed || active || ownerTab == null || !current()) return false
        active = true
        return true
    }

    fun observe(request: Request, sequence: String): CompletableFuture<Boolean> {
        if (!eligible(request) || network != null || sequence.isEmpty()) {
            cancel()
            return CompletableFuture.completedFuture(false)
        }
        network = request
        networkId = sequence
        join()
        return networkVote
    }

    fun capture(request: Request, workerProved: Boolean): CompletableFuture<Boolean> {
        if (!eligible(request) || browser != null || request.tab == -1 && !workerProved || request.tab >= 0 && workerProved) {
            cancel()
            return CompletableFuture.completedFuture(false)
        }
        browser = request
        join()
        return admitted
    }

    private fun eligible(request: Request): Boolean = !closed && active && current() &&
        request.id.matches(Regex("[0-9]{1,20}")) &&
        (request.method in setOf("POST", "PUT", "PATCH") || request.tab == ownerTab && request.method == expected?.method &&
            (request.method == "GET" || request.method == "DELETE" && requiresPasskey)) &&
        (expected == null || request.method == expected.method && request.uri == expected.uri) &&
        request.uri.isWebUri() && request.uri.rawUserInfo == null && request.uri.rawFragment == null &&
        origin(request.uri) == origin(page) &&
        (request.tab == ownerTab || request.tab == -1 && mayOwnWorker && !requiresPasskey)

    private fun join() {
        if (browser == null || network == null || checking || closed) return
        if (browser != network) { cancel(); return }
        checking = true
        authorize { allowed ->
            if (allowed) admitted.complete(true) else cancel()
        }
    }

    fun release(): CompletableFuture<Boolean> {
        if (closed || releasing || !admitted.getNow(false) || !current()) {
            cancel()
            return CompletableFuture.completedFuture(false)
        }
        releasing = true
        authorize { allowed ->
            if (allowed) networkVote.complete(true) else cancel()
        }
        return audited
    }

    fun mayAudit(sequence: String): Boolean = !closed && current() && releasing &&
        networkVote.getNow(false) && sequence == networkId

    fun auditCompleted(sequence: String, accepted: Boolean) {
        if (accepted && mayAudit(sequence)) audited.complete(true) else cancel()
    }

    fun cancel() {
        if (closed) return
        closed = true
        active = false
        admitted.complete(false)
        networkVote.complete(false)
        audited.complete(false)
        retired()
    }

    private fun authorize(done: (Boolean) -> Unit) {
        try {
            evaluate().whenComplete { allowed, error -> done(error == null && allowed == true && !closed && current()) }
        } catch (_: RuntimeException) { done(false) }
    }

    private fun origin(uri: URI) = Triple(uri.scheme, uri.host.lowercase(),
        uri.port.takeIf { it != -1 } ?: if (uri.scheme == "https") 443 else 80)
}
