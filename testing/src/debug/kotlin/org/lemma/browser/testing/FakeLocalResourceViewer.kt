// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.testing

import java.util.concurrent.CompletableFuture
import org.lemma.browser.core.resources.LocalResourceViewer
import org.lemma.browser.core.resources.LocalViewerDescription
import org.lemma.browser.core.resources.LocalViewerOperation
import org.lemma.browser.core.resources.LocalViewerReply

/** Test-only native viewer. Cancel deliberately permits late completion to exercise the host fence. */
class FakeLocalResourceViewer(override val description: LocalViewerDescription) : LocalResourceViewer {
    val operations = mutableListOf<LocalViewerOperation>()
    val cancelled = mutableListOf<String>()
    private val replies = linkedMapOf<String, CompletableFuture<LocalViewerReply>>()
    var closeCount = 0
        private set
    var backCount = 0
        private set
    var canGoBack = false
    var failRead = false
    var failClose = false
    var failCancel = false

    override fun read(operation: LocalViewerOperation): CompletableFuture<LocalViewerReply> {
        check(!failRead)
        operations += operation
        return CompletableFuture<LocalViewerReply>().also { replies[operation.id] = it }
    }

    fun complete(reply: LocalViewerReply, operationId: String = operations.last().id): Boolean =
        checkNotNull(replies[operationId]).complete(reply)

    fun fail(operationId: String = operations.last().id): Boolean =
        checkNotNull(replies[operationId]).completeExceptionally(IllegalStateException("synthetic viewer failure"))

    override fun cancel(operationId: String) {
        cancelled += operationId
        check(!failCancel)
    }

    override fun back(): Boolean {
        backCount++
        return canGoBack
    }

    override fun close() {
        closeCount++
        check(!failClose)
    }
}
