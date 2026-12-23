// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniPersonalTabs
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.TabSessionView

class MiniBrowserControllerTest {
    @Test fun systemWindowPausesWatchAndPreservesTheExactTabWithoutAnAsideEvent() {
        for (mode in listOf(MiniState.FLOAT, MiniState.DOCK_BOTTOM, MiniState.DOCK_SIDE)) {
            val fixture = Fixture(wide = mode == MiniState.DOCK_SIDE)
            val controller = fixture.controller
            val tab = fixture.tab("article")
            controller.openTab(tab, mode)
            controller.setPageVisible(true)
            val watch = controller.attachWatch { FakeWatch(FakeClock(), it) }
            assertTrue(controller.resumeWatchFromOwner())
            val events = mutableListOf<MiniBrowserSnapshot>()
            controller.observe { events += it }.use {
                controller.enterSystemWindow()
                controller.setAppVisible(false)
                assertFalse(controller.snapshot.visible)
                assertFalse(controller.snapshot.foreground)
                assertFalse(controller.snapshot.pageVisible)
                assertFalse(controller.resumeWatchFromOwner())
                assertFalse(watch.active)
                assertSame(tab.session, fixture.miniView.session)
                controller.setAppVisible(true)
                assertTrue(controller.snapshot.visible)
                assertFalse(watch.active)
                assertTrue(events.all { it.state == mode && !it.closed && it.selectedTabId == tab.id })
                controller.perform(MiniAction.CLOSE)
                assertTrue(events.last().closed)
                assertEquals(tab.id, events.last().selectedTabId)
                assertSame(tab.session, fixture.miniView.session)
            }
        }
    }

    @Test fun everyWindowModeCanBeShownMinimisedRestoredAndTransferredInBothDirections() {
        for (mode in listOf(MiniState.FLOAT, MiniState.DOCK_BOTTOM, MiniState.DOCK_SIDE)) {
            val fixture = Fixture(wide = mode == MiniState.DOCK_SIDE)
            val controller = fixture.controller
            val tab = fixture.tab("personal")
            assertNull(controller.snapshot.selectedTabId)
            assertFalse(controller.snapshot.visible)

            controller.openTab(tab, mode)
            assertEquals(mode, controller.snapshot.state)
            assertSame(tab.session, fixture.miniView.session)
            assertNull(tab.fullView.session)
            assertTrue(controller.hasWindowBadge(tab.id))

            controller.show(MiniState.BUBBLE)
            assertEquals(MiniState.BUBBLE, controller.snapshot.state)
            assertEquals(56f, fixture.bounds.width, DELTA)
            assertSame(tab.session, fixture.miniView.session)
            controller.perform(MiniAction.RESTORE)
            assertEquals(mode, controller.snapshot.state)

            assertSame(tab, controller.show(MiniState.FULL))
            assertEquals(MiniState.FULL, controller.snapshot.state)
            assertEquals(tab.id, controller.snapshot.selectedTabId)
            assertFalse(controller.snapshot.visible)
            assertFalse(controller.hasWindowBadge(tab.id))
            assertNull(fixture.miniView.session)
            assertSame(tab.session, tab.fullView.session)

            controller.openTab(tab, MiniState.BUBBLE)
            assertEquals(MiniState.BUBBLE, controller.snapshot.state)
            assertSame(tab.session, fixture.miniView.session)
            assertSame(tab, controller.perform(MiniAction.FULL_SCREEN))
            controller.openTab(tab, mode)
            assertEquals(mode, controller.snapshot.state)
            assertSame(tab.session, fixture.miniView.session)
        }
    }

    @Test fun expandDockAndViewportChangesSelectTheAppropriateDock() {
        val fixture = Fixture()
        val controller = fixture.controller
        val tab = fixture.tab("tab")
        controller.openTab(tab, MiniState.FLOAT)
        controller.perform(MiniAction.EXPAND)
        assertEquals(MiniState.DOCK_BOTTOM, controller.snapshot.state)
        controller.perform(MiniAction.DOCK)
        assertEquals(MiniState.FLOAT, controller.snapshot.state)
        controller.perform(MiniAction.DOCK)
        assertEquals(MiniState.DOCK_BOTTOM, controller.snapshot.state)
        controller.setViewport(900f, 600f, wide = true)
        assertEquals(MiniState.DOCK_SIDE, controller.snapshot.state)
        controller.setViewport(400f, 800f, wide = false)
        assertEquals(MiniState.DOCK_BOTTOM, controller.snapshot.state)
        controller.setViewport(900f, 600f, wide = true)
        assertSame(tab, controller.perform(MiniAction.EXPAND))
        assertEquals(MiniState.FULL, controller.snapshot.state)
    }

