// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

/** UI-thread registry of parent-process exit receipts, independent of public page/port epochs. */
internal class SecureRendererTracker {
    private val exited = mutableSetOf<String>()
    private val pending = mutableMapOf<String, MutableSet<() -> Unit>>()

    fun watch(token: String, retired: () -> Unit): AutoCloseable? {
        if (!valid(token) || token in exited) return null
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
        val callbacks = pending.remove(token)?.toList().orEmpty()
        callbacks.forEach { it() }
    }

    companion object {
        fun valid(token: String) = token.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
    }
}
