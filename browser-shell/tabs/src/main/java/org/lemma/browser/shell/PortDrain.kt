// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/**
 * B44 (#86): a GeckoView `WebExtension.Port` keeps a native EventDispatcher owned by its session. When the peer's
 * disconnect is already queued on the UI thread and the session closes first, `Port.disconnected` shuts down a
 * dispatcher that no longer exists and the app dies with `NativeException NullHandle()`. A page therefore asks every
 * port it holds to close, and closes its session only once each of them has reported its disconnect (or after
 * [TIMEOUT_MS], so a peer that never answers cannot keep a session alive).
 */
internal class PortDrain<P : Any>(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    private val open = linkedSetOf<P>()
    private var waiting: Runnable? = null
    private var generation = 0

    /** Ports retired and still waiting for their disconnect. */
    val pending: Int get() = open.size

    /** A port that connected; it must disconnect before its session closes. */
    fun track(port: P) { open += port }

    /** The port's disconnect arrived (or it was never usable). */
    fun gone(port: P) {
        if (open.remove(port) && open.isEmpty()) fire()
    }

    /**
     * Runs [action] once every tracked port is gone: at once when there is none, otherwise after the last disconnect
     * or the timeout. [retire] is called for each open port first, to ask the peer to disconnect.
     */
    fun closeThen(retire: (P) -> Unit, action: () -> Unit) {
        val ports = open.toList()
        if (ports.isEmpty()) return action()
        waiting = Runnable(action)
        val mine = ++generation
        postDelayed(Runnable { if (generation == mine) fire() }, timeoutMs)
        ports.forEach { port -> runCatching { retire(port) } }
        if (open.isEmpty()) fire()
    }

    private fun fire() {
        val action = waiting ?: return
        waiting = null
        generation++
        open.clear()
        action.run()
    }

    companion object { const val TIMEOUT_MS = 1_000L }
}
