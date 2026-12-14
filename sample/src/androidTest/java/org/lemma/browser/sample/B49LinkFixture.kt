// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.R
import org.lemma.browser.shell.profiles.PersonalHandoff

/** Real cross-process menu overrides and the production one-use Binder protocol. */
@Suppress("DEPRECATION")
class B49LinkFixture : GuardedBrowserFixtureTest() {
    fun testLinkOverridesUseTheBadgedDestination() {
        val test = instrumentation
        PersonalTabsFixture.withFreshV12Tabs(test, this::getActivity) { activity, context, _ ->
            B49ProfilesFixture.RootPage().use { page ->
                try {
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
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "select the Personal handoff")
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                }
            }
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

    private fun byId(test: Instrumentation, activity: Activity, id: Int,
        accept: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val automation = test.uiAutomation
        val flags = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                this.flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
            val deadline = SystemClock.elapsedRealtime() + 15_000
            do {
                val nodes = automation.rootInActiveWindow
                    ?.findAccessibilityNodeInfosByViewId(activity.resources.getResourceName(id)).orEmpty()
                if (nodes.any { it.isVisibleToUser && accept(it) }) return true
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

    fun navigate(test: Instrumentation, activity: Activity, url: String) {
        clickId(test, activity, R.id.browser_omnibox)
        assertTrue("Could not enter the address", byId(test, activity, R.id.browser_address) {
            it.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, url)
            })
        })
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
    }
}
