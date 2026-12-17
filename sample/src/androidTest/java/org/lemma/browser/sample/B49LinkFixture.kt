// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.R
import org.lemma.browser.shell.profiles.PersonalHandoff
import org.lemma.browser.shell.profiles.TabTransferOrigin
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind

/** Real cross-process menu overrides and the production one-use Binder protocol. */
@Suppress("DEPRECATION")
class B49LinkFixture : GuardedBrowserFixtureTest() {
    fun testQueuedSourceVoteHonoursDeathSignalBeforeUiPublication() {
        B49SwitchReceiptFixture.verify(instrumentation)
    }

    fun testPersonalRoomRecoversRemovalBeforeVote() {
        B49SwitchRecoveryFixture.verify(instrumentation.targetContext, false, false)
    }

    fun testPersonalRoomRecoversQueuedReceiptAndClearsOnlyAfterCleanup() {
        B49SwitchRecoveryFixture.verify(instrumentation.targetContext, true, false)
        B49SwitchRecoveryFixture.verify(instrumentation.targetContext, true, true)
    }

    fun testFailedRestoreDoesNotPruneOriginalPersonalIdentities() {
        PersonalTabsFixture.withFreshB49Tabs(instrumentation, this::getActivity) { activity, _, _ ->
            instrumentation.runOnMainSync { B49SwitchRecoveryFixture.verifyFailedRestoreKeepsIdentities(activity.tray) }
        }
    }

    fun testPendingSwitchMetadataKeepsLatestPeerTitle() {
        PersonalTabsFixture.withFreshB49Tabs(instrumentation, this::getActivity) { activity, _, _ ->
            instrumentation.runOnMainSync { B49SwitchRecoveryFixture.verifyDeferredMetadataEventOrder(activity.tray) }
        }
    }

