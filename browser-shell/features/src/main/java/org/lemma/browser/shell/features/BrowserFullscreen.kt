// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.text.TextUtils
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.webAddress

internal class BrowserFullscreen(private val activity: Activity, private val privateMode: Boolean) {
    private var windowFlags: Int? = null
    private var legacyVisibility = 0
    private val rotationState = FullscreenRotation()
    private var controls: BrowserFullscreenControls? = null
    private var legacyRow: Pair<LinearLayout, Int>? = null

    val supportsPictureInPicture: Boolean
        get() = !privateMode && activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    @Suppress("DEPRECATION")
    fun show(enabled: Boolean) {
        val window = activity.window
        if (enabled && windowFlags == null) {
            windowFlags = window.attributes.flags
            legacyVisibility = window.decorView.systemUiVisibility
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.apply {
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsets.Type.systemBars())
                }
            } else {
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
            val options = BrowserSurfaceOptions.from(activity)
            if (options.enabled) addRotationControl(options)
        } else if (!enabled && windowFlags != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.show(WindowInsets.Type.systemBars())
            } else {
                if (windowFlags!! and WindowManager.LayoutParams.FLAG_FULLSCREEN == 0) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                }
                window.decorView.systemUiVisibility = legacyVisibility
            }
            rotationState.restore()?.let(::requestOrientation)
            controls?.detach()
            controls = null
            legacyRow?.let { (row, height) -> row.layoutParams = row.layoutParams.apply { this.height = height } }
            legacyRow = null
            windowFlags = null
        }
    }

    fun enterPictureInPicture() {
        if (!supportsPictureInPicture || activity.isInPictureInPictureMode) return
        val page = renderedBrowserPage(activity)
        // Android keeps the Gecko viewport and its children in PiP. Close native content
        // screens through their normal dismissal path before the viewport can be pinned.
        (page?.parent as? FrameLayout)?.let { BrowserContentOverlay.dismissFrom(it) }
        controls?.setPictureInPicture(true)
        val entered = try {
            if (BrowserSurfaceOptions.from(activity).enabled) {
                BrowserPictureInPicture(activity, page, windowFlags != null) {
                    controls?.setPictureInPicture(false)
                }.enter()
            } else {
                activity.enterPictureInPictureMode(PictureInPictureParams.Builder().build())
            }
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
        if (!entered) {
            controls?.setPictureInPicture(false)
            Toast.makeText(activity, R.string.browser_pip_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun addRotationControl(options: BrowserSurfaceOptions) {
        val media = renderedBrowserPage(activity) ?: return
        val viewport = media.parent as? FrameLayout ?: return
        // The fullscreen row follows the whole viewport area, including the toolbar's wrapper.
        val chromeViewport = generateSequence(viewport) { it.parent as? FrameLayout }.last()
        val chromeLayout = chromeViewport.parent as? LinearLayout ?: return
        val row = chromeLayout.getChildAt(chromeLayout.indexOfChild(chromeViewport) + 1) as? LinearLayout ?: return
        val exit = row.getChildAt(0) as? Button ?: return
        if (!TextUtils.equals(exit.text, activity.getText(R.string.browser_exit_fullscreen))) return
        val origin = if (BrowserChromePreferences(activity).v12Look) {
            val shell = generateSequence(media.parent) { it.parent }.filterIsInstance<ManualTabView>().firstOrNull()
            shell?.selectedPersonalTab()?.address?.let { webAddress(it)?.host }
        } else null
        val chrome = BrowserFullscreenControls(activity, options.palette(activity), activity.title,
            onExit = { exit.performClick() },
            onPip = if (supportsPictureInPicture) ({ enterPictureInPicture() }) else null,
            onRotate = {
                val wasLocked = rotationState.locked
                val orientation = rotationState.toggle(activity.requestedOrientation, ActivityInfo.SCREEN_ORIENTATION_LOCKED)
                if (!requestOrientation(orientation)) {
                    if (wasLocked) rotationState.toggle(orientation, ActivityInfo.SCREEN_ORIENTATION_LOCKED)
                    else rotationState.restore()
                }
                controls?.setRotationLocked(rotationState.locked)
            }, origin = origin)
        legacyRow = row to row.layoutParams.height
        row.layoutParams = row.layoutParams.apply { height = 0 }
        chrome.attachTo(viewport, media)
        controls = chrome
    }

    private fun requestOrientation(orientation: Int): Boolean = try {
        activity.requestedOrientation = orientation
        true
    } catch (_: IllegalStateException) {
        false
    }

}
