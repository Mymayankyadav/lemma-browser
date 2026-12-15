// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.StepResult
import java.util.concurrent.CompletableFuture

/** The seat releases its active read before audit and publication finish. Keep both command paths
 * closed until the final reply settles, including while the frame acknowledgements are pending. */
internal class DriveReadGate(private val scheduler: DriveScheduler, private val reading: () -> Boolean) {
    private var publication: CompletableFuture<*>? = null
    val busy get() = reading() || publication?.isDone == false

    fun publishing(reply: CompletableFuture<*>) {
        publication = reply
        reply.whenComplete { _, _ -> scheduler.dispatch { if (publication === reply) publication = null } }
    }

    fun command(start: () -> CompletableFuture<List<StepResult>>): CompletableFuture<List<StepResult>> =
        if (!busy) start() else CompletableFuture<List<StepResult>>().apply {
            completeExceptionally(IllegalStateException("A page map is in progress"))
        }
}