    fun testLinkOverridesUseTheBadgedDestination() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            B49ProfilesFixture.RootPage().use { page ->
                var host = activity
                var task = -1
                test.runOnMainSync { task = host.taskId }
                check(task >= 0) { "The Personal host must own a live task" }
                val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
                fun followPersonalWindow() {
                    // Android can reclaim the stopped Personal host while Private is in front.
                    if (!host.isDestroyed) return
                    val resumed = monitor.lastActivity as? MainActivity ?: return
                    if (resumed.isDestroyed || resumed.isFinishing || resumed.taskId != task) return
                    host = resumed
                    setActivity(resumed) // withFreshTabs must destroy the live host before resetting Room.
                }
                fun hasPersonalFocus(): Boolean {
                    followPersonalWindow()
                    return !host.isDestroyed && !host.isFinishing && host.taskId == task && host.hasWindowFocus()
                }
                val cleanup = AutoCloseable {
                    AutoCloseable { test.removeMonitor(monitor) }.use {
                        test.runOnMainSync {
                            try {
                                PrivateTabsActivity.stop(context)
                            } finally {
                                followPersonalWindow()
                            }
                        }
                    }
                }
                cleanup.use {
                    test.runOnMainSync { assertTrue(activity.tray.openPersonalAddress(page.address + "/seed")) }
                    B49DeviceControls.visible(test, "B49 seeded")
                    B49DeviceControls.longPress(test, "Read this root")
                    B49DeviceControls.visible(test, "Open in new tab, Personal")
                    B49DeviceControls.visible(test, "Open in new tab in group, Personal")
                    B49DeviceControls.click(test, "Open in private tab, Private")
                    B49DeviceControls.visible(test, "Private, switch to Personal")
                    B49DeviceControls.visible(test, "B49 cookie=no storage=no")
                    B49DeviceControls.longPress(test, "Read this root")
                    B49DeviceControls.visible(test, "Open in new tab, Private")
                    B49DeviceControls.visible(test, "Open in new tab in group, Private")
                    B49DeviceControls.click(test, "Open in Personal tab, Personal")
                    B49DeviceControls.visible(test, "Personal, switch to Private")
                    B49DeviceControls.visible(test, "B49 cookie=yes storage=yes")
                    PersonalTabsFixture.awaitWindow(activity, ::hasPersonalFocus, "select the Personal handoff")
                }
            }
        }
    }

    fun testNativeHandoffsCarryChildLineageAndIncrementedSwitchVersion() {
        val opener = TabProfile("tab-17", TabProfileKind.PERSONAL, 7, null, null, "personal")
        val child = TabTransferOrigin.child(opener)
        val switched = TabTransferOrigin.switch(opener)
        val capabilityType = Class.forName("org.lemma.browser.shell.profiles.PersonalHandoff\$UrlCapability")
        val constructor = capabilityType.getDeclaredConstructor(String::class.java, Function1::class.java)
            .apply { isAccessible = true }
        val originField = capabilityType.getDeclaredField("origin").apply { isAccessible = true }
        fun nativeRequest(origin: TabTransferOrigin): PersonalHandoff.ReceivedPersonalOpen {
            val endpoint = constructor.newInstance("https://example.invalid/fixture", null) as IBinder
            originField.set(endpoint, origin)
            val intent = Intent(PersonalHandoff.ACTION).putExtras(Bundle().apply {
                putBinder("org.lemma.browser.personalHandoff", endpoint)
            })
            return checkNotNull(PersonalHandoff.receiveRequest(intent)).also {
                assertNull("Native Binder is one-use", PersonalHandoff.receiveRequest(intent))
            }
        }
        val link = checkNotNull(nativeRequest(child).origin)
        assertEquals("tab-17", link.ref)
        assertEquals(7, link.version)
        assertEquals(false, link.switching)
        val replacement = checkNotNull(nativeRequest(switched).origin)
        assertEquals("tab-17", replacement.ref)
        assertEquals(8, replacement.version)
        assertEquals(true, replacement.switching)

        // The other destination uses the same native record format and one-use Binder.
        val privateTransfer = Class.forName("org.lemma.browser.shell.PrivateTabTransfer")
        val privateConstructor = privateTransfer.getDeclaredConstructor(
            List::class.java, Function1::class.java, TabTransferOrigin::class.java,
        ).apply { isAccessible = true }
        val companion = privateTransfer.getDeclaredField("Companion").get(null)
        val read = companion.javaClass.getDeclaredMethod("receiveWithOrigin", IBinder::class.java)
            .apply { isAccessible = true }
        for (origin in listOf(child, switched)) {
            val urls = listOf("https://example.invalid/fixture")
            val endpoint = privateConstructor.newInstance(urls, null, origin) as IBinder
            val pair = read.invoke(companion, endpoint) as Pair<*, *>
            assertEquals(urls, pair.first)
            assertEquals(origin, pair.second)
            val replay = read.invoke(companion, endpoint) as Pair<*, *>
            assertEquals(emptyList<String>(), replay.first)
            assertNull("A consumed request must also retire its origin", replay.second)
        }
    }

    fun testPersonalHandoffBinderRefusesReplayAndExpiredRead() {
        // Exercise the real Binder without adding a production API for test construction.
        val type = Class.forName("org.lemma.browser.shell.profiles.PersonalHandoff\$UrlCapability")
        val constructor = type.getDeclaredConstructor(String::class.java, Function1::class.java).apply { isAccessible = true }
        val url = "https://example.invalid/fixture"
        fun intent(): Intent {
            val endpoint = constructor.newInstance(url, null) as IBinder
            return Intent(PersonalHandoff.ACTION).putExtras(Bundle().apply {
                putBinder("org.lemma.browser.personalHandoff", endpoint)
            })
        }
        val live = intent()
        assertEquals(url, PersonalHandoff.receive(live))
        assertNull(PersonalHandoff.receive(live))
        val expired = intent()
        SystemClock.sleep(10_001)
        assertNull(PersonalHandoff.receive(expired))
    }

    fun testPersonalSwitchNeedsSourceVoteAndSinglePublicationReceipt() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, _, _ ->
            val tray = activity.tray
            val type = Class.forName("org.lemma.browser.shell.profiles.PersonalHandoff\$UrlCapability")
            val constructor = type.getDeclaredConstructor(String::class.java, Function1::class.java)
                .apply { isAccessible = true }
            val origin = TabTransferOrigin.switch(TabProfile("tab-6214", TabProfileKind.PRIVATE, 3,
                "tab-8", 1, "private-disposable"))
            val field = tray.javaClass.getDeclaredField("tabProfiles").apply { isAccessible = true }
            fun live() = (field.get(tray) as Map<*, *>).values.map { it as TabProfile }.toSet()
            var decision: Boolean? = null
            var receipts = 0
            var published: Boolean? = null
            fun claim(accept: Boolean): PersonalHandoff.ReceivedPersonalOpen {
                val hold: (Any?) -> ((Boolean) -> Unit)? = { admission ->
                    decision = admission != null
                    if (admission == null || !accept) null else { result -> receipts++; published = result }
                }
                val endpoint = constructor.newInstance("about:blank", hold) as IBinder
                type.getDeclaredField("origin").apply { isAccessible = true }.set(endpoint, origin)
                val intent = Intent(PersonalHandoff.ACTION).putExtras(Bundle().apply {
                    putBinder("org.lemma.browser.personalHandoff", endpoint)
                })
                val request = checkNotNull(PersonalHandoff.receiveRequest(intent))
                assertNull(PersonalHandoff.receiveRequest(intent))
                return request
            }
            lateinit var before: Set<TabProfile>
            test.runOnMainSync {
                before = live()
                assertTrue(before.isNotEmpty())
                val legacy = claim(true)
                assertTrue(!tray.openPersonalAddress(legacy.url, legacy.origin))
                legacy.complete(true)
                assertTrue(!legacy.openIn(tray))
            }
            PersonalTabsFixture.awaitWindow(activity, { decision == false }, "reject Boolean-only switch admission")
            test.runOnMainSync {
                assertEquals(before, live())
                decision = null
                val denied = claim(false)
                assertTrue(denied.openIn(tray))
                denied.complete(true)
                assertEquals("Reservation must not publish the switched tab", before, live())
            }
            PersonalTabsFixture.awaitWindow(activity, { decision == true }, "deliver source refusal")
            test.waitForIdleSync()
            test.runOnMainSync {
                assertEquals(before, live())
                assertEquals(0, receipts)
                val valid = claim(true)
                assertTrue(valid.openIn(tray))
                assertTrue(!valid.openIn(tray))
                valid.complete(true)
                valid.complete(false)
                assertEquals(before, live())
            }
            PersonalTabsFixture.awaitWindow(activity, { published == true }, "confirm publication to the original source")
            test.runOnMainSync {
                assertEquals(1, receipts)
                assertEquals(before + TabProfile("tab-6214", TabProfileKind.PERSONAL, 4, "tab-8", 1, "personal"), live())
            }
        }
    }
}

