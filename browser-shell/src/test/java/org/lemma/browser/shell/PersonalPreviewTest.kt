// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PersonalPreviewTest {
    private var reads = 0
    private var copies = 0
    private var existing: ByteArray? = byteArrayOf(1, 2, 3)

    private fun preview(line: Boolean = true, personal: Boolean = true, active: Boolean = true,
        visible: Boolean = true, capturable: Boolean = true, unlocked: Boolean = true): ByteArray? =
        PersonalPreview(line, personal, active, visible, capturable, unlocked).copy(
            { reads++; existing }, { copies++; it.clone() },
        )

    @Test fun privateForegroundOrInactivePageCannotEvenReadTheFrame() {
        assertNull(preview(personal = false))
        assertNull(preview(active = false))
        assertNull(preview(visible = false))
        assertEquals(0, reads)
    }

    @Test fun appLockCaptureDenialAndDefaultLookAllFailClosed() {
        assertNull(preview(unlocked = false))
        assertNull(preview(capturable = false))
        assertNull(preview(line = false))
        assertEquals(0, reads)
        assertEquals(0, copies)
    }

    @Test fun onlyASeparateCopyIsReturnedAndClosingLosesTheFrame() {
        val result = checkNotNull(preview())
        assertNotSame(existing, result)
        assertArrayEquals(existing, result)
        result[0] = 8
        assertEquals(1, existing!![0].toInt())
        existing = null
        assertNull(preview())
        assertEquals(1, copies)
    }

    @Test fun thereIsNoLongLivedImageSinkOrAssistantCapability() {
        assertTrue(PersonalPreview::class.java.declaredFields.all { it.type == Boolean::class.javaPrimitiveType })
        val exposed = org.lemma.browser.approvals.look.LineHost::class.java.methods.map { it.name }
        assertFalse("personalPreview" in exposed)
        assertFalse("getCanShowPersonalPreview" in exposed)
    }

    private val source = File("tabs/src/main/java/org/lemma/browser/shell/B29TabView.kt").readText()

    @Test fun previewEndpointHasNoDiskLogSyncOrAgentSink() {
        val endpoint = source.substringAfter("fun personalPreview(id: String): Bitmap? {").substringBefore("\n    }")
        assertTrue("reads the existing page-list bitmap", "page.preview" in endpoint)
        assertTrue("a separate copy", "image.copy(" in endpoint)
        for (sink in listOf("File(", "write", "compress(", "Log.", "println(", "sync", "assistant", "agent.",
            "send(", "upload", "cacheDir", "save(", "SharedPreferences", "capturePixels(")) {
            assertFalse("preview endpoint must stay local and memory-only: $sink", endpoint.contains(sink, ignoreCase = true))
        }
        val main = File(".").walkTopDown().onEnter { it.name !in setOf("test", "androidTest", "build") }
            .filter { it.isFile && it.extension in setOf("kt", "java") && "personalPreview(" in it.readText() }
            .map { it.name }.toSet()
        assertEquals("no in-browser consumer", setOf("B29TabView.kt"), main)
    }

    @Test fun activeOwnerCaptureGuardAndBothClosingPathsAreRequired() {
        val endpoint = source.substringAfter("fun personalPreview(id: String): Bitmap? {").substringBefore("\n    }")
        listOf("canShowPersonalPreview?.invoke() == true", "page.tabId == id", "tabs.snapshot.selected == id",
            "activePages[id] === page", "TabProfileKind.PERSONAL", "activity.hasWindowFocus()",
            "canRenderThumbnails()", "FLAG_SECURE", "isDeviceLocked", "!privateLocked").forEach {
            assertTrue("preview permission must include $it", it in endpoint)
        }
        val retained = source.substringAfter("fun setRetainedForUndo(retained: Boolean)").substringBefore("\n        }")
        assertTrue("a closed tab loses its preview even when undo is available", "invalidatePreview()" in retained)
        val released = source.substringAfter("fun release() {").substringBefore("\n        }")
        assertTrue("permanent release erases the preview", "invalidatePreview()" in released)
    }
}