    @Test fun fullReturnsAllSessionsAndReopeningBorrowsOnlyTheChosenTab() {
        val fixture = Fixture()
        val controller = fixture.controller
        val first = fixture.tab("first")
        val expanded = fixture.tab("expanded")
        val newest = fixture.tab("newest")
        val opened = listOf(first, expanded, newest)
        opened.forEach { controller.openTab(it, MiniState.FLOAT) }
        assertTrue(controller.selectTab(expanded.id))

        assertSame(expanded, controller.perform(MiniAction.FULL_SCREEN))
        assertEquals(MiniState.FULL, controller.snapshot.state)
        assertEquals(expanded.id, controller.snapshot.selectedTabId)
        assertEquals(listOf(first, newest), controller.miniTabs)
        assertTrue(controller.hasWindowBadge(first.id))
        assertTrue(controller.hasWindowBadge(newest.id))
        assertFalse(controller.hasWindowBadge(expanded.id))
        assertNull(controller.selectedTab)
        assertNull(fixture.miniView.session)
        opened.forEach { assertSame(it.session, it.fullView.session) }
        assertFalse(controller.selectTab(first.id))
        assertSame(first.session, first.fullView.session)

        controller.show(MiniState.BUBBLE)
        assertSame(newest, controller.selectedTab)
        assertSame(newest.session, fixture.miniView.session)
        controller.perform(MiniAction.RESTORE)
        assertEquals(MiniState.FLOAT, controller.snapshot.state)
        assertTrue(controller.selectTab(first.id))
        assertSame(first.session, fixture.miniView.session)
        assertSame(newest.session, newest.fullView.session)

        controller.openTab(expanded, MiniState.FLOAT)
        assertSame(expanded.session, fixture.miniView.session)
        assertSame(expanded, controller.show(MiniState.FULL))
        assertNull(fixture.miniView.session)
        opened.forEach { assertSame(it.session, it.fullView.session) }

        assertEquals(MiniTabOpenResult.Opened(first, null), controller.openTab(first, MiniState.DOCK_BOTTOM))
        assertEquals(MiniState.DOCK_BOTTOM, controller.snapshot.state)
        assertEquals(listOf(first, newest), controller.miniTabs)
        assertSame(first, controller.selectedTab)
        assertSame(first.session, fixture.miniView.session)
        assertNull(first.fullView.session)
        assertSame(newest.session, newest.fullView.session)
        assertSame(expanded.session, expanded.fullView.session)
    }

    @Test fun ordinaryTabOwnerCanTakeBackAnActiveOrParkedMember() {
        val fixture = Fixture()
        val controller = fixture.controller
        val parked = fixture.tab("parked")
        val fallback = fixture.tab("fallback")
        val active = fixture.tab("active")
        listOf(parked, fallback, active).forEach { controller.openTab(it, MiniState.FLOAT) }

        assertSame(parked, controller.returnTabToFull(parked.id))
        assertSame(parked.session, parked.fullView.session)
        assertSame(active.session, fixture.miniView.session)
        assertFalse(controller.selectTab(parked.id))

        assertSame(active, controller.returnTabToFull(active.id))
        assertSame(active.session, active.fullView.session)
        assertSame(fallback.session, fixture.miniView.session)
        assertEquals(MiniState.FLOAT, controller.snapshot.state)
        assertFalse(controller.hasWindowBadge(active.id))

        assertSame(fallback, controller.returnTabToFull(fallback.id))
        assertSame(fallback.session, fallback.fullView.session)
        assertNull(fixture.miniView.session)
        assertFalse(controller.snapshot.visible)
        assertTrue(controller.snapshot.closed)
    }

