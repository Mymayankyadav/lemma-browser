// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import junit.framework.TestCase
import org.lemma.browser.core.resources.*
import org.lemma.browser.shell.resources.ResourceSwitcherRow
import org.lemma.browser.shell.resources.ResourceTabSwitcher
import org.lemma.browser.shell.resources.WebResourceTabs
import org.lemma.browser.testing.FakeLocalResourceViewer

/** Shared executable contract, run by the sample JVM suite and the focused device fixture. */
open class B54LocalResourceContractTest : TestCase() {
    private var sequence = 0
    private fun registry(enabled: () -> Boolean = { true }, capable: () -> Boolean = { true }) =
        LocalResourceTabs(enabled, capable) { "test-${++sequence}" }

    private fun viewer(type: LocalResourceType = LocalResourceType.PDF, operations: Set<LocalOperation> = type.operations) =
        FakeLocalResourceViewer(LocalViewerDescription(type, type.mimeTypes.first(), operations,
            if (type == LocalResourceType.PDF || type == LocalResourceType.TEXT) 3 else null,
            if (type == LocalResourceType.VIDEO) 20_000 else null))

    private fun open(tabs: LocalResourceTabs, viewer: FakeLocalResourceViewer): LocalResourceHandle =
        (tabs.open(viewer.description.verifiedMimeType, viewer) as LocalResourceOpen.Opened).handle.also {
            assertTrue(tabs.select(it))
        }

    private fun binding(tabs: LocalResourceTabs, handle: LocalResourceHandle) = checkNotNull(tabs.bindSelected(handle))
    private fun result(value: CompletableFuture<LocalResourceResult>) = value.get(1, TimeUnit.SECONDS)
    private fun unavailable(reason: LocalResourceFailure, value: CompletableFuture<LocalResourceResult>) =
        assertEquals(LocalResourceResult.Unavailable(reason), result(value))

    private fun ready(tabs: LocalResourceTabs, handle: LocalResourceHandle, viewer: FakeLocalResourceViewer, revision: Long = 7) {
        val output = tabs.read(binding(tabs, handle), LocalResourceRequest.Ready)
        viewer.complete(LocalViewerReply.Ready(revision))
        assertTrue(result(output) is LocalResourceResult.Value)
        assertEquals(LocalResourceState.READY, tabs.availability(handle.tabRef)?.state)
    }

    fun testFeatureOffAndMissingNativeCapabilityNeverOpenViewer() {
        val view = viewer()
        assertEquals(LocalResourceOpen.Refused(LocalResourceFailure.UNAVAILABLE), LocalResourceTabs().open("application/pdf", view))
        assertEquals(LocalResourceOpen.Refused(LocalResourceFailure.UNAVAILABLE), registry(capable = { false }).open("application/pdf", view))
        assertTrue(view.operations.isEmpty())
        assertEquals(0, view.closeCount)
    }

    fun testVerifiedMimeMustMatchPickerAndType() {
        val tabs = registry()
        val pdf = viewer()
        assertEquals(LocalResourceOpen.Refused(LocalResourceFailure.MIME_MISMATCH), tabs.open("text/html", pdf))
        val spoof = FakeLocalResourceViewer(pdf.description.copy(verifiedMimeType = "text/html"))
        assertEquals(LocalResourceOpen.Refused(LocalResourceFailure.UNSUPPORTED_TYPE), tabs.open("text/html", spoof))
        assertTrue(tabs.snapshots().isEmpty())
        assertTrue(pdf.operations.isEmpty())
    }

