// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B44 (#86): a session closes only after the extension ports it owns have disconnected. */
class PortDrainTest {
    private val scheduled = mutableListOf<Pair<Runnable, Long>>()
    private val log = mutableListOf<String>()
    private fun drain() = PortDrain<String>({ task, delay -> scheduled += task to delay })

    @Test fun aSessionWithoutPortsClosesAtOnce() {
        drain().closeThen({ log += "retire $it" }) { log += "close" }
        assertEquals(listOf("close"), log)
    }

    @Test fun theSessionClosesOnlyAfterEveryPortHasDisconnected() {
        val drain = drain()
        drain.track("icon"); drain.track("menu")
        drain.closeThen({ log += "retire $it" }) { log += "close" }
        assertEquals(listOf("retire icon", "retire menu"), log)
        drain.gone("icon")
        assertFalse("close" in log)
        drain.gone("menu")
        assertEquals(listOf("retire icon", "retire menu", "close"), log)
    }

    @Test fun aPeerThatNeverAnswersCannotKeepTheSessionOpenAndTheCloseRunsOnce() {
        val drain = drain()
        drain.track("video")
        drain.closeThen({}) { log += "close" }
        assertEquals(PortDrain.TIMEOUT_MS, scheduled.single().second)
        scheduled.single().first.run()
        assertEquals(listOf("close"), log)
        drain.gone("video")
        scheduled.single().first.run()
        assertEquals(listOf("close"), log)
    }

    @Test fun aDisconnectThatArrivesDuringRetirementStillClosesOnce() {
        val drain = drain()
        drain.track("icon")
        drain.closeThen({ drain.gone(it) }) { log += "close" }
        assertEquals(listOf("close"), log)
        assertTrue(drain.pending == 0)
    }

    @Test fun sessionCloseFollowsTheLastGeckoDispatcherShutdown() {
        val drain = drain()
        drain.track("icon")
        drain.track("video")
        drain.closeThen({}) { log += "close" }
        for (port in listOf("icon", "video")) {
            drain.disconnecting(port)
            assertFalse("close" in log)
            // GeckoView shuts down this port only after the delegate returns.
            log += "shutdown $port"
            scheduled.removeAt(1).also { assertEquals(0L, it.second) }.first.run()
        }
        scheduled.single().first.run()
        assertEquals(listOf("shutdown icon", "shutdown video", "close"), log)
    }

    @Test fun closingDuringTheLastCallbackKeepsTheSameTimeoutAndClosesOnlyOnce() {
        val drain = drain()
        drain.track("menu")
        drain.disconnecting("menu")
        drain.closeThen({}) { log += "close" }
        assertTrue(log.isEmpty())
        assertEquals(listOf(0L, PortDrain.TIMEOUT_MS), scheduled.map { it.second })
        scheduled.last().first.run()
        scheduled.first().first.run()
        assertEquals(listOf("close"), log)
    }

    @Test fun aRetiredSessionDrainsIndependentlyOfItsReplacementOnTheSameQueue() {
        val retired = drain()
        retired.track("menu")
        retired.closeThen({}) { log += "old" }
        retired.disconnecting("menu")
        val replacement = drain()
        replacement.track("menu")
        replacement.closeThen({}) { log += "new" }
        assertEquals(listOf(PortDrain.TIMEOUT_MS, 0L, PortDrain.TIMEOUT_MS), scheduled.map { it.second })
        scheduled[1].first.run()
        scheduled[0].first.run()
        assertEquals(listOf("old"), log)
        assertEquals(1, replacement.pending)
        // This peer is silent. Its deadline still closes the replacement, once.
        scheduled[2].first.run()
        replacement.disconnecting("menu")
        scheduled.last().first.run()
        assertEquals(listOf("old", "new"), log)
        assertEquals(0, retired.pending)
        assertEquals(0, replacement.pending)
    }

    @Test fun replacedReaderSourcesStayInTheirSessionUntilBothCallbacksReturn() {
        val drain = drain()
        drain.track("old source")
        drain.track("new source")
        // Navigation retired the old source, and the new source's peer has just disconnected.
        drain.disconnecting("new source")
        drain.closeThen({}) { log += "close" }
        scheduled.first().first.run()
        assertEquals(1, drain.pending)
        assertTrue(log.isEmpty())
        drain.disconnecting("old source")
        assertTrue(log.isEmpty())
        assertEquals(listOf(0L, PortDrain.TIMEOUT_MS, 0L), scheduled.map { it.second })
        scheduled.last().first.run()
        assertEquals(listOf("close"), log)
        scheduled[1].first.run()
        assertEquals(listOf("close"), log)
    }
}