@Suppress("DEPRECATION")
internal object B49DeviceControls {
    fun visible(test: Instrumentation, label: String) =
        assertTrue("Missing visible " + label, PersonalTabsFixture.findControl(test, label, false, 15_000, null))

    fun click(test: Instrumentation, label: String) =
        assertTrue("Could not click " + label, PersonalTabsFixture.findControl(test, label, true, 15_000, null))

    fun longPress(test: Instrumentation, label: String) {
        val location = AtomicReference<Rect>()
        assertTrue("Missing long-press target " + label, PersonalTabsFixture.findControl(test, label, 15_000, null) { node ->
            val bounds = Rect().also(node::getBoundsInScreen)
            if (bounds.isEmpty) false else { location.set(bounds); true }
        })
        val bounds = checkNotNull(location.get())
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(test.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN)
        try { SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 350) }
        finally { touch(MotionEvent.ACTION_UP) }
    }

    private fun byId(test: Instrumentation, activity: Activity, id: Int, timeoutMs: Long = 15_000,
        accept: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val automation = test.uiAutomation
        val flags = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                this.flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            do {
                // The keyboard may own the active window while the Private address editor is open.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache()
                val windows = automation.windows
                try {
                    for (window in windows) {
                        if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                        val root = window.root ?: continue
                        try {
                            if (root.packageName?.toString() != activity.packageName) continue
                            val nodes = root.findAccessibilityNodeInfosByViewId(activity.resources.getResourceName(id))
                            try {
                                if (nodes.any { it.isVisibleToUser && accept(it) }) return true
                            } finally {
                                nodes.forEach { it.recycle() }
                            }
                        } finally {
                            root.recycle()
                        }
                    }
                } finally {
                    windows.forEach { it.recycle() }
                }
                SystemClock.sleep(50)
            } while (SystemClock.elapsedRealtime() < deadline)
            return false
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
        }
    }

    fun clickId(test: Instrumentation, activity: Activity, id: Int,
        matches: (AccessibilityNodeInfo) -> Boolean = { true }) =
        assertTrue("Missing clickable control " + activity.resources.getResourceName(id),
            byId(test, activity, id) { matches(it) && it.performAction(AccessibilityNodeInfo.ACTION_CLICK) })

    fun visibleId(test: Instrumentation, activity: Activity, id: Int): Boolean =
        byId(test, activity, id, 250L) { true }

    fun navigate(test: Instrumentation, activity: Activity, url: String, editorAlreadyOpen: Boolean = false) {
        if (!editorAlreadyOpen && !visibleId(test, activity, R.id.browser_address))
            clickId(test, activity, R.id.browser_omnibox)
        assertTrue("Could not enter the address", byId(test, activity, R.id.browser_address) {
            if (!it.isEditable || !it.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, url)
            })) return@byId false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
                !it.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                test.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
            }
            test.waitForIdleSync()
            true
        })
    }
}