    fun testEachTypeAdvertisesOnlySupportedOperations() {
        for (type in LocalResourceType.entries) {
            val tabs = registry()
            val view = viewer(type)
            val handle = open(tabs, view)
            assertEquals(type.operations, tabs.availability(handle.tabRef)?.operations)
            assertEquals(ResourceTabKind.LOCAL_RESOURCE, tabs.availability(handle.tabRef)?.kind)
            if (LocalOperation.SEEK !in type.operations)
                unavailable(LocalResourceFailure.UNSUPPORTED_OPERATION, tabs.read(binding(tabs, handle), LocalResourceRequest.Seek(1)))
            if (LocalOperation.PAGE !in type.operations)
                unavailable(LocalResourceFailure.UNSUPPORTED_OPERATION, tabs.read(binding(tabs, handle), LocalResourceRequest.Page(0)))
            if (LocalOperation.FRAME !in type.operations)
                unavailable(LocalResourceFailure.UNSUPPORTED_OPERATION, tabs.read(binding(tabs, handle), LocalResourceRequest.Frame))
            assertTrue(view.operations.isEmpty())
            tabs.close()
            assertEquals(1, view.closeCount)
        }
    }

    fun testViewerCannotAddOperationsOutsideItsType() {
        val tabs = registry()
        val view = viewer(LocalResourceType.TEXT, LocalResourceType.TEXT.operations + LocalOperation.FRAME)
        assertEquals(LocalResourceOpen.Refused(LocalResourceFailure.UNSUPPORTED_TYPE), tabs.open("text/plain", view))
    }

    fun testPdfPageThenReadyThenOpaqueFrame() {
        val tabs = registry()
        val view = viewer()
        val handle = open(tabs, view)
        val lease = binding(tabs, handle)
        unavailable(LocalResourceFailure.NOT_READY, tabs.read(lease, LocalResourceRequest.Frame))
        val page = tabs.read(lease, LocalResourceRequest.Page(2))
        view.complete(LocalViewerReply.Page(2, 3, 7))
        assertTrue(result(page) is LocalResourceResult.Value)
        assertEquals(LocalResourceState.OPENING, tabs.availability(handle.tabRef)?.state)
        ready(tabs, handle, view)
        val nativeFrame = object : LocalFrame {}
        val frame = tabs.read(lease, LocalResourceRequest.Frame)
        view.complete(LocalViewerReply.Frame(nativeFrame, null, 7))
        val decoded = (result(frame) as LocalResourceResult.Value).reply as LocalViewerReply.Frame
        assertSame(nativeFrame, decoded.frame)
        assertEquals("LocalResourceHandle", handle.toString())
        assertEquals("LocalResourceBinding", lease.toString())
    }

    fun testSeekRecordsActualPositionAndNeedsFreshReadiness() {
        val tabs = registry()
        val view = viewer(LocalResourceType.VIDEO)
        val handle = open(tabs, view)
        ready(tabs, handle, view)
        val lease = binding(tabs, handle)
        val seek = tabs.read(lease, LocalResourceRequest.Seek(4_000))
        view.complete(LocalViewerReply.Position(4_000, 3_980, 7))
        assertEquals(3_980L, ((result(seek) as LocalResourceResult.Value).reply as LocalViewerReply.Position).actualMillis)
        unavailable(LocalResourceFailure.NOT_READY, tabs.read(lease, LocalResourceRequest.Frame))
        ready(tabs, handle, view)
    }

    fun testInvalidIndicesAndPositionsDoNotReachTheViewer() {
        val tabs = registry()
        val pdf = viewer()
        val p = open(tabs, pdf)
        for (index in listOf(-1, 3, Int.MAX_VALUE))
            unavailable(LocalResourceFailure.INVALID_REQUEST, tabs.read(binding(tabs, p), LocalResourceRequest.Page(index)))
        val video = viewer(LocalResourceType.VIDEO)
        val v = open(tabs, video)
        for (position in listOf(-1L, 20_001L, Long.MAX_VALUE))
            unavailable(LocalResourceFailure.INVALID_REQUEST, tabs.read(binding(tabs, v), LocalResourceRequest.Seek(position)))
        assertTrue(pdf.operations.isEmpty())
        assertTrue(video.operations.isEmpty())
    }

