// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

class MiniFaviconTest {
    @Test
    fun fallbackOnlyUsesTheCanonicalPersonalOrigin() {
        assertEquals(URI("https://example.test/favicon.ico"),
            MiniFaviconPolicy.defaultIcon("https://EXAMPLE.test:443/page?account=fixture#section"))
        assertEquals(URI("http://127.0.0.1:8765/favicon.ico"),
            MiniFaviconPolicy.defaultIcon("http://127.0.0.1:8765/page"))
        assertEquals(URI("https://[::1]:8443/favicon.ico"),
            MiniFaviconPolicy.defaultIcon("https://[::1]:8443/page"))
        for (url in listOf("about:blank", "file:///tmp/page", "javascript:0", "https://name@example.test/page")) {
            assertNull(MiniFaviconPolicy.defaultIcon(url))
        }
    }

    @Test
    fun manifestIconsAndRedirectsStayOnTheOriginAndUseSupportedTypes() {
        val page = "https://example.test/article"
        val icon = URI("https://example.test/assets/icon.png?v=2")
        assertEquals(icon, MiniFaviconPolicy.manifestIcon(page, icon.toString(), "IMAGE/PNG"))
        assertEquals(icon, MiniFaviconPolicy.redirect(URI("https://example.test/favicon.ico"), "/assets/icon.png?v=2"))
        assertNull(MiniFaviconPolicy.manifestIcon(page, icon.toString(), "image/svg+xml"))
        for (target in listOf("http://example.test/icon.png", "https://example.test:444/icon.png",
            "https://example.test@other.test/icon.png", "https://other.test/icon.png", "file:///tmp/icon.png",
            "https://example.test/icon.png#part")) {
            assertNull(MiniFaviconPolicy.manifestIcon(page, target, "image/png"))
            assertNull(MiniFaviconPolicy.redirect(URI("https://example.test/favicon.ico"), target))
        }
        assertNull(MiniFaviconPolicy.redirect(URI("https://example.test/favicon.ico"), "//other.test/icon.png"))
        assertFalse(MiniFaviconPolicy.allowsContentType("text/html; charset=utf-8"))
        assertTrue(MiniFaviconPolicy.allowsContentType("image/vnd.microsoft.icon; ignored=value"))
        assertTrue(MiniFaviconPolicy.allowsContentType("application/octet-stream"))
    }

    @Test
    fun htmlHeadDiscoversStandardIconTokensAndResolvesRelativeToTheFirstBase() {
        val document = URI("https://example.test/news/article.html")
        val markup = """
            <!doctype html><HTML><head>
            <!-- <link rel="icon" href="comment.png"> -->
            <script>const d = '<link rel="icon" href="script.png"></head>';</script>
            <title>An example &lt;link rel="icon" href="title.png"&gt;</title>
            <template><template></template><link rel="icon" href="inert.png"></template>
            <link rel="alternate stylesheet" href="stylesheet.png">
            <LINK HREF='ico&#110;.png?auth=fixture#fragment' REL='shortcut ICON'>
            <base href="../assets/">
            <base href="/ignored/">
            <link type="image/svg+xml" rel="icon" href="unsupported.svg">
            <link href=small.ico rel=icon type='image/x-icon'>
            </HEAD><body><link rel="icon" href="body.png"></body></HTML>
        """.trimIndent()

        val head = parseMiniFaviconHead(document, markup)

        assertTrue(head.complete)
        assertEquals(listOf(URI("https://example.test/assets/icon.png"), URI("https://example.test/assets/small.ico")), head.icons)
    }

    @Test
    fun declaredIconsCannotEscapeTheDocumentOriginThroughAnHrefOrBase() {
        val document = URI("https://example.test:8443/sub/article.html")
        val markup = """
            <meta charset="utf-8"><base href="//another.test/">
            <link rel="icon" href="relative.png">
            <link rel="icon" href="https://example.test/default-port.png">
            <link rel="icon" href="https://user@example.test:8443/credentials.png">
            <link rel="icon" href="file:///local.png">
            <link rel="icon" href="https://example.test:8443/preserved.png">
            <main><link rel="icon" href="https://example.test:8443/body.png">
        """.trimIndent()

        assertEquals(listOf(URI("https://example.test:8443/preserved.png")), parseMiniFaviconHead(document, markup).icons)
        val implicitHead = parseMiniFaviconHead(document, "<base href=''><link rel=icon href=relative.png>")
        assertEquals(listOf(URI("https://example.test:8443/sub/relative.png")), implicitHead.icons)
        assertFalse(implicitHead.complete)
    }

    @Test
    fun passiveDocumentAndIconRequestsDoNotCarryQueryOrFragmentData() {
        val address = "https://EXAMPLE.test:443/sub/page%20one?secret=fixture#section"
        val document = URI("https://example.test/sub/page%20one")
        assertEquals(document, MiniFaviconPolicy.documentForHead(address))
        assertNull(MiniFaviconPolicy.documentForHead("https://owner:password@example.test/article"))
        assertEquals(URI("https://example.test/article"),
            MiniFaviconPolicy.redirect(document, "/article?token=fixture#section", includeQuery = false))
        assertNull(MiniFaviconPolicy.redirect(document, "https://other.test/article?token=fixture", includeQuery = false))
        assertTrue(MiniFaviconPolicy.allowsDocumentType("Text/HTML; charset=UTF-8"))
        assertFalse(MiniFaviconPolicy.allowsDocumentType("image/svg+xml"))
    }

    @Test
    fun cacheBoundsEntriesAndExpiresMissesBeforeImages() {
        var now = 1_000L
        val cache = MiniFaviconCache<URI, String>(2) { now }
        val first = URI("https://one.test/favicon.ico")
        val second = URI("https://two.test/favicon.ico")
        val third = URI("https://three.test/favicon.ico")
        cache.put(first, "icon")
        cache.put(second, "evict")
        assertEquals("icon", cache.get(first)?.value)
        cache.put(third, null)
        assertNull(cache.get(second))
        assertNotNull(cache.get(third))
        assertNull(cache.get(third)?.value)

        now += 60_000
        assertNull(cache.get(third))
        assertEquals("icon", cache.get(first)?.value)
        now += 540_000
        assertNull(cache.get(first))
    }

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
