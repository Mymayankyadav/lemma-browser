// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import java.util.concurrent.CompletableFuture

/** Retry a withdrawn capture proof while the same capture target is current. */
internal fun <T> captureWithRetry(
    retries: Int,
    current: () -> Boolean,
    begin: () -> CompletableFuture<Any?>,
    withdrawnPlan: Any,
    finish: (plan: Any?, invalidate: () -> Unit) -> CompletableFuture<T?>,
): CompletableFuture<T?> {
    var invalidated = false
    return begin().thenCompose { plan ->
        if (plan === withdrawnPlan) {
            invalidated = true
            CompletableFuture.completedFuture(null)
        } else finish(plan) { invalidated = true }
    }.thenCompose { image ->
        if (invalidated && retries > 0 && current()) {
            captureWithRetry(retries - 1, current, begin, withdrawnPlan, finish)
        } else CompletableFuture.completedFuture(image)
    }.exceptionally { null }
}
