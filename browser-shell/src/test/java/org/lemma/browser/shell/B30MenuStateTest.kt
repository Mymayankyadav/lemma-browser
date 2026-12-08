// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.IOException
import java.util.function.IntPredicate
import org.junit.Assert.*
import org.junit.Test

class B30MenuStateTest {
    @Test fun forwardsJavaDefaultMethodsAndOnlyInterceptsDeclaredOverrides() {
        val calls = mutableListOf<String>()
        val original = object : IntPredicate {
            override fun test(value: Int) = value == 1
            override fun negate(): IntPredicate {
                calls += "default"
                return IntPredicate { it == 42 }
            }
        }
        val wrapper = menuDelegate(IntPredicate::class.java, original, object : IntPredicate {
            override fun test(value: Int) = value == 7
        })
        assertTrue(wrapper.test(7))
        assertFalse(wrapper.test(1))
        assertTrue(wrapper.negate().test(42))
        assertEquals(listOf("default"), calls)
        assertTrue(wrapper.and(IntPredicate { true }).test(1))
        assertTrue(wrapper == wrapper)
        assertFalse(wrapper == original)
    }

    @Test fun bookmarkCannotRequestAnyWriteUntilTheStoredStateIsKnown() {
        val state = MenuBookmarkState()
        assertNull(state.saved)
        assertNull(state.requestedValue())
        state.loaded(true)
        assertEquals(false, state.requestedValue())
        state.loaded(false)
        assertEquals(true, state.requestedValue())
    }

    @Test fun backgroundTabPersistsOneSnapshotWithOriginalSelection() {
        val before = TabSnapshot(4, listOf(ManualTab("a"), ManualTab("b")), "a")
        val writes = mutableListOf<Pair<TabSnapshot, TabSnapshot>>()
        val after = menuPersistBackground(before, "new", "https://example.test/file") { old, next -> writes += old to next }
        assertEquals(listOf("a", "new", "b"), after.tabs.map { it.id })
        assertEquals("a", after.selected)
        assertEquals(5L, after.revision)
        assertEquals(listOf(before to after), writes)
        assertEquals(listOf("a", "b"), before.tabs.map { it.id })
        var live = before
        try {
            live = menuPersistBackground(before, "failed", null) { _, _ -> throw IOException("Full disk") }
            fail("A failed write must not publish the next tab state")
        } catch (_: IOException) { assertSame(before, live) }
    }

    @Test fun pictureInPictureRequiresBothFullscreenAcknowledgmentsForTheExactTarget() {
        assertTrue(menuCanEnterPictureInPicture("video-b", "video-b", true, true, true))
        assertFalse(menuCanEnterPictureInPicture("video-b", "video-a", true, true, true))
        assertFalse(menuCanEnterPictureInPicture(null, null, true, true, true))
        assertFalse(menuCanEnterPictureInPicture("b", "b", false, true, true))
        assertFalse(menuCanEnterPictureInPicture("b", "b", true, false, true))
        assertFalse(menuCanEnterPictureInPicture("b", "b", true, true, false))
    }

    @Test fun contextDownloadRejectsProtectedOrUnknownMediaEvenWhenHeadersAreMisleading() {
        val address = "https://example.test/opaque"
        val mp4 = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray()
        for (mime in listOf("video/mp4", "application/octet-stream", "text/plain", "image/png")) {
            assertFalse(menuDownloadAllowed(address, mime, mp4, false))
            assertFalse(menuDownloadAllowed(address, mime, mp4, true))
        }
        assertFalse(menuDownloadAllowed(address, "text/plain", "#EXTM3U\nsegment.ts".toByteArray(), false))
        assertFalse(menuDownloadAllowed(address, "text/xml", "<?xml version=\"1.0\"?><MPD type=\"dynamic\">".toByteArray(), false))
        assertFalse(menuDownloadAllowed(address, "audio/wav", "anything".toByteArray(), false))
        assertFalse(menuDownloadAllowed(address, "application/octet-stream", byteArrayOf(1, 2, 3), false))
        assertFalse(menuDownloadAllowed("https://example.test/video.mp4", "text/plain", "anything".toByteArray(), false))
        assertFalse(menuDownloadAllowed(address, "text/plain", byteArrayOf(), false))
        assertTrue(menuDownloadAllowed(address, "text/plain", "Synthetic fixture document\n".toByteArray(), false))
        assertTrue(menuDownloadAllowed(address, "application/octet-stream", "%PDF-1.7\n".toByteArray(), false))
        val png = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)
        assertTrue(menuDownloadAllowed(address, "image/png", png, true))
        assertFalse(menuDownloadAllowed(address, "image/png", "login page".toByteArray(), true))
    }
}