    fun testOneInFlightOperationAndNoDuplicateCompletion() {
        val tabs = registry()
        val view = viewer()
        val handle = open(tabs, view)
        val lease = binding(tabs, handle)
        val first = tabs.read(lease, LocalResourceRequest.Ready)
        unavailable(LocalResourceFailure.BUSY, tabs.read(lease, LocalResourceRequest.Ready))
        assertEquals(1, view.operations.size)
        assertTrue(view.complete(LocalViewerReply.Ready(1)))
        assertFalse(view.complete(LocalViewerReply.Ready(2)))
        assertEquals(1L, ((result(first) as LocalResourceResult.Value).reply).sourceRevision)
    }

    fun testSwitchAndBackgroundCancelBeforeLateReplies() {
        val tabs = registry()
        val first = viewer()
        val one = open(tabs, first)
        val lease = binding(tabs, one)
        val old = tabs.read(lease, LocalResourceRequest.Ready)
        val two = open(tabs, viewer(LocalResourceType.TEXT))
        unavailable(LocalResourceFailure.STALE_BINDING, old)
        assertEquals(listOf(first.operations.single().id), first.cancelled)
        first.complete(LocalViewerReply.Ready(99))
        assertEquals(LocalResourceState.PAUSED, tabs.availability(one.tabRef)?.state)
        assertNull(tabs.bindSelected(one))
        assertTrue(tabs.select(one))
        unavailable(LocalResourceFailure.STALE_BINDING, tabs.read(lease, LocalResourceRequest.Ready))
        val resumed = tabs.read(binding(tabs, one), LocalResourceRequest.Ready)
        tabs.setForeground(false)
        unavailable(LocalResourceFailure.STALE_BINDING, resumed)
        assertNull(tabs.bindSelected(one))
        assertNull(tabs.bindSelected(two))
        first.complete(LocalViewerReply.Ready(100))
        tabs.setForeground(true)
        assertEquals(LocalResourceState.OPENING, tabs.availability(one.tabRef)?.state)
        ready(tabs, one, first)
    }

    fun testCloseRevokeAndReplaceInvalidateEveryOldOperation() {
        for (action in listOf("close", "revoke", "replace")) {
            val tabs = registry()
            val view = viewer()
            val handle = open(tabs, view)
            val lease = binding(tabs, handle)
            val output = tabs.read(lease, LocalResourceRequest.Ready)
            val reason = when (action) {
                "close" -> { assertTrue(tabs.close(handle)); LocalResourceFailure.CLOSED }
                "revoke" -> { assertTrue(tabs.revoke(handle)); LocalResourceFailure.REVOKED }
                else -> {
                    val next = tabs.replace(handle, "text/plain", viewer(LocalResourceType.TEXT)) as LocalResourceOpen.Opened
                    assertEquals(handle.tabRef, next.handle.tabRef)
                    assertNotSame(handle, next.handle)
                    assertFalse(handle.resourceId == next.handle.resourceId)
                    LocalResourceFailure.STALE_BINDING
                }
            }
            unavailable(reason, output)
            assertEquals(1, view.closeCount)
            assertEquals(listOf(view.operations.single().id), view.cancelled)
            view.complete(LocalViewerReply.Ready(123))
            unavailable(LocalResourceFailure.STALE_BINDING, tabs.read(lease, LocalResourceRequest.Ready))
        }
    }

    fun testForeignNativeHostCannotRedeemHandleOrBinding() {
        val first = registry()
        val view = viewer()
        val handle = open(first, view)
        val lease = binding(first, handle)
        val second = registry()
        assertFalse(second.select(handle))
        assertNull(second.bindSelected(handle))
        unavailable(LocalResourceFailure.STALE_BINDING, second.read(lease, LocalResourceRequest.Ready))
        assertTrue(view.operations.isEmpty())
    }