    @Test fun phoneDockPreviewsSnapsAndRestoresAfterWorkspaceKeyboard() {
        val fixture = Fixture()
        val controller = fixture.controller
        controller.openTab(fixture.tab("tab"))
        val initial = controller.snapshot.layout
        assertEquals(MiniState.DOCK_BOTTOM, controller.snapshot.state)
        assertEquals(400f, fixture.bounds.height, DELTA)
        assertEquals(400f, initial.workspaceBounds.height, DELTA)

        controller.previewDock(0.42f)
        assertEquals(336f, fixture.bounds.height, DELTA)
        controller.cancelDockPreview()
        assertEquals(initial, controller.snapshot.layout)

        for ((requested, expected) in listOf(0.36f to 0.35f, 0.49f to 0.50f, 0.61f to 0.65f)) {
            controller.previewDock(requested)
            assertEquals(requested, checkNotNull(controller.snapshot.layout.dockFraction), DELTA)
            controller.snapDock(requested)
            assertEquals(expected, checkNotNull(controller.snapshot.layout.dockFraction), DELTA)
            assertEquals(800 * expected, fixture.bounds.height, DELTA)
        }

        val beforeIme = controller.snapshot.layout
        controller.setWorkspaceKeyboardVisible(true)
        assertTrue(controller.snapshot.layout.dockCollapsed)
        assertEquals(48f, fixture.bounds.height, DELTA)
        assertEquals(752f, controller.snapshot.layout.workspaceBounds.height, DELTA)
        assertNull(controller.snapshot.layout.pageLayoutWidth)
        assertFalse(controller.onShortcut(MiniShortcut.SWAP_FOCUS))
        controller.setWorkspaceKeyboardVisible(false)
        assertEquals(beforeIme, controller.snapshot.layout)
    }

    @Test fun wideDockUsesFortyPercentAndOmniboxKeepsTheWorkspaceFrame() {
        val fixture = Fixture(wide = true)
        val controller = fixture.controller
        controller.openTab(fixture.tab("tab"))
        val initial = controller.snapshot.layout
        assertEquals(MiniState.DOCK_SIDE, controller.snapshot.state)
        assertEquals(0.40f, checkNotNull(initial.dockFraction), DELTA)
        assertEquals(360f, fixture.bounds.width, DELTA)
        assertEquals(540f, initial.workspaceBounds.width, DELTA)

        controller.setOmniboxFocused(true)
        assertTrue(controller.snapshot.layout.omniboxOverWorkspace)
        assertFalse(controller.snapshot.layout.dockCollapsed)
        assertTrue(fixture.bounds.width > checkNotNull(initial.bounds).width)
        assertEquals(initial.workspaceBounds, controller.snapshot.layout.workspaceBounds)
        controller.setViewport(900f, 420f, wide = true)
        assertEquals(initial.workspaceBounds, controller.snapshot.layout.workspaceBounds)
        assertEquals(420f, fixture.bounds.height, DELTA)
        controller.setViewport(900f, 600f, wide = true)
        controller.setOmniboxFocused(false)
        assertEquals(initial, controller.snapshot.layout)

        controller.setWorkspaceKeyboardVisible(true)
        assertEquals(900f, fixture.bounds.width, DELTA)
        assertEquals(48f, fixture.bounds.height, DELTA)
        controller.setWorkspaceKeyboardVisible(false)
        assertEquals(initial, controller.snapshot.layout)
        controller.snapDock(0.57f)
        assertEquals(450f, fixture.bounds.width, DELTA)
    }

    @Test fun floatFitsTheViewportAndUsesQuickSizesAndNarrowLayout() {
        val fixture = Fixture()
        val controller = fixture.controller
        controller.openTab(fixture.tab("tab"), MiniState.FLOAT)
        assertEquals(16f, fixture.bounds.left, DELTA)
        assertEquals(368f, fixture.bounds.width, DELTA)
        assertEquals(368f, fixture.bounds.height, DELTA)
        assertEquals(1f, controller.snapshot.layout.pageScale, DELTA)

        controller.resizeBy(-900f, -900f)
        assertEquals(280f, fixture.bounds.width, DELTA)
        assertEquals(220f, fixture.bounds.height, DELTA)
        assertEquals(360f, checkNotNull(controller.snapshot.layout.pageLayoutWidth), DELTA)
        assertEquals(280f / 360f, controller.snapshot.layout.pageScale, DELTA)

        controller.perform(MiniAction.MAKE_BIGGER)
        assertEquals(328f, fixture.bounds.width, DELTA)
        controller.perform(MiniAction.MAKE_SMALLER)
        assertEquals(280f, fixture.bounds.width, DELTA)

        controller.perform(MiniAction.SIZE_MEDIUM)
        val medium = fixture.bounds
        controller.perform(MiniAction.SIZE_LARGE)
        val large = fixture.bounds
        controller.perform(MiniAction.SIZE_SMALL)
        assertTrue(large.height > medium.height)
        assertTrue(medium.height > fixture.bounds.height)

        controller.setViewport(240f, 180f, wide = false)
        assertEquals(MiniBounds(0f, 0f, 240f, 180f), fixture.bounds)
    }

