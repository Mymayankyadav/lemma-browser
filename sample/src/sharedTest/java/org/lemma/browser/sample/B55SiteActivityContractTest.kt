// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import java.lang.reflect.Modifier
import junit.framework.TestCase
import org.lemma.browser.shell.activity.*
import org.lemma.browser.shell.activity.SiteActivitySignal.*

/** Synthetic UI-thread events and elapsed realtime only. The signal sink cannot see page data. */
open class B55SiteActivityContractTest : TestCase() {
    private class Window(
        val sites: List<SelectedSite> = listOf(SelectedSite(1, "a.test"), SelectedSite(2, "b.test")),
        idle: Long = 60_000L,
    ) : SiteActivityHost {
        var now = 0L
        var enabled = true
        var runtime = true
        var revision: Long? = 8L
        var callbacks = 0
        val events = mutableListOf<SiteActivitySignal>()
        val grant = SiteActivityGrant(8, sites, idle)
        val tracker = checkNotNull(attach(SiteTabSource.MANUAL_PERSONAL))
        val visits get() = events.filterIsInstance<Visit>().map { it.alias }
        val intervals get() = events.filterIsInstance<Active>()
        val total get() = intervals.sumOf { it.endMillis - it.startMillis }

        fun attach(source: SiteTabSource) = SiteActivityTracker.attach(source, grant, this) { now }
        override fun habitGoalsEnabled(): Boolean { callbacks++; return enabled }
        override fun runtimeAvailable(): Boolean { callbacks++; return runtime }
        override fun grantedRevision(): Long? { callbacks++; return revision }
        override fun onSignal(signal: SiteActivitySignal) { callbacks++; events += signal }

        fun focus(tab: String = "tab", visible: Boolean = true, focused: Boolean = true, unlocked: Boolean = true) =
            tracker.focus(tab, visible, focused, unlocked)

        fun load(address: String, tab: String = "tab", request: SiteNavigation = SiteNavigation.USER,
                 success: Boolean = true) {
            tracker.request(tab, request)
            tracker.pageStart(tab, address)
            tracker.location(tab, address)
            tracker.pageStop(tab, success)
        }

        fun tick(time: Long) {
            now = time
            tracker.heartbeat()
        }
    }

    fun testEveryExcludedSourceStopsBeforeAnyHostOrClockCallback() = with(Window()) {
        callbacks = 0
        for (source in SiteTabSource.entries.filterNot { it == SiteTabSource.MANUAL_PERSONAL }) {
            assertNull(SiteActivityTracker.attach(source, grant, this) { error("Excluded clock") })
        }
        assertEquals(0, callbacks)
        assertTrue(events.isEmpty())
    }

    fun testFeatureRuntimeAndGrantEachRequired() = with(Window()) {
        val source = SiteTabSource.MANUAL_PERSONAL
        val off = object : SiteActivityHost {
            override fun onSignal(signal: SiteActivitySignal) = error("Off emitted")
        }
        assertNull(SiteActivityTracker.attach(source, grant, off) { 0 })
        enabled = false
        assertNull(attach(source))
        enabled = true
        runtime = false
        assertNull(attach(source))
        runtime = true
        revision = null
        assertNull(attach(source))
        revision = 9
        assertNull(attach(source))
    }

    fun testAcceptanceVectorForReloadFragmentInsideAndReturn() = with(Window()) {
        focus()
        load("https://a.test/first")
        load("https://a.test/first", request = SiteNavigation.RELOAD)
        tracker.location("tab", "https://a.test/first#selection")
        load("https://a.test/inside")
        load("https://b.test/")
        load("https://a.test/again")
        assertEquals(listOf(1L, 2L, 1L), visits)
    }

    fun testOnlyTheLastSuccessfulCommittedTopLevelLocationCounts() = with(Window()) {
        focus()
        tracker.request("tab", SiteNavigation.USER)
        tracker.pageStart("tab", "https://a.test/")
        tracker.location("tab", "https://a.test/redirect")
        tracker.request("tab", SiteNavigation.REDIRECT)
        tracker.pageStart("tab", "https://b.test/another")
        tracker.location("tab", "https://b.test/final")
        assertTrue(events.isEmpty())
        tracker.pageStop("tab", true)
        tracker.pageStop("tab", true)
        load("https://a.test/failure", success = false)
        tracker.request("tab", SiteNavigation.USER)
        tracker.pageStart("tab", "https://a.test/uncommitted")
        tracker.pageStop("tab", true)
        assertEquals(listOf(2L), visits)
    }