    fun testWebSelectionCannotDereferenceThePriorLocalBinding() {
        val tabs = registry()
        val web = FakeWebTabs()
        val switcher = ResourceTabSwitcher(tabs, web)
        val view = viewer()
        val handle = (switcher.openLocal("application/pdf", view) as LocalResourceOpen.Opened).handle
        val lease = checkNotNull(switcher.bindSelected())
        val pending = tabs.read(lease, LocalResourceRequest.Ready)
        assertTrue(switcher.select("web-2"))
        unavailable(LocalResourceFailure.STALE_BINDING, pending)
        assertNull(switcher.bindSelected())
        unavailable(LocalResourceFailure.STALE_BINDING, tabs.read(lease, LocalResourceRequest.Ready))
        assertFalse(switcher.select(handle.resourceId))
        assertFalse(switcher.select("content://" + handle.resourceId))
        assertEquals(listOf("web-2"), web.selected)
        assertTrue(switcher.rows().any { it is ResourceSwitcherRow.Local && it.resource.state == LocalResourceState.PAUSED })
        assertEquals(1, switcher.rows().count { it.selected })
    }

    fun testBackStaysWithSelectedResourceAndThenReturnsToWeb() {
        val tabs = registry()
        val web = FakeWebTabs()
        val switcher = ResourceTabSwitcher(tabs, web)
        val view = viewer()
        switcher.openLocal("application/pdf", view)
        view.canGoBack = true
        assertTrue(switcher.back())
        assertEquals(1, view.backCount)
        assertEquals(0, web.backCount)
        view.canGoBack = false
        assertTrue(switcher.back())
        assertEquals(1, view.closeCount)
        assertTrue(switcher.back())
        assertEquals(1, web.backCount)
        assertTrue(switcher.rows().all { it.kind == ResourceTabKind.WEB })
    }

    fun testRevokedAndViewerErrorRemainVisibleUntilClosed() {
        val tabs = registry()
        val switcher = ResourceTabSwitcher(tabs, FakeWebTabs())
        val view = viewer()
        val handle = (switcher.openLocal("application/pdf", view) as LocalResourceOpen.Opened).handle
        val output = tabs.read(checkNotNull(switcher.bindSelected()), LocalResourceRequest.Ready)
        view.fail()
        unavailable(LocalResourceFailure.VIEWER_FAILED, output)
        assertEquals(LocalResourceState.ERROR, tabs.availability(handle.tabRef)?.state)
        assertNull(switcher.bindSelected())
        assertTrue(switcher.revokeLocal(handle.tabRef))
        assertEquals(LocalResourceState.REVOKED, (switcher.rows().last() as ResourceSwitcherRow.Local).resource.state)
        assertTrue(switcher.back())
        assertFalse(switcher.close(handle.tabRef))
        assertEquals(1, view.closeCount)
    }

    fun testResumingKeepsSelectedErrorAndRevokedRowsUnavailable() {
        for (state in listOf(LocalResourceState.ERROR, LocalResourceState.REVOKED)) {
            val tabs = registry()
            val switcher = ResourceTabSwitcher(tabs, FakeWebTabs())
            val view = viewer()
            val handle = (switcher.openLocal("application/pdf", view) as LocalResourceOpen.Opened).handle
            if (state == LocalResourceState.ERROR) {
                val output = tabs.read(checkNotNull(switcher.bindSelected()), LocalResourceRequest.Ready)
                view.fail()
                unavailable(LocalResourceFailure.VIEWER_FAILED, output)
            } else {
                assertTrue(switcher.revokeLocal(handle.tabRef))
            }
            for (foreground in listOf(false, true)) {
                switcher.setForeground(foreground)
                val row = (switcher.rows().last() as ResourceSwitcherRow.Local).resource
                assertEquals(handle.tabRef, row.tabRef)
                assertTrue(row.selected)
                assertEquals(state, row.state)
                assertNull(switcher.bindSelected())
            }
            assertTrue(switcher.back())
            assertNull(tabs.availability(handle.tabRef))
            assertEquals(1, view.closeCount)
        }
    }