    @Test fun dragSnapFlingCancelAndClosePreserveSessionAndRetainBubble() {
        val fixture = Fixture(wide = true)
        val controller = fixture.controller
        val tab = fixture.tab("tab")
        controller.openTab(tab, MiniState.FLOAT)
        controller.perform(MiniAction.SIZE_SMALL)
        controller.perform(MiniAction.MOVE_TOP)
        controller.perform(MiniAction.MOVE_RIGHT)
        val corner = fixture.bounds
        assertEquals(16f, corner.top, DELTA)
        assertEquals(884f, corner.right, DELTA)

        controller.beginDrag()
        controller.dragBy(-500f, 400f)
        assertTrue(fixture.bounds != corner)
        controller.cancelDrag()
        assertEquals(corner, fixture.bounds)

        controller.beginDrag()
        controller.dragBy(-600f, 390f)
        controller.endDrag()
        assertEquals(16f, fixture.bounds.left, DELTA)
        assertEquals(584f, fixture.bounds.bottom, DELTA)

        controller.beginDrag()
        controller.endDrag(velocityX = -1200f)
        assertEquals(MiniState.BUBBLE, controller.snapshot.state)
        assertEquals(8f, fixture.bounds.left, DELTA)
        controller.beginDrag()
        controller.dragBy(900f, -600f)
        controller.endDrag()
        assertEquals(892f, fixture.bounds.right, DELTA)

        controller.beginDrag()
        controller.endDrag(closeTarget = true)
        assertEquals(MiniState.BUBBLE, controller.snapshot.state)
        assertTrue(controller.snapshot.closed)
        assertFalse(controller.snapshot.visible)
        assertSame(tab.session, fixture.miniView.session)

        assertTrue(controller.onShortcut(MiniShortcut.TOGGLE))
        assertTrue(controller.snapshot.visible)
        assertEquals(MiniState.BUBBLE, controller.snapshot.state)
        controller.perform(MiniAction.RESTORE)
        assertEquals(MiniState.FLOAT, controller.snapshot.state)
        assertSame(tab.session, fixture.miniView.session)
    }

    @Test fun focusShortcutsAndObscuringProduceHostLayoutRequests() {
        val fixture = Fixture()
        val controller = fixture.controller
        val observed = mutableListOf<MiniBrowserSnapshot>()
        val subscription = controller.observe { observed.add(it) }
        controller.openTab(fixture.tab("tab"), MiniState.FLOAT)
        assertEquals(MiniFocus.WORKSPACE, controller.snapshot.focus)
        assertTrue(controller.onShortcut(MiniShortcut.SWAP_FOCUS))
        assertEquals(MiniFocus.BROWSER, controller.snapshot.focus)
        assertTrue(controller.onShortcut(MiniShortcut.SWAP_FOCUS))
        assertEquals(MiniFocus.WORKSPACE, controller.snapshot.focus)

        controller.beginDrag()
        controller.setObscured(true)
        assertTrue(controller.snapshot.obscured)
        assertFalse(controller.snapshot.visible)
        assertFalse(controller.snapshot.dragging)
        controller.endDrag(closeTarget = true)
        assertFalse(controller.snapshot.closed)
        assertFalse(controller.onShortcut(MiniShortcut.ESCAPE))
        controller.setObscured(false)
        assertEquals(MiniState.FLOAT, controller.snapshot.state)
        assertTrue(controller.snapshot.visible)

        assertTrue(controller.onShortcut(MiniShortcut.ESCAPE))
        assertEquals(MiniState.BUBBLE, controller.snapshot.state)
        assertFalse(controller.onShortcut(MiniShortcut.ESCAPE))
        assertEquals(controller.snapshot, observed.last())
        subscription.close()
        controller.perform(MiniAction.RESTORE)
        assertEquals(MiniState.BUBBLE, observed.last().state)
    }