    fun testRestorationBackgroundAutomationAndInternalMessagesHaveNoVisits() = with(Window()) {
        focus()
        tracker.pageStart("tab", "https://a.test/restored")
        tracker.location("tab", "https://a.test/restored")
        tracker.pageStop("tab", true)
        load("https://a.test/", tab = "background")
        load("https://a.test/", request = SiteNavigation.AUTOMATIC)
        load("https://b.test/", request = SiteNavigation.RELOAD)
        listOf("about:blank", "file:///a.test", "data:text/plain,https://a.test", "blob:https://a.test/resource",
            "moz-extension://a.test", "https://new-tab.lemma.invalid/").forEach { load(it) }
        tick(100)
        assertTrue(events.isEmpty())
    }

    fun testExactAndBoundaryMatchingWithInternationalNamesAndSpecificOverride() = with(Window(listOf(
        SelectedSite(5, "A.TEST."), SelectedSite(6, "bücher.test", includeSubdomains = true),
        SelectedSite(7, "private.xn--bcher-kva.test"),
    ))) {
        focus()
        for (host in listOf("x.a.test", "nota.test", "a.test.evil", "evilxn--bcher-kva.test")) load("https://$host/")
        assertTrue(events.isEmpty())
        load("https://A.test.:8443/path")
        load("https://store.xn--bcher-kva.test/")
        load("https://bücher.test/another")
        load("https://private.xn--bcher-kva.test/")
        assertEquals(listOf(5L, 6L, 7L), visits)
    }

    fun testRejectAmbiguousAndMalformedSelectionsOrAuthorities() = with(Window()) {
        for (bad in listOf("", "https://a.test", ".a.test", "a..test", "a.test..", "a.test/path",
            "*.a.test", "user@a.test", "a.test:8443", "a.test#item", "a.test?query", "00.0.0.1")) {
            check(runCatching { SelectedSite(11, bad) }.isFailure)
        }
        check(runCatching { SiteActivityGrant(1, listOf(SelectedSite(1, "a.test"), SelectedSite(2, "A.TEST."))) }.isFailure)
        check(runCatching { SiteActivityGrant(1, listOf(SelectedSite(1, "a.test"), SelectedSite(1, "b.test"))) }.isFailure)
        focus()
        for (bad in listOf("https://user:pw@a.test", "https://a.test@else.test", "https://a.test:99999/",
            "https://a.test\\@b.test/", "https://a%2etest/", "https://a.test:bad/")) load(bad)
        assertTrue(events.isEmpty())
    }

    fun testRapidSwitchesAndClosingLeaveNoOverlapOrExtraVisits() = with(Window()) {
        focus()
        load("https://a.test/")
        now = 7
        focus("second")
        load("https://a.test/", "second")
        now = 12
        focus()
        now = 15
        tracker.closeTab("tab")
        tick(59)
        assertEquals(listOf(1L, 1L), visits)
        assertEquals(listOf(Active(1, 0, 7), Active(1, 7, 12), Active(1, 12, 15)), intervals)
        assertEquals(15L, total)
    }

    fun testTwoWindowsOnlyCountWhileAttended() {
        val one = Window()
        val two = Window()
        one.focus()
        two.focus(focused = false)
        one.load("https://a.test/")
        two.load("https://b.test/")
        one.now = 100
        one.focus(focused = false)
        two.now = 100
        two.focus()
        two.load("https://b.test/")
        one.tick(150)
        two.now = 150
        two.focus(visible = false)
        assertEquals(listOf(Active(1, 0, 100)), one.intervals)
        assertEquals(listOf(Active(2, 100, 150)), two.intervals)
        assertEquals(listOf(2L), two.visits)
    }

    fun testIdleDeadlineAndNewInputDoNotCreditIdleTime() = with(Window(idle = 1_000)) {
        focus()
        load("https://a.test/")
        tick(600)
        tick(1_250)
        tick(1_900)
        tracker.interacted("tab")
        tick(2_100)
        assertEquals(listOf(Active(1, 0, 600), Active(1, 600, 1_000), Active(1, 1_900, 2_100)), intervals)
    }

    fun testLockBlurAndCloseEndTheHalfOpenIntervalImmediately() = with(Window()) {
        focus()
        load("https://a.test/")
        now = 100
        focus(unlocked = false)
        now = 350
        focus()
        now = 400
        focus(focused = false)
        now = 500
        focus()
        now = 550
        tracker.close()
        tick(1_000)
        assertEquals(listOf(Active(1, 0, 100), Active(1, 350, 400), Active(1, 500, 550)), intervals)
        assertTrue(tracker.retired)
    }

