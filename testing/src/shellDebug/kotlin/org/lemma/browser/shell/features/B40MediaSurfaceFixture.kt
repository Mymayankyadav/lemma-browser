// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.shell.R

/** Exercises the exact native control surround installed by BrowserFullscreen. */
object B40MediaSurfaceFixture {
    fun verify(context: Context) {
        val phone = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            densityDpi = 160
            fontScale = 1f
        })
        var exits = 0
        var pictureInPictures = 0
        var rotations = 0
        val controls = BrowserFullscreenControls(phone, LemmaTokens.v8WarmPaper, "Fixture media",
            onExit = { exits++ }, onPip = { pictureInPictures++ }, onRotate = { rotations++ })
        val viewport = FrameLayout(phone)
        val media = FrameLayout(phone)
        val originalLayout = FrameLayout.LayoutParams(-1, -1)
        val playerControls = Button(phone).apply { text = "Player seek and playback" }
        media.addView(playerControls, FrameLayout.LayoutParams(-1, 48, Gravity.BOTTOM))
        viewport.addView(media, originalLayout)
        controls.attachTo(viewport, media)
        viewport.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
        viewport.layout(0, 0, 390, 844)
        fun bounds(view: View) = Rect(0, 0, view.width, view.height).also { viewport.offsetDescendantRectToMyCoords(view, it) }
        val exit = bounds(controls.exit)
        val pip = bounds(checkNotNull(controls.pictureInPicture))
        val rotate = bounds(controls.rotate)
        check(exit.width() == 48 && exit.height() == 48 && exit.top == 8 && exit.right == 374)
        check(pip.top == 788 && rotate.top == pip.top && pip.right < rotate.left)
        check(rotate.width() == 48 && rotate.height() == 48 && rotate.right == exit.right)
        check(media.top == 64 && media.bottom == 780)
        check(bounds(playerControls).bottom <= pip.top - 8) { "Native fullscreen controls cover the player's own controls" }
        check(!controls.isClickable) { "The surround must not consume the page's media controls" }
        controls.exit.performClick()
        controls.pictureInPicture?.performClick()
        controls.rotate.performClick()
        check(exits == 1 && pictureInPictures == 1 && rotations == 1)
        controls.setRotationLocked(true)
        check(controls.rotate.isSelected && controls.rotate.contentDescription.toString() == "Unlock rotation")
        controls.setRotationLocked(false)
        check(!controls.rotate.isSelected && controls.rotate.contentDescription.toString() == "Lock rotation")
        controls.setPictureInPicture(true)
        viewport.measure(View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(128, View.MeasureSpec.EXACTLY))
        viewport.layout(0, 0, 220, 128)
        check(controls.visibility == View.GONE && media.height == 128 && media.top == 0)
        controls.setPictureInPicture(false)
        viewport.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
        viewport.layout(0, 0, 390, 844)
        check(media.top == 64 && media.bottom == 780 && controls.visibility == View.VISIBLE)
        controls.detach()
        check(media.layoutParams === originalLayout && viewport.childCount == 1)
    }

    fun verifyContentPage(context: Context) {
        val phone = context.createConfigurationContext(Configuration(context.resources.configuration).apply { densityDpi = 160 })
        val shell = LinearLayout(phone).apply { orientation = LinearLayout.VERTICAL }
        val viewport = FrameLayout(phone)
        val page = View(phone)
        val toolbar = View(phone)
        viewport.addView(page, FrameLayout.LayoutParams(-1, -1))
        shell.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        shell.addView(toolbar, LinearLayout.LayoutParams(-1, 110))
        var dismissed = 0
        lateinit var memory: BrowserContentOverlay
        memory = BrowserContentOverlay(phone, onBack = { memory.dismiss() }, onDismiss = { dismissed++ })
        memory.showIn(viewport)
        shell.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
        shell.layout(0, 0, 390, 844)
        check(memory.isShowing && memory.height == 734 && viewport.bottom == toolbar.top)
        check(toolbar.height == 110 && toolbar.visibility == View.VISIBLE)
        check(page.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        memory.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        check(!memory.isShowing && memory.parent == null && dismissed == 1)
        check(page.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_AUTO)
    }

    class FullscreenCheck(private val activity: Activity) {
        private val previousOrientation = activity.requestedOrientation
        private val page = checkNotNull(renderedBrowserPage(activity))
        private val viewport = page.parent as FrameLayout
        private val previousLayout = page.layoutParams

        fun visiblePageBounds(windowId: Int): Rect? {
            if (!page.isShown || !page.hasWindowFocus() || page !== renderedBrowserPage(activity) ||
                activity.findViewById<View>(R.id.omnibox_overlay).isShown ||
                (Build.VERSION.SDK_INT >= 30 && page.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != false)) return null
            val owner = page.createAccessibilityNodeInfo()
            try {
                if (owner.windowId != windowId) return null
            } finally {
                owner.recycle()
            }
            val bounds = Rect()
            if (!page.getLocalVisibleRect(bounds)) return null
            val location = IntArray(2).also(page::getLocationOnScreen)
            return bounds.apply { offset(location[0], location[1]) }
        }

        private fun controls(): BrowserFullscreenControls? {
            val rotate = activity.findViewById<View>(R.id.browser_fullscreen_rotate_lock) ?: return null
            return generateSequence(rotate) { it.parent as? View }
                .filterIsInstance<BrowserFullscreenControls>().firstOrNull()
        }

        fun controlsAreVisible(): Boolean {
            val controls = controls() ?: return false
            check(controls.parent === viewport && page.parent === viewport)
            return listOf(controls.rotate, controls.exit).all { it.isShown && it.getGlobalVisibleRect(Rect()) }
        }

        fun lockRotationAndExit() {
            val controls = checkNotNull(controls())
            val rotate = controls.rotate
            check(rotate.isImportantForAccessibility &&
                rotate.contentDescription == activity.getText(R.string.browser_lock_rotation))
            // Android may put its own education window over the immersive activity.
            check(rotate.performClick() && rotate.isSelected)
            check(activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LOCKED)
            check(rotate.contentDescription == activity.getText(R.string.browser_unlock_rotation))
            check(controls.exit.performClick())
        }

        fun orientationWasRestored(): Boolean =
            controls() == null && activity.requestedOrientation == previousOrientation &&
                page.parent === viewport && page.layoutParams === previousLayout
    }

    class MemoriesPageCheck(private val activity: Activity) {
        private val page = checkNotNull(renderedBrowserPage(activity))
        private val session = checkNotNull(page.session)
        private val viewport = page.parent as FrameLayout
        private val previousAccessibility = page.importantForAccessibility
        private lateinit var overlay: BrowserContentOverlay

        init {
            check(BrowserSurfaceOptions.from(activity).enabled)
        }

        fun captureMemories() {
            overlay = checkNotNull(viewport.getChildAt(viewport.childCount - 1) as? BrowserContentOverlay) {
                "The Memories menu did not mount a B40 content page"
            }
            check(overlay.isShowing && page.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        }

        fun verifyPinnedPage() {
            check(activity.isInPictureInPictureMode)
            verifyMemoriesDismissed()
        }

        fun verifyMemoriesDismissed() {
            check(overlay.parent == null && !overlay.isShowing) { "The Memories pane remained attached" }
            check(page.parent === viewport && page.session === session)
            check(page.importantForAccessibility == previousAccessibility)
        }
    }
}
