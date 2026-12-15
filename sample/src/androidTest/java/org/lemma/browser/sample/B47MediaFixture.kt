// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.B40BrowserFixtureActivity
import org.lemma.browser.shell.features.B40MediaSurfaceFixture
import org.lemma.browser.shell.features.BrowserHandoffDevice
import org.lemma.browser.shell.features.BrowserReceivedTab
import org.lemma.browser.shell.features.SendToDevices
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture

/** View coverage on the existing opted-in, synthetic B40 media host; no real device is contacted. */
@Suppress("DEPRECATION")
class B47MediaFixture : InstrumentationTestCase() {
    fun testFullscreenControlsDayAndNight() {
        for (night in listOf(false, true)) withBrowser(night) { activity, tabs ->
            val media = onMain { descendants(tabs).filterIsInstance<GeckoView>().single { it.isShown } }
            val session = onMain { checkNotNull(media.session) }
            val previousLayout = onMain { media.layoutParams }
            // Drive the same content-delegate event the player produces, without requiring playback.
            onMain { checkNotNull(session.contentDelegate).onFullScreen(session, true) }
            try {
                await("v12 fullscreen control layout") {
                    activity.findViewById<View>(R.id.browser_fullscreen_rotate_lock)?.width?.let { it > 0 } == true
                }
                onMain {
                    val rotate = activity.findViewById<ImageButton>(R.id.browser_fullscreen_rotate_lock)
                    val surround = (rotate.parent as View).parent as ViewGroup
                    val top = surround.getChildAt(0) as ViewGroup
                    val exit = top.getChildAt(0) as ImageButton
                    check((top.background as ColorDrawable).color == pageColor(night))
                    check(exit.contentDescription == activity.getText(R.string.browser_exit_fullscreen))
                    check(exit.width >= dp(activity, 48) && exit.height >= dp(activity, 48))
                    check(rotate.width >= dp(activity, 48) && rotate.height >= dp(activity, 48))
                    check(descendants(top).filterIsInstance<TextView>().any {
                        it.text.toString() == "Fixture browser media" && it.currentTextColor == (if (night) 0xFFFAF9F5.toInt() else 0xFF141413.toInt())
                    })
                    check(descendants(top).filterIsInstance<TextView>().any { it.text.toString() == "127.0.0.1" })
                    check(media.session === session && media.top >= top.bottom)
                    if (activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                        val pip = descendants(surround).filterIsInstance<Button>().single {
                            it.text == activity.getText(R.string.browser_picture_in_picture)
                        }
                        check(pip.compoundDrawablesRelative[0] != null)
                        check(pip.height >= dp(activity, 48) && pip.width >= dp(activity, 48))
                        check(pip.right < rotate.left)
                    }
                }
            } finally {
                onMain { checkNotNull(session.contentDelegate).onFullScreen(session, false) }
            }
            onMain {
                check(media.layoutParams === previousLayout && media.session === session)
                check(activity.findViewById<View>(R.id.browser_fullscreen_rotate_lock) == null)
            }
        }
    }

