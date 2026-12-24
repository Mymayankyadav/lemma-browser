// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.features.DownloadConnection

class MediaWifiGateTest {
    private class Fixture : DownloadConnection {
        var free = false
        var live = true
        var watching = false
        var holds = 0
        val checks = mutableListOf<(Boolean) -> Unit>()
        val starts = mutableListOf<Boolean>()
        val waits = mutableListOf<Prompt>()

        inner class Prompt(val size: Long?, val now: () -> Unit, val cancel: () -> Unit) : MediaWifiGate.Wait {
            override var open = true
            override fun close() { open = false }
        }

        val gate = MediaWifiGate(this, { live }, { checks.add(it) }) { size, now, cancel ->
            Prompt(size, now, cancel).also(waits::add)
        }
        override fun unmetered() = free
        override fun observe(active: Boolean) { watching = active }

        fun offer(size: Long? = 101_000_000, copied: Long = 0, retained: Boolean = true) {
            gate.admit(size, copied, { holds++; retained }) { starts.add(it) }
        }
    }

    @Test fun noFirstByteUntilWifiAndTheExactPlayerAreBothCurrent() {
        val f = Fixture()
        f.offer()
        assertTrue(f.watching)
        assertEquals(101_000_000L, f.waits.single().size)
        assertTrue(f.starts.isEmpty())
        assertTrue(f.checks.isEmpty())
        f.free = true
        f.gate.changed()
        f.gate.changed()
        assertTrue(f.starts.isEmpty())
        f.free = false
        f.checks.single()(true)
        assertTrue(f.starts.isEmpty())
        f.free = true
        f.gate.changed()
        f.checks.last()(true)
        assertEquals(listOf(true), f.starts)
        assertFalse(f.watching)
        assertFalse(f.waits.single().open)
        assertEquals(1, f.holds)
    }

    @Test fun nowCoversOnlyThisTransferAndDoesNotOverrideRevalidation() {
        val f = Fixture()
        f.offer()
        f.waits.single().now()
        f.waits.single().now()
        assertTrue(f.starts.isEmpty())
        f.checks.single()(true)
        f.offer(copied = 1)
        assertEquals(listOf(true, true), f.starts)
        assertEquals(1, f.holds)

        val second = Fixture()
        second.offer()
        assertTrue(second.starts.isEmpty())
        second.waits.single().now()
        second.checks.single()(false)
        assertEquals(listOf(false), second.starts)
        assertTrue(second.gate.waited)
        assertFalse(second.gate.cancelled)
        assertFalse(second.watching)
    }

    @Test fun absentLengthWaitsOnlyWhenTheStreamCrossesTheLimitAndNeverShowsAnInventedSize() {
        val f = Fixture()
        f.offer(100_000_000)
        f.offer(null, 100_000_000)
        f.offer(null, 100_000_001)
        assertEquals(listOf(true, true), f.starts)
        assertEquals(null, f.waits.single().size)
        f.waits.single().cancel()
        assertTrue(f.gate.cancelled)
        assertEquals(listOf(true, true, false), f.starts)
        assertFalse(f.watching)
    }

    @Test fun switchingPageCancellingAndLosingTheHeldChannelEachRetirePendingWork() {
        for (loss in listOf("page", "cancel", "dismiss", "close")) {
            val f = Fixture()
            f.offer()
            val prompt = f.waits.single()
            prompt.now()
            when (loss) {
                "page" -> f.live = false
                "cancel" -> prompt.cancel()
                "dismiss" -> prompt.open = false
                "close" -> f.gate.close()
            }
            f.checks.single()(true)
            f.free = true
            f.gate.changed()
            prompt.now()
            assertEquals(listOf(false), f.starts)
            assertFalse(f.watching)
        }
        val failed = Fixture()
        failed.offer(retained = false)
        assertEquals(listOf(false), failed.starts)
        assertTrue(failed.waits.isEmpty())
    }

    @Test fun laterMeteredChunksWaitAgainAndAFormerPromptCannotReleaseThem() {
        val f = Fixture()
        f.offer()
        f.free = true
        f.gate.changed()
        f.checks.single()(true)
        f.free = false
        f.offer(copied = 5_000_000)
        f.waits.first().now()
        f.waits.first().cancel()
        f.checks.first()(true)
        assertEquals(listOf(true), f.starts)
        assertTrue(f.watching)
        f.waits.last().now()
        f.checks.last()(true)
        assertEquals(listOf(true, true), f.starts)
        assertEquals(2, f.holds)
    }
}
