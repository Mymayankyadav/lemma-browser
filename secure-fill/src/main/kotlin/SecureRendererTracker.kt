// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

/** UI-thread registry of parent-process exit receipts, independent of public page/port epochs. */
internal class SecureRendererTracker {
    private val exited = mutableSetOf<String>()
    private val retiring = mutableSetOf<String>()
    private val pending = mutableMapOf<String, MutableSet<() -> Unit>>()

    fun watch(token: String, retired: () -> Unit): AutoCloseable? {
        if (!valid(token) || token in exited || token in retiring) return null
        pending.getOrPut(token) { mutableSetOf() }.add(retired)
        return AutoCloseable {
            pending[token]?.let { callbacks ->
                callbacks.remove(retired)
                if (callbacks.isEmpty()) pending.remove(token)
            }
        }
    }

    fun onExit(token: String) {
        if (!valid(token) || !exited.add(token)) return
        retiring.remove(token)
        val callbacks = pending.remove(token)?.toList().orEmpty()
        callbacks.forEach { it() }
    }

    fun onRetiring(token: String): Boolean = valid(token) && token !in exited && retiring.add(token)
    fun hasPending(token: String): Boolean = pending[token]?.isNotEmpty() == true

    companion object {
        fun valid(token: String) = token.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
    }
}

/** IPC shutdown prevents admission; only an OS death witness retires an outstanding edit. */
internal class SecureRendererDeaths(
    private val tracker: SecureRendererTracker,
    private val processGone: (Int) -> Boolean,
    private val later: (() -> Unit) -> Unit,
) {
    fun onShutdown(token: String, pid: Int) {
        if (pid <= 0 || !tracker.onRetiring(token)) return
        fun probe() {
            if (!tracker.hasPending(token)) return
            if (processGone(pid)) tracker.onExit(token) else later(::probe)
        }
        probe()
    }
}
