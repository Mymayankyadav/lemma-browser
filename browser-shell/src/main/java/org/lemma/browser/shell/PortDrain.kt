// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/**
 * B44 (#86): a page asks its peers to close before closing the session. Each GeckoView port
 * shuts down its own named dispatcher after the disconnect delegate returns. A silent peer
 * cannot keep the session alive beyond [TIMEOUT_MS].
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

    /** Leave Gecko's onDisconnect stack before a final acknowledgement can run the session close. */
    fun disconnecting(port: P) {
        postDelayed(Runnable { gone(port) }, 0L)
    }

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