    fun testContinuePageAndSentPreviewDayAndNight() {
        for (night in listOf(false, true)) withBrowser(night) { activity, tabs ->
            val device = BrowserHandoffDevice("b47j-fixture", "Fixture phone", "Paired fixture", hasWaitingDriveRequest = true)
            val deliveries = mutableListOf<Pair<String, String>>()
            val handoff = onMain {
                SendToDevices(activity, tabs, sendToPhone = { id, address ->
                    deliveries.add(id to address)
                    CompletableFuture.completedFuture(true)
                })
            }
            val media = onMain { descendants(tabs).filterIsInstance<GeckoView>().single { it.isShown } }
            val previousAccessibility = onMain { media.importantForAccessibility }
            val originalTab = onMain { tabs.selectedPersonalTab() }
            try {
                onMain { check(handoff.show(listOf(device))) }
                await("Continue on phone mounted in browser") {
                    text(tabs, activity.getString(R.string.b47j_send_to_device, device.name))?.height?.let { it > 0 } == true
                }
                onMain {
                    val viewport = media.parent as FrameLayout
                    val overlay = viewport.getChildAt(viewport.childCount - 1)
                    check(overlay !== media)
                    val scroll = (overlay as ViewGroup).getChildAt(0) as ScrollView
                    check((scroll.background as ColorDrawable).color == pageColor(night))
                    val tabHeading = checkNotNull(text(overlay, activity.getString(R.string.b43_tab_to_continue)))
                    val deviceHeading = checkNotNull(text(overlay, activity.getString(R.string.b43_your_devices)))
                    val columns = (tabHeading.parent as View).parent as LinearLayout
                    check((deviceHeading.parent as View).parent === columns)
                    check(columns.orientation == (if (activity.resources.configuration.screenWidthDp > 700)
                        LinearLayout.HORIZONTAL else LinearLayout.VERTICAL))
                    check(media.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                    check(activity.findViewById<View>(R.id.browser_omnibox).isShown)
                    for (label in listOf(R.string.b47j_continue_title, R.string.b43_tab_to_continue,
                        R.string.b43_your_devices, R.string.b47j_also_on_phone)) {
                        check(text(overlay, activity.getString(label)) != null)
                    }
                    val send = checkNotNull(text(overlay, activity.getString(R.string.b47j_send_to_device, device.name))) as Button
                    check(send.isEnabled && send.height >= dp(activity, 48))
                    check(send.performClick())
                    check(deliveries.isEmpty())
                }
                await("accepted handoff preview") {
                    text(tabs, activity.getString(R.string.b47j_preview_for, device.name)) != null
                }
                onMain {
                    check(deliveries.single() == (device.id to checkNotNull(originalTab).address))
                    val back = checkNotNull(text(tabs, activity.getString(R.string.b47j_back_to_browser))) as Button
                    check(back.performClick())
                    check(text(tabs, activity.getString(R.string.b47j_preview_for, device.name)) == null)
                    check(media.importantForAccessibility == previousAccessibility)
                    check(tabs.selectedPersonalTab() == originalTab)
                }
            } finally {
                onMain(handoff::close)
            }
        }
    }

    fun testReceivedTabAndWaitingRequestHaveLiveActions() {
        for (night in listOf(false, true)) withBrowser(night) { activity, tabs ->
            val received = BrowserReceivedTab("https://fixture.invalid/received", "Received orchid tab",
                "Fixture tablet", waitingDriveRequest = true)
            val opened = mutableListOf<String>()
            var reviews = 0
            val handoff = onMain {
                SendToDevices(activity, tabs, sendToPhone = { _, _ -> error("Incoming tab must not send") },
                    reviewWaitingRequest = { reviews++ })
            }
            try {
                onMain {
                    check(!handoff.showReceivedTab(received.copy(address = "javascript:alert(1)"), { opened.add(it) }))
                    check(handoff.showReceivedTab(received, { opened.add(it) }) { reviews++ })
                }
                await("received tab native page") { text(tabs, "Received orchid tab")?.isShown == true }
                onMain {
                    check(text(tabs, "Fixture tablet") != null)
                    val review = checkNotNull(tabs.findViewById<Button>(R.id.b47j_review_request))
                    check(review.isEnabled && review.performClick())
                    check(reviews == 1 && opened.isEmpty())
                    check(tabs.findViewById<View>(R.id.b47j_review_request) == null)
                    check(handoff.showReceivedTab(received, { opened.add(it) }) { reviews++ })
                    val open = checkNotNull(tabs.findViewById<Button>(R.id.b47j_open_browser))
                    check(open.isEnabled && open.performClick())
                    check(opened.single() == received.address && reviews == 1)
                    check(tabs.findViewById<View>(R.id.b47j_open_browser) == null)
                }
                onMain {
                    val waiting = BrowserHandoffDevice("fixture-wait", "Fixture phone", hasWaitingDriveRequest = true)
                    check(handoff.show(listOf(waiting)))
                }
                await("outgoing waiting request action") { tabs.findViewById<View>(R.id.b47j_review_request)?.isShown == true }
                onMain {
                    val action = checkNotNull(tabs.findViewById<Button>(R.id.b47j_review_request))
                    check(action.isEnabled && action.performClick())
                    check(reviews == 2)
                }
            } finally { onMain(handoff::close) }
        }
    }

    fun testLiveGeckoCrashHasNativeRecovery() = withBrowser(night = false) { activity, tabs ->
        val session = onMain { descendants(tabs).filterIsInstance<GeckoView>().single { it.isShown }.session!! }
        onMain { checkNotNull(session.contentDelegate).onCrash(session) }
        await("live crash callback mounted v12 error") {
            tabs.findViewById<TextView>(R.id.browser_error_title)?.text == activity.getText(R.string.b47h_crashed_title)
        }
        onMain {
            val recover = checkNotNull(tabs.findViewById<Button>(R.id.browser_error_action))
            check(recover.isShown && recover.performClick())
        }
        await("crash recovery removes failed page") { tabs.findViewById<View>(R.id.browser_error_page) == null }
    }

    fun testFlagOffKeepsLegacyFullscreen() {
        val preferences = BrowserChromePreferences(instrumentation.targetContext)
        val old = preferences.v12Look
        try {
            onMain {
                preferences.v12Look = false
                B40MediaSurfaceFixture.verify(instrumentation.targetContext)
            }
        } finally {
            onMain { preferences.v12Look = old }
        }
    }

    fun testFlagOffHandoffRemainsDialog() = withBrowser(night = false, look = false) { activity, tabs ->
        val media = onMain { descendants(tabs).filterIsInstance<GeckoView>().single { it.isShown } }
        val previous = onMain { media.importantForAccessibility }
        val handoff = onMain {
            SendToDevices(activity, tabs, sendToPhone = { _, _ -> error("Unexpected send in flag-off view test") })
        }
        try {
            onMain { check(handoff.show(listOf(BrowserHandoffDevice("legacy-fixture", "Fixture phone")))) }
            await("legacy handoff dialog focus") { !activity.hasWindowFocus() }
            onMain {
                check(media.importantForAccessibility == previous)
                check(text(tabs, activity.getString(R.string.b47j_continue_title)) == null)
            }
        } finally {
            onMain(handoff::close)
        }
    }

    private fun withBrowser(night: Boolean, look: Boolean = true, block: (B40BrowserFixtureActivity, ManualTabView) -> Unit) {
        val runner = instrumentation
        val preferences = BrowserChromePreferences(runner.targetContext)
        val oldLook = preferences.v12Look
        onMain { preferences.v12Look = look }
        try {
            val activity = runner.startActivitySync(
                Intent(runner.targetContext, B40BrowserFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as B40BrowserFixtureActivity
            val saved = Configuration(activity.resources.configuration)
            try {
                onMain {
                    val config = Configuration(saved)
                    config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    activity.resources.updateConfiguration(config, activity.resources.displayMetrics)
                }
                val tabs = onMain {
                    // The debug host can wrap the real tray in the Companion container.
                    descendants(activity.findViewById<ViewGroup>(android.R.id.content))
                        .filterIsInstance<ManualTabView>().single { it.isShown }
                }
                await("the synthetic media page") {
                    activity.hasWindowFocus() && activity.title.toString() == "Fixture browser media" &&
                        tabs.selectedPersonalTab()?.address == "http://127.0.0.1:8765/b9-media.html" &&
                        activity.findViewById<View>(R.id.browser_load_progress).visibility != View.VISIBLE
                }
                block(activity, tabs)
            } finally {
                onMain {
                    activity.resources.updateConfiguration(saved, activity.resources.displayMetrics)
                    activity.finish()
                }
                runner.waitForIdleSync()
            }
        } finally {
            onMain { preferences.v12Look = oldLook }
        }
    }

    private fun text(root: View, value: String): TextView? =
        descendants(root).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == value }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun pageColor(night: Boolean) = if (night) 0xFF262624.toInt() else 0xFFFAF9F5.toInt()

    private fun dp(activity: B40BrowserFixtureActivity, value: Int) =
        (value * activity.resources.displayMetrics.density).toInt()

    private fun await(message: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            if (onMain(ready)) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        error(message)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
