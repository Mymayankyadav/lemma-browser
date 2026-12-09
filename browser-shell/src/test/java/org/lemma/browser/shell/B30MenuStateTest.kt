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
        var failWrites = false
        val model = MenuTabModel(before, true, save = { old, next ->
            if (failWrites) throw IOException("Full disk")
            writes += old to next
        }, now = { 100 }, newId = { if (failWrites) "failed" else "new" })
        val live = model.tabs
        model.openBackground("https://example.test/file", null)
        val after = live.snapshot
        assertEquals(listOf("a", "new", "b"), after.tabs.map { it.id })
        assertEquals("a", after.selected)
        assertTrue(after.revision > before.revision)
        assertEquals(listOf(before to after), writes)
        assertEquals(listOf("a", "b"), before.tabs.map { it.id })
        failWrites = true
        try {
            model.openBackground("https://example.test/again", null)
            fail("A failed write must not publish the next tab state")
        } catch (_: IOException) { assertSame(after, live.snapshot) }
    }

    @Test fun backgroundInsertionIsActiveAndPreservesPinnedTabsGroupsAndUndoHistory() {
        val now = 1_700_000_000_000L
        val group = TabGroup("group", "Study", TabGroupColour.BLUE)
        val closed = ClosedTabs("undo", listOf(ManualTab("closed")), emptyList(), listOf(1), "closed", null)
        val before = TabSnapshot(4, listOf(ManualTab("a", pinned = true), ManualTab("b", pinned = true),
            ManualTab("c", groupId = group.id)), "a", listOf(group), listOf(closed))
        val model = MenuTabModel(before, true, save = { _, _ -> }, now = { now }, newId = { "new" })
        model.openBackground("https://example.test/file", MenuTabGroup.Existing(group.id))
        val after = model.tabs.snapshot
        assertEquals(group.id, after.tabs.single { it.id == "new" }.groupId)
        assertNull(after.tabs.single { it.id == "a" }.groupId)
        assertEquals(listOf("a", "b", "new", "c"), after.tabs.map(ManualTab::id))
        assertEquals(before.selected, after.selected)
        assertEquals(before.groups, after.groups)
        assertEquals(before.recentlyClosed, after.recentlyClosed)
        assertEquals(now, after.tabs.first { it.id == "new" }.lastTouchedAt)
        assertFalse(model.tabs.inactiveTabs(14).any { it.id == "new" })
    }

    @Test fun groupedBackgroundLinkKeepsTheLiveMultiCloseUndoAndCanBeRestoredFromRecent() {
        val group = TabGroup("study", "Study", TabGroupColour.BLUE)
        val before = TabSnapshot(1, listOf(ManualTab("opener"), ManualTab("two"), ManualTab("three")),
            "opener", listOf(group))
        val writes = mutableListOf<TabSnapshot>()
        val model = MenuTabModel(before, true, save = { _, next -> writes += next }, now = { 101 }, newId = { "book" })
        val live = model.tabs
        val undo = checkNotNull(live.closeTabs(listOf("two", "three")))
        // B29 stores the combined Undo token in memory and individual rows in Recently closed.
        assertFalse(live.snapshot.recentlyClosed.any { it.id == undo.id })
        writes.clear()
        assertEquals("book", model.openBackground("https://example.test/book", MenuTabGroup.Existing(group.id)))
        assertEquals(listOf(live.snapshot), writes)
        assertEquals("opener", live.snapshot.selected)
        assertTrue(live.restore(undo))
        live.select("book")
        live.close("book")
        assertTrue(live.restore(live.snapshot.recentlyClosed.first()))
        assertEquals("book", live.snapshot.selected)
        assertEquals(group.id, live.snapshot.tabs.single { it.id == "book" }.groupId)
    }

    @Test fun newGroupAndBackgroundLinkAreCommittedTogetherOrNeitherIsCreated() {
        val before = TabSnapshot(2, listOf(ManualTab("opener")), "opener")
        var full = true
        val writes = mutableListOf<TabSnapshot>()
        val model = MenuTabModel(before, true, save = { old, next ->
            assertSame(before, old)
            if (full) throw IOException("Full disk")
            writes += next
        }, now = { 101 }, newId = { "link" })
        val choice = MenuTabGroup.New("Biology")
        try {
            model.openBackground("https://example.test/book", choice)
            fail("Creating a new group for the link needs a successful save")
        } catch (_: IOException) { assertSame(before, model.tabs.snapshot) }
        full = false
        assertEquals("link", model.openBackground("https://example.test/book", choice))
        val result = model.tabs.snapshot
        assertEquals(listOf(result), writes)
        assertEquals("Biology", result.groups.single().name)
        assertEquals(result.groups.single().id, result.tabs.single { it.id == "link" }.groupId)
        assertEquals("opener", result.selected)
    }

    @Test fun pictureInPictureRequiresBothFullscreenAcknowledgmentsForTheExactTarget() {
        assertTrue(menuCanEnterPictureInPicture("video-b", "video-b", true, true, true))
        assertFalse(menuCanEnterPictureInPicture("video-b", "video-a", true, true, true))
        assertFalse(menuCanEnterPictureInPicture(null, null, true, true, true))
        assertFalse(menuCanEnterPictureInPicture("b", "b", false, true, true))
        assertFalse(menuCanEnterPictureInPicture("b", "b", true, false, true))
        assertFalse(menuCanEnterPictureInPicture("b", "b", true, true, false))
    }

    @Test fun extensionStartupCannotOverwriteANewerOwnerNavigation() {
        val unchanged = MenuInitialNavigation("https://fixture.test/start")
        assertEquals("https://fixture.test/start", unchanged.take())
        assertNull(unchanged.take())
        val navigated = MenuInitialNavigation("https://fixture.test/start")
        navigated.supersede()
        assertNull(navigated.take())
        val queued = MenuInitialNavigation("https://fixture.test/start")
        queued.queue("https://fixture.test/first")
        queued.queue("https://fixture.test/latest")
        queued.observedNavigation()
        assertEquals("https://fixture.test/latest", queued.take())
        assertNull(queued.take())
        val external = MenuInitialNavigation("https://fixture.test/start")
        external.observedNavigation()
        assertNull(external.take())
        assertNull(MenuInitialNavigation(null).take())
    }

    @Test fun controlStateSurvivesANewContextClaimForTheSameElementOnly() {
        val first = MenuContext(MenuTarget.MEDIA, false, url = "https://fixture.test/", mediaUrl = "https://fixture.test/video",
            targetToken = "press-one", mediaElementId = "element-one")
        assertTrue(menuSameMediaElement(first, first.copy(targetToken = "press-two")))
        assertFalse(menuSameMediaElement(first, first.copy(mediaElementId = "element-two")))
        assertFalse(menuSameMediaElement(first, first.copy(url = "https://other.test/")))
        assertFalse(menuSameMediaElement(first.copy(mediaElementId = null), first.copy(mediaElementId = null)))
    }

    @Test fun repeatedPressWaitsForItsOwnClaimWhileRepliesCannotRearmThePreviousGesture() {
        val claims = MenuGestureClaims<String>()
        claims.observe("frame", "copy-press")
        assertTrue(claims.canOpen("frame", "copy-press"))
        claims.consume("frame", "copy-press")
        // Inspect/command replies and media events may update this target, but cannot open another sheet.
        assertTrue(claims.acceptsUpdate("frame", "copy-press"))
        claims.observe("frame", "copy-press")
        assertFalse(claims.canOpen("frame", "copy-press"))
        assertFalse(claims.canOpen("frame", "loop-press"))
        // The new actor proof arrives after the next native context callback starts waiting.
        claims.observe("frame", "loop-press")
        assertFalse(claims.acceptsUpdate("frame", "copy-press"))
        assertTrue(claims.canOpen("frame", "loop-press"))
        claims.consume("frame", "loop-press")
        assertFalse(claims.canOpen("frame", "loop-press"))
        claims.observe("other-frame", "other-press")
        assertTrue(claims.canOpen("other-frame", "other-press"))
        claims.forget("frame")
        assertFalse(claims.acceptsUpdate("frame", "loop-press"))
        claims.clear()
        assertFalse(claims.canOpen("other-frame", "other-press"))
    }

    @Test fun protectedBytesAreRejectedBeforeAnyTemporaryFileIsOpened() {
        val mp4 = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(700)
        for (type in listOf("video/mp4", "text/plain", "image/png", "application/octet-stream")) {
            var opened = 0
            val buffer = MenuDownloadBuffer("https://fixture.test/opaque", type, false) {
                opened++
                java.io.ByteArrayOutputStream()
            }
            try {
                buffer.write(mp4.copyOfRange(0, 20))
                assertEquals(0, opened)
                buffer.write(mp4.copyOfRange(20, mp4.size))
                fail("The encrypted container must never reach a file")
            } catch (_: IOException) {
                assertEquals(0, opened)
                assertFalse(buffer.finish())
            } finally { buffer.close() }
        }
        val payload = "small authenticated text fixture".toByteArray()
        val sink = java.io.ByteArrayOutputStream()
        var opened = 0
        MenuDownloadBuffer("https://fixture.test/file", "text/plain", false) { opened++; sink }.use { buffer ->
            payload.forEach { buffer.write(byteArrayOf(it)) }
            assertEquals(0, opened)
            assertTrue(buffer.finish())
            assertEquals(1, opened)
            assertArrayEquals(payload, sink.toByteArray())
        }
    }

    @Test fun imageDownloadsAcceptSvgAndAvifWithoutAcceptingVideoContainers() {
        val url = "https://fixture.test/image"
        assertTrue(menuDownloadAllowed(url, "image/svg+xml", "<?xml version=\"1.0\"?><svg xmlns=\"http://www.w3.org/2000/svg\"><rect/></svg>".toByteArray(), true))
        val avif = byteArrayOf(0, 0, 0, 24) + "ftypavif".toByteArray()
        assertTrue(menuDownloadAllowed(url, "image/avif", avif, true))
        assertFalse(menuDownloadAllowed(url, "video/mp4", avif, true))
        assertFalse(menuDownloadAllowed(url, "image/avif", byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray(), true))
        assertFalse(menuDownloadAllowed(url, "text/plain", "\uFEFF#EXTM3U\nsegment.ts".toByteArray(), false))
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

    @Test fun navigationAttachmentsRejectMediaAndReplayOrdinaryBytesWithoutDiskStaging() {
        val protected = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(1000)
        var closed = false
        val input = object : java.io.ByteArrayInputStream(protected) {
            override fun close() { closed = true; super.close() }
        }
        assertThrows("A menu-opened media attachment must be rejected", IOException::class.java) {
            menuCheckedDownloadBody("https://fixture.test/attachment", "application/octet-stream", input).close()
        }
        assertTrue(closed)
        assertEquals(protected.size - 512, input.available())
        // A leading ISO BMFF free box can move the type box beyond the inspected prefix.
        val padded = byteArrayOf(0, 0, 2, 8) + "free".toByteArray() + ByteArray(512) + protected
        assertThrows("An opaque menu attachment must be rejected", IOException::class.java) {
            menuCheckedDownloadBody("https://fixture.test/attachment", "application/octet-stream", padded.inputStream()).close()
        }
        assertThrows("An HLS playlist must not reach the download prompt", IOException::class.java) {
            val playlist = "#EXTM3U\nsegment.ts\n".byteInputStream()
            menuCheckedDownloadBody("https://fixture.test/attachment", "text/plain", playlist).close()
        }
        // Preserve the existing B9 ordinary octet-stream text download, including every prefix byte.
        val text = "Synthetic fixture file\n".repeat(40).toByteArray()
        menuCheckedDownloadBody("https://fixture.test/attachment", "application/octet-stream", text.inputStream()).use {
            assertArrayEquals(text, it.readBytes())
        }
    }

    @Test fun checkedGzipAttachmentReplaysItsBytesIntact() {
        val export = ByteArray(4096).also { java.util.Random(30).nextBytes(it) }
        val output = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(output).use { it.write(export) }
        val attachment = output.toByteArray()
        for (mime in listOf("application/gzip", "application/octet-stream")) {
            menuCheckedDownloadBody("https://fixture.test/export.gz", mime, attachment.inputStream()).use {
                assertArrayEquals(attachment, it.readBytes())
            }
        }
        assertFalse(menuDownloadAllowed("https://fixture.test/image", "image/png", attachment, true))
    }

    @Test fun quickResourceWaitsForDialogFocusAndCancelsOnNavigationOrExpiry() {
        var accepted = 0
        var cancelled = 0
        val handoff = MenuFocusHandoff(1000, { accepted++ }, { cancelled++ })
        assertFalse(handoff.advance(true, false, 10))
        assertEquals(0, accepted)
        assertTrue(handoff.advance(true, true, 20))
        assertTrue(handoff.advance(true, true, 30))
        assertEquals(1, accepted)
        assertEquals(0, cancelled)
        val stale = MenuFocusHandoff(1000, { accepted++ }, { cancelled++ })
        assertTrue(stale.advance(false, true, 10))
        assertTrue(stale.advance(true, true, 20))
        val late = MenuFocusHandoff(1000, { accepted++ }, { cancelled++ })
        assertTrue(late.advance(true, false, 1000))
        assertTrue(late.advance(true, true, 1001))
        assertEquals(1, accepted)
        assertEquals(2, cancelled)
    }
}
