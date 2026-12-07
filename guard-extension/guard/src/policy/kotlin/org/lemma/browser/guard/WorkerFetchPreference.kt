// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import java.util.concurrent.CompletableFuture

/** Temporarily selects Gecko's worker fetch path that preserves service-worker provenance. */
internal class WorkerFetchPreference(
    private val read: () -> CompletableFuture<Value>,
    private val writeDefault: (Boolean) -> CompletableFuture<Unit>,
) {
    data class Value(val default: Boolean, val user: Boolean?)

    private var savedDefault: Boolean? = null
    private var tail = CompletableFuture.completedFuture(Unit)

    // The guard and the preference callbacks share the Android main thread.
    fun configure(ownedWrites: Boolean): CompletableFuture<Unit> {
        val previous = tail
        val result = CompletableFuture<Unit>()
        tail = result
        previous.handle { _, _ -> Unit }.thenCompose { restore() }.thenCompose {
            if (ownedWrites && tail === result) acquire(result) else CompletableFuture.completedFuture(Unit)
        }.whenComplete { _, error ->
            if (error == null) result.complete(Unit)
            else {
                // The write may have reached Gecko even if its acknowledgment failed.
                CompletableFuture.completedFuture(Unit).thenCompose { restore() }.whenComplete { _, rollback ->
                    if (rollback != null && rollback !== error) error.addSuppressed(rollback)
                    result.completeExceptionally(error)
                }
            }
        }
        return result
    }

    private fun acquire(scope: CompletableFuture<Unit>): CompletableFuture<Unit> = read().thenCompose { current ->
        if (tail !== scope) return@thenCompose CompletableFuture.completedFuture(Unit)
        check(current.user != true) { "A Gecko user preference overrides worker channel provenance" }
        if (!(current.user ?: current.default)) return@thenCompose CompletableFuture.completedFuture(Unit)
        savedDefault = current.default
        writeDefault(false).thenCompose { read() }.thenApply { applied ->
            check(!applied.default && applied.user != true) { "Gecko did not enable worker channel provenance" }
        }
    }

    private fun restore(): CompletableFuture<Unit> {
        val saved = savedDefault ?: return CompletableFuture.completedFuture(Unit)
        return writeDefault(saved).thenCompose { read() }.thenApply { restored ->
            check(restored.default == saved) { "Gecko did not restore its worker fetch default" }
            savedDefault = null
        }
    }
}
