// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabMediaRetentionTest {
    @Test fun closingImmediatelyPausesAndWithdrawsOnlyTheClosedTabsMedia() {
        val closed = Any()
        val background = Any()
        val published = mutableListOf(background, closed)
        val paused = mutableListOf<Any>()
        val retention = TabMediaRetention<Any>(paused::add, { published.remove(it) })
        assertTrue(retention.activated(closed))
        assertTrue(paused.isEmpty())
        retention.setRetained(true)
        assertEquals(listOf(closed), paused)
        assertEquals(listOf(background), published)
        retention.setRetained(true)
        assertEquals("Repeated view refresh must not pause a second time", 1, paused.size)
    }

    @Test fun queuedPlayWhileClosedCannotRepublishAndUndoDoesNotAutoplay() {
        val engine = Any()
        var pauses = 0
        var withdrawals = 0
        var publications = 0
        val retention = TabMediaRetention<Any>({ pauses++ }, { withdrawals++ })
        fun play() { if (retention.activated(engine)) publications++ }
        play()
        retention.setRetained(true)
        play()
        assertEquals(1, publications)
        assertEquals(2, pauses)
        assertEquals(2, withdrawals)
        retention.setRetained(false)
        assertFalse(retention.retained)
        assertEquals(1, publications)
        assertEquals(2, pauses)
        play()
        assertEquals(2, publications)
    }

    @Test fun privateMediaAndLateActivationArePausedWithoutPersonalRegistration() {
        val engine = Any()
        val paused = mutableListOf<Any>()
        val retention = TabMediaRetention<Any>(paused::add, {})
        retention.setRetained(true)
        assertFalse(retention.activated(engine))
        assertEquals(listOf(engine), paused)
        retention.ended(engine)
        retention.setRetained(false)
        retention.setRetained(true)
        assertEquals("An ended media controller must not be reused", 1, paused.size)
    }
}
