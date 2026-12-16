// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import junit.framework.TestCase
import org.lemma.browser.core.retireWithDocument
import org.mozilla.geckoview.WebExtension

/** Exercise the production retirement helper against GeckoView's overridable Port test API. */
class BB107PortTest : TestCase() {
    private class QueuedPort : WebExtension.Port() {
        private var receiver: WebExtension.PortDelegate? = null
        var shutdowns = 0

        override fun setDelegate(delegate: WebExtension.PortDelegate?) { receiver = delegate }
        override fun disconnect() { shutdowns++ }

        fun queuePeerDisconnect(): () -> Unit {
            checkNotNull(receiver)
            // Gecko 145 posts the listener, then looks up the delegate at delivery. It always
            // shuts the dispatcher down after onDisconnect, even if the app already did.
            return {
                val current = checkNotNull(receiver)
                current.onPortMessage("queued", this)
                current.onDisconnect(this)
                shutdowns++
            }
        }
    }

    fun testQueuedPeerDisconnectIsTheOnlyShutdownAndOldMessagesAreInert() {
        val retired = QueuedPort()
        val active = QueuedPort()
        val callbacks = mutableListOf<WebExtension.Port>()
        val owner = object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) { callbacks += port }
            override fun onDisconnect(port: WebExtension.Port) { callbacks += port }
        }
        retired.setDelegate(owner)
        val deliverOld = retired.queuePeerDisconnect()
        retired.retireWithDocument()
        active.setDelegate(owner)
        assertEquals(0, retired.shutdowns)
        deliverOld()
        assertEquals(1, retired.shutdowns)
        assertTrue(callbacks.isEmpty())
        active.queuePeerDisconnect().invoke()
        assertEquals(1, active.shutdowns)
        assertEquals(listOf(active, active), callbacks)
    }

    fun testRetirementForwardsOnlyTheRealPeerDisconnectToTheSessionDrain() {
        val retired = QueuedPort()
        val events = mutableListOf<String>()
        retired.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) { events += "stale" }
            override fun onDisconnect(port: WebExtension.Port) { events += "owner" }
        })
        val deliver = retired.queuePeerDisconnect()
        retired.retireWithDocument { peer ->
            assertSame(retired, peer)
            assertEquals(0, retired.shutdowns)
            events += "disconnect"
        }
        assertTrue(events.isEmpty())
        deliver()
        assertEquals(listOf("disconnect"), events)
        assertEquals(1, retired.shutdowns)
    }
}
