// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.util.concurrent.CompletableFuture

/** Serial worker queue. Its callbacks and durable rate writes never run on the UI thread. */
internal fun interface ResearchReadQueue {
    fun after(delayMillis: Long, action: () -> Unit): AutoCloseable
}

/** One B38 run retains the B20 counters across Pause/Resume and shares its origin/day quota. */
internal class PublicResearchRecipeSession<T>(
    private val access: PublicResearchAccess,
    private val rate: RateBudget,
    private val queue: ResearchReadQueue,
    private val reader: (PublicResearchReadRoute) -> CompletableFuture<T>,
) {
    private val used = mutableMapOf<String, Int>()

    fun read(url: String): CompletableFuture<T> = Request(url).start()

    private inner class Request(private val url: String) {
        private inner class Scheduled { var handle: AutoCloseable? = null }
        private val result = CompletableFuture<T>()
        private val lock = Any()
        private var scheduled: Scheduled? = null
        private var active: CompletableFuture<T>? = null

        fun start(): CompletableFuture<T> {
            result.whenComplete { _, _ ->
                synchronized(lock) {
                    scheduled?.handle?.close()
                    scheduled = null
                    if (result.isCancelled) active?.cancel(false)
                    active = null
                }
            }
            schedule(0)
            return result
        }

        private fun schedule(delay: Long) {
            val ticket = Scheduled()
            synchronized(lock) {
                if (result.isDone) return
                scheduled = ticket
            }
            val handle = queue.after(delay) {
                val current = synchronized(lock) {
                    if (result.isDone || scheduled !== ticket) false else { scheduled = null; true }
                }
                if (current) attempt()
            }
            synchronized(lock) {
                if (scheduled === ticket && !result.isDone) ticket.handle = handle else handle.close()
            }
        }

        private fun attempt() {
            if (result.isDone) return
            try {
                val route = access.route(url)
                if (route == null || !access.allows(url)) throw SecurityException("Research read route is unavailable")
                val count = used[route.recipe.id] ?: 0
                val delay = rate.delay(route.recipe, count)
                if (delay > 0) { schedule(delay); return }
                try { rate.take(route.recipe, count) } catch (failure: RuntimeException) {
                    // Another B20 session may have reserved the same origin after the delay check.
                    val retry = runCatching { rate.delay(route.recipe, count) }.getOrNull()
                    if (retry != null && retry > 0) { schedule(retry); return }
                    throw failure
                }
                used[route.recipe.id] = count + 1 // Cancellation never refunds a durable reservation.
                val loading = synchronized(lock) {
                    if (result.isDone) return
                    access.read(url) { reader(route) }.also { active = it }
                }
                loading.whenComplete { document, failure ->
                    if (failure == null) result.complete(document) else result.completeExceptionally(failure)
                }
            } catch (failure: RuntimeException) {
                result.completeExceptionally(failure)
            }
        }
    }
}
