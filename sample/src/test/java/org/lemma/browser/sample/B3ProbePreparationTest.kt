// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class B3ProbePreparationTest {
    @Test
    fun fixtureRequestsNewGeometryWhenTheViewportChangesAfterTheReply() {
        val restored = B3FixtureViewport(width = 411.0, height = 520.0, pageX = 0.0, pageY = 0.0)
        val preparation = B3ProbePreparation<B3FixtureViewport>()
        preparation.reply = restored.copy(height = 395.0)
        var requests = 0
        val requestFresh: () -> Unit = { requests++ }
        val resolve = { reply: B3FixtureViewport -> reply.takeIf { it == restored } }

        assertNull(preparation.poll(requestFresh, resolve))
        assertEquals("The stale reply must trigger one fresh request", 1, requests)
        assertNull(preparation.poll(requestFresh, resolve))
        assertEquals("The pending request must not be replaced", 1, requests)

        preparation.reply = restored
        assertEquals(restored, preparation.poll(requestFresh, resolve))
        assertEquals(1, requests)
    }

    @Test
    fun ownerPreparationKeepsItsOriginalReply() {
        val snapshot = B3FixtureViewport(width = 411.0, height = 395.0, pageX = 0.0, pageY = 0.0)
        val preparation = B3ProbePreparation<B3FixtureViewport>()
        preparation.reply = snapshot

        assertNull(preparation.poll { null })
        assertEquals(snapshot, preparation.reply)
        assertEquals(snapshot, preparation.poll { it })
    }

    @Test
    fun aRefusedReplyEndsPreparationWithoutRequestingNewGeometry() {
        val preparation = B3ProbePreparation<String>()
        preparation.reply = "unsupported control"
        val refusal = IllegalStateException("unsupported control")
        var requests = 0

        val thrown = assertThrows(IllegalStateException::class.java) {
            preparation.poll(requestFresh = { requests++ }) { throw refusal }
        }

        assertSame(refusal, thrown)
        assertEquals(0, requests)
    }
}