    fun testWrongReplyAndChangedFrameRevisionBecomeErrors() {
        val tabs = registry()
        val view = viewer()
        val handle = open(tabs, view)
        val page = tabs.read(binding(tabs, handle), LocalResourceRequest.Page(1))
        view.complete(LocalViewerReply.Page(2, 3, 7))
        unavailable(LocalResourceFailure.INVALID_REPLY, page)
        val replacement = viewer()
        val next = (tabs.replace(handle, "application/pdf", replacement) as LocalResourceOpen.Opened).handle
        ready(tabs, next, replacement)
        val frame = tabs.read(binding(tabs, next), LocalResourceRequest.Frame)
        replacement.complete(LocalViewerReply.Frame(object : LocalFrame {}, null, 8))
        unavailable(LocalResourceFailure.INVALID_REPLY, frame)
    }

    fun testStopAndFlagDisableFenceLateResponsesAndCloseOnce() {
        var enabled = true
        val tabs = registry(enabled = { enabled })
        val view = viewer()
        view.failCancel = true
        view.failClose = true
        val handle = open(tabs, view)
        val output = tabs.read(binding(tabs, handle), LocalResourceRequest.Ready)
        enabled = false
        view.complete(LocalViewerReply.Ready(1))
        unavailable(LocalResourceFailure.STALE_BINDING, output)
        tabs.close()
        tabs.close()
        assertEquals(1, view.closeCount)
        assertNull(tabs.bindSelected(handle))
        assertTrue(tabs.snapshots().isEmpty())
    }

    fun testCancellationCallbackCannotReadDuringLifecycleTransition() {
        val tabs = registry()
        val view = viewer()
        val handle = open(tabs, view)
        val lease = binding(tabs, handle)
        val pending = tabs.read(lease, LocalResourceRequest.Ready)
        var callbackRan = false
        val callback = pending.thenAccept {
            callbackRan = true
            assertNull(tabs.bindSelected(handle))
            unavailable(LocalResourceFailure.STALE_BINDING, tabs.read(lease, LocalResourceRequest.Ready))
        }
        tabs.selectWeb()
        callback.get(1, TimeUnit.SECONDS)
        assertTrue(callbackRan)
        assertEquals(1, view.operations.size)
        assertEquals(1, view.cancelled.size)
    }

    fun testSupportedOperationsAreFrozenAtNativeAdmission() {
        val tabs = registry()
        val mutable = LocalResourceType.PDF.operations.toMutableSet()
        val view = viewer(operations = mutable)
        val handle = open(tabs, view)
        mutable.clear()
        assertEquals(LocalResourceType.PDF.operations, tabs.availability(handle.tabRef)?.operations)
        try {
            (tabs.availability(handle.tabRef)!!.operations as MutableSet).add(LocalOperation.SEEK)
            fail("Advertised operations must be immutable")
        } catch (_: UnsupportedOperationException) {
            // A caller cannot widen the decoder's admitted capabilities.
        }
        unavailable(LocalResourceFailure.UNSUPPORTED_OPERATION,
            tabs.read(binding(tabs, handle), LocalResourceRequest.Seek(0)))
    }

    fun testCapacityRecoversWhenATabCloses() {
        val tabs = registry()
        val handles = (1..LocalResourceTabs.MAX_LOCAL_TABS).map { open(tabs, viewer()) }
        assertEquals(LocalResourceOpen.Refused(LocalResourceFailure.CAPACITY), tabs.open("application/pdf", viewer()))
        assertTrue(tabs.close(handles.first()))
        assertTrue(tabs.open("application/pdf", viewer()) is LocalResourceOpen.Opened)
    }

    private class FakeWebTabs : WebResourceTabs {
        private val refs = mutableListOf("web-1", "web-2")
        private var current = "web-1"
        val selected = mutableListOf<String>()
        var backCount = 0
        override fun tabRefs(): List<String> = refs.toList()
        override fun selectedTabRef(): String = current
        override fun select(tabRef: String): Boolean {
            if (tabRef !in refs) return false
            selected += tabRef
            current = tabRef
            return true
        }
        override fun close(tabRef: String): Boolean = refs.remove(tabRef)
        override fun back(): Boolean { backCount++; return true }
    }
}