    @Test fun refusesPrivateDriveAndAiBeforeChangingMembershipOrPublishing() {
        val fixture = Fixture()
        val controller = fixture.controller
        val personal = fixture.tab("personal")
        controller.openTab(personal, MiniState.FLOAT)
        val initial = controller.snapshot
        var events = 0
        controller.observe { events++ }
        for (kind in listOf(TabSessionKind.PRIVATE, TabSessionKind.DRIVE, TabSessionKind.AI, TabSessionKind.OTHER)) {
            val rejected = fixture.tab(kind.name, kind)
            assertEquals(MiniTabOpenResult.Refused(kind), controller.openTab(rejected, MiniState.BUBBLE))
            assertSame(rejected.session, rejected.fullView.session)
            assertFalse(controller.hasWindowBadge(rejected.id))
        }
        val privateLink = fixture.tab("private-link")
        assertEquals(MiniTabOpenResult.Refused(TabSessionKind.PRIVATE),
            controller.openTab(privateLink, origin = TabSessionKind.PRIVATE))
        assertSame(privateLink.session, privateLink.fullView.session)
        assertSame(personal.session, fixture.miniView.session)
        assertEquals(initial, controller.snapshot)
        assertEquals(1, events)

        assertEquals(HandOffToFullDrive("drive-task"), controller.handOffToFullDrive("drive-task"))
        assertEquals(listOf(personal), controller.miniTabs)
    }

    @Test fun teardownReturnsTabsBeforeTheyAreRestoredInANewMiniWindow() {
        val fixture = Fixture()
        val first = fixture.tab("first")
        val second = fixture.tab("second")
        fixture.controller.openTab(first)
        fixture.controller.openTab(second)
        val selected = checkNotNull(fixture.controller.snapshot.selectedTabId)
        val saved = fixture.controller.returnTabsToFull()
        assertSame(first.session, first.fullView.session)
        assertSame(second.session, second.fullView.session)
        assertNull(fixture.miniView.session)
        assertNull(fixture.controller.snapshot.selectedTabId)

        val recreated = Fixture()
        saved.forEach { recreated.controller.openTab(it, MiniState.BUBBLE) }
        assertTrue(recreated.controller.selectTab(selected))
        assertEquals(MiniState.BUBBLE, recreated.controller.snapshot.state)
        assertSame(second.session, recreated.miniView.session)
    }

    @Test fun s9WatchPausesWithinOneSecondOnBubbleLeaveAndLock() {
        val exits: List<(MiniBrowserController<FakeSession>) -> Unit> = listOf(
            { it.perform(MiniAction.MINIMISE) }, { it.setAppVisible(false) }, { it.setPhoneLocked(true) },
        )
        for (exit in exits) {
            val fixture = Fixture()
            val controller = fixture.controller
            val tab = fixture.tab("tab")
            controller.openTab(tab, MiniState.FLOAT)
            controller.setPageVisible(true)
            val clock = FakeClock()
            val watch = controller.attachWatch { FakeWatch(clock, it) }
            assertTrue(controller.resumeWatchFromOwner())
            clock.advance(4_000)

            val leftAt = clock.now
            exit(controller)
            assertEquals(MiniState.BUBBLE, controller.snapshot.state)
            assertEquals(1, watch.pauses.size)
            assertTrue(watch.pauses.single() - leftAt in 0L..1_000L)
            assertFalse(watch.active)
            assertFalse(watch.mayWatch())
            assertFalse(controller.resumeWatchFromOwner())
            assertSame(tab.session, fixture.miniView.session)

            clock.advance(1_000)
            controller.setAppVisible(true)
            controller.setPhoneLocked(false)
            assertTrue(controller.snapshot.visible)
            assertEquals(MiniState.BUBBLE, controller.snapshot.state)
            controller.perform(MiniAction.RESTORE)
            assertEquals(MiniState.FLOAT, controller.snapshot.state)
            assertTrue(controller.snapshot.watchAttached)
            assertFalse(watch.active)
            assertEquals(1, watch.ownerResumes)
            assertFalse(controller.resumeWatchFromOwner())
            controller.setPageVisible(true)
            assertTrue(controller.resumeWatchFromOwner())
        }
    }

    @Test fun watchRequiresVisiblePageAndRestoringPixelsWaitsForOwnerResume() {
        val fixture = Fixture()
        val controller = fixture.controller
        controller.openTab(fixture.tab("tab"))
        val clock = FakeClock()
        val watch = controller.attachWatch { FakeWatch(clock, it) }
        assertEquals(MiniState.DOCK_BOTTOM, controller.snapshot.state)
        assertTrue(controller.snapshot.visible)
        assertFalse(controller.snapshot.pageVisible)
        assertFalse(controller.snapshot.canResumeWatch)
        assertFalse(watch.mayWatch())
        assertFalse(controller.resumeWatchFromOwner())

        controller.setPageVisible(true)
        assertTrue(controller.snapshot.pageVisible)
        assertTrue(controller.snapshot.canResumeWatch)
        assertTrue(controller.resumeWatchFromOwner())

        clock.advance(50)
        controller.setPageVisible(false)
        assertEquals(listOf(clock.now), watch.pauses)
        assertFalse(watch.active)
        assertFalse(watch.mayWatch())
        assertFalse(controller.resumeWatchFromOwner())
        assertTrue(controller.snapshot.visible)
        assertFalse(controller.snapshot.pageVisible)

        controller.setPageVisible(true)
        assertTrue(controller.snapshot.canResumeWatch)
        assertFalse(watch.active)
        assertEquals(1, watch.ownerResumes)
        assertTrue(controller.resumeWatchFromOwner())

        clock.advance(50)
        controller.setViewport(400f, 170f, wide = false)
        assertTrue(controller.snapshot.visible)
        assertFalse(controller.snapshot.pageVisible)
        assertEquals(listOf(50L, clock.now), watch.pauses)
        assertFalse(watch.active)
        assertFalse(controller.resumeWatchFromOwner())
    }

