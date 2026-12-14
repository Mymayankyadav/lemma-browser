// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.PrivateSaveDetails

class B49PrivateSaveTest {
    @Test fun cancelDiscardsTheResponseExactlyOnceAndCannotSaveLater() {
        val closed = CountDownLatch(1)
        val closes = AtomicInteger()
        val body = object : InputStream() {
            override fun read(): Int = error("Cancel must not consume the file")
            override fun close() {
                closes.incrementAndGet()
                closed.countDown()
            }
        }
        val owner = OwnerInteraction(secureDialogs = true) { true }
        val request = checkNotNull(owner.begin { BrowserDownloads.discard(body) })
        request.cancel()
        request.cancel()
        request.finish { error("A cancelled response must not be saved") }
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertEquals(1, closes.get())
        assertTrue(!request.pending)
    }

    @Test fun sizeIsUnknownWithoutLengthAndFormattedWhenKnown() {
        val unknown = PrivateSaveDetails("image.png", null, true)
        assertEquals("image.png", unknown.name)
        assertTrue(unknown.image)
        assertEquals("Unknown size", unknown.size("Unknown size") { error("No length to format") })
        assertEquals("42 bytes", unknown.copy(bytes = 42).size("Unknown size") { "$it bytes" })
        assertEquals("Unknown size", unknown.copy(bytes = -1).size("Unknown size") { error("Invalid length") })
    }
}
