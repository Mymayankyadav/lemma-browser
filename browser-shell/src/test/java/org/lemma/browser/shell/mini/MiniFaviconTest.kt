// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.MiniFaviconEncoding
import org.lemma.browser.shell.MiniIcoFrame
import org.lemma.browser.shell.faviconEncoding
import org.lemma.browser.shell.faviconIcoFrames
import org.lemma.browser.shell.faviconIcoPixels
import org.lemma.browser.shell.hasPngSignature
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

class MiniFaviconTest {
    @Test
    fun icoDirectoryValidatesOffsetsAndRecognizesEmbeddedPng() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val ico = singleFrameIco(16, 16, png)
        val frame = faviconIcoFrames(ico).single()
        assertEquals(MiniFaviconEncoding.ICO, faviconEncoding(ico))
        assertEquals(MiniIcoFrame(16, 16, 22, png.size), frame)
        assertTrue(hasPngSignature(ico, frame.offset))
        assertNull(faviconEncoding("<html>not an icon</html>".toByteArray()))

        ByteBuffer.wrap(ico).order(LITTLE_ENDIAN).putInt(18, -1)
        assertTrue(faviconIcoFrames(ico).isEmpty())
        assertTrue(faviconIcoFrames(ico.copyOf(13)).isEmpty())
    }

    @Test
    fun legacyIcoReadsTheAlphaMaskAndRejectsTruncatedPixels() {
        val dib = ByteBuffer.allocate(52).order(LITTLE_ENDIAN).apply {
            putInt(0, 40)
            putInt(4, 2)
            putInt(8, 2)
            putShort(12, 1)
            putShort(14, 32)
            putInt(40, 0x00112233)
            putInt(44, 0x00445566)
            put(48, 0x40)
        }.array()
        val ico = singleFrameIco(2, 1, dib)
        assertArrayEquals(intArrayOf(0xff112233.toInt(), 0x00445566), faviconIcoPixels(ico, faviconIcoFrames(ico).single()))

        val truncated = singleFrameIco(2, 1, dib.copyOf(44))
        assertNull(faviconIcoPixels(truncated, faviconIcoFrames(truncated).single()))
    }

    private fun singleFrameIco(width: Int, height: Int, body: ByteArray): ByteArray =
        ByteBuffer.allocate(22 + body.size).order(LITTLE_ENDIAN).apply {
            putShort(2, 1)
            putShort(4, 1)
            put(6, width.toByte())
            put(7, height.toByte())
            putInt(14, body.size)
            putInt(18, 22)
            position(22)
            put(body)
        }.array()
}
