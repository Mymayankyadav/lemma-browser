// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.R
import org.lemma.browser.shell.mini.MiniBrowserHost
import org.lemma.browser.shell.mini.MiniBrowserView
import org.lemma.browser.shell.mini.MiniState
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.geckoPersonalTab
import org.mozilla.geckoview.GeckoSession

/** A non-video catalogue page in the real mini menu and Android's system window. */
class LineMiniWindowTest : GuardedBrowserFixtureTest() {
    fun testReturnToTheSameArticleAndPutItAside() {
        val test = instrumentation
        setActivityIntent(FixtureTest.geckoFixtureWindowIntent(test.targetContext))
        val owner = getActivity()
        check(owner.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
        val look = BrowserChromePreferences(owner)
        val store = owner.getSharedPreferences(BrowserChromePreferences.FILE_NAME, 0)
        val old = store.all.filterKeys {
            it == BrowserChromePreferences.KEY_V12_LOOK || it == BrowserChromePreferences.KEY_LINE_LOOK
        }
        val automation = test.uiAutomation
        val previousFlags = automation.serviceInfo.flags
        var title = ""
        val full = test.onUi { ProfileManager(owner).openPersonal(owner, CATALOGUE + "book.html") { title = it } }
        var mounted: MiniBrowserView? = null
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            val tab = test.onUi { geckoPersonalTab("article", full) }
            var requested = false
            val mini = test.onUi {
                look.v12Look = true
                look.lineLook = true
                MiniBrowserView(owner, object : MiniBrowserHost {
                    override fun openInFull(tab: MiniPersonalTab<GeckoSession>) = error("Unexpected transfer")
                    override fun openPrivateLink(address: String) = error("Unexpected Private link")
                    override fun onMiniPictureInPictureChanged(inPictureInPicture: Boolean) {
                        requested = inPictureInPicture
                        if (!inPictureInPicture) mounted?.setAppVisible(true)
                    }
                }).apply {
                    mounted = this
                    owner.addContentView(this, ViewGroup.LayoutParams(-1, -1))
                    check(openTab(tab, MiniState.FLOAT, TabSessionKind.PRIVATE) is MiniTabOpenResult.Refused)
                    check(!controller.snapshot.visible && geckoView.session == null)
                    check(openTab(tab, MiniState.FLOAT) == MiniTabOpenResult.Opened(tab, null))
                }
            }
            await("the loaded catalogue page") {
                test.onUi { title == "Sample book record" && mini.controller.snapshot.pageVisible }
            }
            choose(mini, R.string.line_mini_keep)
            await("the menu to give the original page its focus") {
                test.onUi { owner.hasWindowFocus() && mini.controller.snapshot.pageVisible }
            }
            test.onUi { mini.onHostUserLeaveHint() }
            await("the article in Android picture-in-picture") {
                test.onUi { requested && owner.isInPictureInPictureMode && mini.geckoView.isShown &&
                    mini.geckoView.session === tab.session && !mini.controller.snapshot.pageVisible }
            }
            // Android 15 rejects a tap before the system entry animation has finished.
            await("system window ready for input") {
                val state = ParcelFileDescriptor.AutoCloseInputStream(
                    automation.executeShellCommand("dumpsys activity service SystemUIService WMShell"),
                ).bufferedReader().use { it.readText() }
                Regex("PipTaskOrganizer[\\s\\S]*?mState=4(?:\\s|$)").containsMatchIn(state) &&
                    Regex("PipTouchState[\\s\\S]*?mAllowTouches=true").containsMatchIn(state) &&
                    Regex("PipTouchState[\\s\\S]*?mAllowInputEvents=true").containsMatchIn(state)
            }
            val bounds = Rect()
            await("the visible pinned window") {
                automation.windows.firstOrNull { it.isInPictureInPictureMode }?.let {
                    it.getBoundsInScreen(bounds)
                    !bounds.isEmpty
                } == true
            }
            tap(bounds)
            val label = owner.getString(R.string.browser_pip_back_to_tab)
            val button = Rect()
            await("the system Back to tab action") {
                automation.windows.asSequence().mapNotNull { it.root }
                    .flatMap { it.findAccessibilityNodeInfosByText(label).asSequence() }
                    .firstOrNull { it.refresh() && it.isVisibleToUser && it.isEnabled && it.contentDescription?.toString() == label }
                    ?.let { it.getBoundsInScreen(button); !button.isEmpty } == true
            }
            tap(button)
            await("the original window and session") {
                test.onUi { !requested && !owner.isInPictureInPictureMode && owner.hasWindowFocus() &&
                    mini.controller.snapshot.pageVisible && mini.controller.snapshot.state == MiniState.FLOAT &&
                    mini.geckoView.session === tab.session && title == "Sample book record" }
            }
            choose(mini, R.string.line_mini_beside)
            await("close handoff with the live tab still present") {
                test.onUi { mini.controller.snapshot.closed && mini.controller.snapshot.selectedTabId == tab.id &&
                    mini.geckoView.session === tab.session && tab.session.isOpen }
            }
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = previousFlags }
            test.onUi {
                try {
                    mounted?.let { mini ->
                        mini.close()
                        (mini.parent as? ViewGroup)?.removeView(mini)
                    }
                } finally {
                    store.edit().apply {
                        remove(BrowserChromePreferences.KEY_LINE_LOOK)
                        remove(BrowserChromePreferences.KEY_V12_LOOK)
                        for ((key, value) in old) putBoolean(key, value as Boolean)
                    }.apply()
                    full.close()
                    if (owner.isInPictureInPictureMode) owner.finishAndRemoveTask()
                }
            }
        }
    }

    private fun choose(mini: MiniBrowserView, stringId: Int) {
        val test = instrumentation
        val words = mini.context.getText(stringId)
        test.onUi {
            val button = tree(mini).single { it.isShown && it.contentDescription == mini.context.getText(R.string.line_mini_menu) }
            check(button.performClick())
        }
        var row: View? = null
        await("the requested mini menu action") {
            test.onUi {
                val wordsView = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::tree)
                    .filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == words.toString() }
                row = generateSequence<View>(wordsView) { it.parent as? View }
                    .firstOrNull { it.isEnabled && it.isClickable && it.width > 0 }
                row != null
            }
        }
        test.onUi {
            val target = checkNotNull(row)
            target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
            check(target.getGlobalVisibleRect(Rect()) && target.performClick())
        }
    }

    private fun tree(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(tree(view.getChildAt(index)))
    }

    private fun tap(bounds: Rect) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(50)
        }
    }

    private fun await(description: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (!ready()) {
            check(SystemClock.uptimeMillis() < deadline) { "Waiting for $description" }
            SystemClock.sleep(50)
        }
    }
}