    @Test fun watchStopsForInputObscuringDetachmentAndTabTransfer() {
        val fixture = Fixture()
        val controller = fixture.controller
        val first = fixture.tab("first")
        val second = fixture.tab("second")
        controller.openTab(first)
        controller.setPageVisible(true)
        val watch = controller.attachWatch { FakeWatch(FakeClock(), it) }
        assertTrue(controller.resumeWatchFromOwner())
        controller.onOwnerInput()
        assertFalse(watch.active)

        val blockers: List<Pair<() -> Unit, () -> Unit>> = listOf(
            { controller.setWorkspaceKeyboardVisible(true) } to { controller.setWorkspaceKeyboardVisible(false) },
            { controller.setOmniboxFocused(true) } to { controller.setOmniboxFocused(false) },
            { controller.setObscured(true) } to { controller.setObscured(false) },
            { controller.setViewAttached(false) } to { controller.setViewAttached(true) },
        )
        for ((block, unblock) in blockers) {
            assertTrue(controller.resumeWatchFromOwner())
            block()
            assertFalse(watch.active)
            assertFalse(watch.mayWatch())
            assertFalse(controller.resumeWatchFromOwner())
            unblock()
            controller.setPageVisible(true)
            assertFalse(watch.active)
        }

        assertTrue(controller.resumeWatchFromOwner())
        controller.openTab(second)
        assertTrue(watch.closed)
        assertFalse(watch.mayWatch())
        assertFalse(controller.snapshot.watchAttached)
        assertFalse(controller.snapshot.pageVisible)
        controller.setPageVisible(true)
        val next = controller.attachWatch { FakeWatch(FakeClock(), it) }
        assertTrue(controller.resumeWatchFromOwner())
        assertSame(second, controller.perform(MiniAction.FULL_SCREEN))
        assertTrue(next.closed)
        assertFalse(next.mayWatch())
        assertFalse(controller.resumeWatchFromOwner())
    }

    private class Fixture(wide: Boolean = false) {
        val miniView = TestView()
        val controller = MiniBrowserController(MiniPersonalTabs(miniView) { it.kind })
        val bounds: MiniBounds get() = checkNotNull(controller.snapshot.layout.bounds)

        init {
            if (wide) controller.setViewport(900f, 600f, true)
            else controller.setViewport(400f, 800f, false)
        }

        fun tab(id: String, kind: TabSessionKind = TabSessionKind.PERSONAL): MiniPersonalTab<FakeSession> {
            val session = FakeSession(kind)
            return MiniPersonalTab(id, session, TestView(session))
        }
    }

    private class FakeSession(val kind: TabSessionKind)

    private class TestView(initialSession: FakeSession? = null) : TabSessionView<FakeSession> {
        private var mounted = initialSession
        override val session: FakeSession? get() = mounted

        override fun releaseSession(): FakeSession? = mounted.also { mounted = null }

        override fun setSession(session: FakeSession) {
            check(mounted == null)
            mounted = session
        }
    }

    private class FakeClock {
        var now = 0L
            private set

        fun advance(millis: Long) {
            now += millis
        }
    }

    private class FakeWatch(private val clock: FakeClock, val mayWatch: () -> Boolean) : MiniWatchBinding {
        val pauses = mutableListOf<Long>()
        var ownerResumes = 0
        var active = false
        var closed = false

        override fun resumeFromOwner(): Boolean {
            if (!mayWatch()) return false
            ownerResumes++
            active = true
            return true
        }

        override fun pause() {
            if (active) pauses += clock.now
            active = false
        }

        override fun close() {
            check(!active)
            closed = true
        }
    }

    private companion object {
        const val DELTA = 0.01f
    }
}