    fun testLostHeartbeatAndCrashCapAtTrustedCheckpoint() = with(Window()) {
        focus()
        load("https://a.test/")
        tick(5_000)
        tick(26_000)
        tick(27_000)
        tracker.interacted("tab")
        tick(28_000)
        now = 29_000
        tracker.closeTab("tab", crashed = true)
        tick(30_000)
        assertEquals(listOf(Gap(1, 5_000, 26_000), Gap(1, 28_000, 29_000)), events.filterIsInstance<Gap>())
        assertEquals(6_000L, total)
    }

    fun testRevocationDropsPendingCommitAndCannotReviveOldGrant() = with(Window()) {
        focus()
        tracker.request("tab", SiteNavigation.USER)
        tracker.pageStart("tab", "https://a.test/")
        tracker.location("tab", "https://a.test/")
        revision = null
        tracker.pageStop("tab", true)
        revision = 8
        val count = callbacks
        load("https://a.test/")
        tick(5)
        assertEquals(count, callbacks)
        check(tracker.retired && events.isEmpty())
    }

    fun testBackwardClockOrAccountRotationFailsClosed() {
        for (rotate in listOf(true, false)) with(Window()) {
            focus()
            load("https://a.test/")
            tick(30)
            if (rotate) revision = 42
            tick(if (rotate) 40 else 20)
            assertTrue(tracker.retired)
            assertEquals(30L, total)
        }
    }

    fun testOnlyExplicitlySelectedMeasuresAreEmitted() = with(Window(listOf(
        SelectedSite(11, "a.test", activeTime = false), SelectedSite(12, "b.test", visits = false),
    ))) {
        focus()
        load("https://a.test/")
        tick(100)
        load("https://b.test/")
        tick(300)
        assertEquals(listOf(Visit(11, 0), Active(12, 100, 300)), events)
    }

    fun testPayloadsHaveOnlyPrimitiveAliasAndTimingFields() = with(Window()) {
        focus("NEVER-TAB")
        load("https://a.test/NEVER-PATH?q=NEVER-QUERY#NEVER-TITLE", "NEVER-TAB")
        tick(50)
        tick(20_000)
        assertEquals(3, events.size)
        for (event in events) {
            val fields = event.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
            check(fields.all { it.type == Long::class.javaPrimitiveType && it.name in
                setOf("alias", "atMillis", "startMillis", "endMillis") })
            check(listOf("a.test", "NEVER", "page content").none { it in event.toString() })
        }
    }

    fun testSwitchWhileLoadingRetiresEvenReturningToSameTab() = with(Window()) {
        focus()
        tracker.request("tab", SiteNavigation.USER)
        tracker.pageStart("tab", "https://a.test/")
        focus("other")
        focus()
        tracker.location("tab", "https://a.test/")
        tracker.pageStop("tab", true)
        tick(100)
        assertTrue(events.isEmpty())
    }

    fun testReservedPersonalTabAddressesRemainExcludedUnderAWideSelection() = with(Window(listOf(
        SelectedSite(5, "lemma.invalid", includeSubdomains = true),
    ))) {
        focus()
        load("https://new-tab.lemma.invalid/")
        load("https://blank-tab.lemma.invalid/")
        tick(5_000)
        assertTrue(events.isEmpty())
    }

    fun testOverlappingWindowSlicesMatchTheTwentyOneMinuteAcceptanceVector() {
        fun attended(from: Long, until: Long): List<Active> = with(Window()) {
            now = from
            focus()
            load("https://a.test/")
            while (now < until) {
                tick(minOf(now + 5_000, until))
                if ((now - from) % 50_000L == 0L) tracker.interacted("tab")
            }
            tracker.close()
            intervals
        }
        // A45 consumes independent monotonic slices and unions overlaps before storing totals.
        val slices = attended(0, 900_000) + attended(420_000, 1_260_000)
        var covered = 0L
        var through = 0L
        for (slice in slices.sortedBy { it.startMillis }) {
            covered += maxOf(0L, slice.endMillis - maxOf(through, slice.startMillis))
            through = maxOf(through, slice.endMillis)
        }
        assertEquals(1_260_000L, covered)
    }

    fun testOldStopCannotPublishAVisitForAReplacementNavigation() = with(Window()) {
        focus()
        tracker.request("tab", SiteNavigation.USER)
        tracker.pageStart("tab", "https://a.test/")
        tracker.location("tab", "https://a.test/")
        tracker.request("tab", SiteNavigation.USER)
        tracker.pageStop("tab", true)
        tracker.pageStart("tab", "https://b.test/")
        tracker.location("tab", "https://b.test/")
        tracker.pageStop("tab", true)
        assertEquals(listOf(2L), visits)
    }
}
