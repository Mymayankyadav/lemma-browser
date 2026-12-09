// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.core.LookupPrototypeControl
import org.lemma.browser.core.LookupPrototypeGate
import org.lemma.browser.core.LookupPrototypeOpenResult
import org.lemma.browser.core.LookupPrototypeSession
import org.lemma.browser.core.LookupSessions

class AiFixtureGrantTest {
    private class LookupTransport {
        val calls = mutableListOf<String>()
        var duringAttach: () -> Unit = {}
        val lease: LookupPrototypeSession = object : LookupPrototypeSession {
            override fun attachSyntheticControl(gate: LookupPrototypeGate): LookupPrototypeControl? {
                calls += "attach"
                if (!gate.allows()) return null
                duringAttach()
                return object : LookupPrototypeControl {
                    override fun followSyntheticTarget(): Boolean {
                        calls += "follow"
                        return true
                    }

                    override fun close() { calls += "close control" }
                }
            }

            override fun close() { calls += "close lease" }
            override fun onClosed(listener: () -> Unit) = Unit
        }
        private val sessions = LookupSessions { _, _, opened, _ ->
            opened.onResult(LookupPrototypeOpenResult.OPENED)
            lease
        }
        val grant = AiFixtureGrant(sessions) { calls += "stop lookup" }
    }

    @Test fun attachTakeBackAndStopBeforeTheOwnerMenuStarts() {
        val transport = LookupTransport()
        val grant = transport.grant
        val selected = grant.sessions.open("ai:selected", "http://127.0.0.1:8765/b6/seed-alpha", {}, {})

        grant.attach(selected) { false }
        assertFalse(grant.attached)
        assertFalse(grant.follow())
        grant.attach(selected) { true }
        assertTrue(grant.attached)
        assertTrue(grant.follow())
        grant.takeBack()
        assertFalse(grant.attached)
        assertFalse(grant.follow())
        assertEquals(listOf("attach", "attach", "follow", "close control"), transport.calls)

        grant.attach(selected) { true }
        assertTrue(grant.attached)
        grant.stop()
        assertFalse(grant.attached)
        grant.attach(selected) { true }
        assertFalse(grant.follow())
        grant.stop()
        assertEquals(
            listOf("attach", "attach", "follow", "close control", "attach", "close control", "stop lookup"),
            transport.calls,
        )
    }

    @Test fun stopDuringAttachReleasesTheLateControl() {
        val transport = LookupTransport()
        val grant = transport.grant
        transport.duringAttach = grant::stop
        grant.attach(transport.lease) { true }
        assertFalse(grant.attached)
        assertFalse(grant.follow())
        grant.stop()
        assertEquals(listOf("attach", "stop lookup", "close control"), transport.calls)
    }

    @Test fun openResultsReachThePanelBeforeOrAfterTheLeaseArrives() {
        for (result in listOf(LookupPrototypeOpenResult.OPENED, LookupPrototypeOpenResult.UNAVAILABLE)) {
            for (early in listOf(true, false)) {
                val tab = AiFixtureTab()
                val delivered = mutableListOf<LookupPrototypeOpenResult>()
                if (early) tab.recordOpen(result)
                tab.onOpen { delivered += it }
                if (!early) tab.recordOpen(result)
                tab.recordOpen(LookupPrototypeOpenResult.CANCELLED)
                assertEquals(listOf(result), delivered)
                assertEquals(result == LookupPrototypeOpenResult.OPENED, tab.opened)
            }
        }
    }
}
