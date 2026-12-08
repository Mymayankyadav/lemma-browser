// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.mozilla.geckoview.GeckoView
import kotlin.math.roundToInt

internal class BrowserFullscreen(private val activity: Activity, private val privateMode: Boolean) {
    private var windowFlags: Int? = null
    private var legacyVisibility = 0
    private val rotation = FullscreenRotation()
    private var rotateControl: ImageButton? = null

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
            rotation.restore()?.let(::requestOrientation)
            rotateControl?.let { (it.parent as? LinearLayout)?.removeView(it) }
            rotateControl = null
            windowFlags = null
        }
    }

    fun enterPictureInPicture() {
        if (!supportsPictureInPicture || activity.isInPictureInPictureMode) return
        rotateControl?.visibility = View.GONE
        val entered = try {
            if (BrowserSurfaceOptions.from(activity).enabled) {
                BrowserPictureInPicture(activity, renderedPage(), windowFlags != null) {
                    rotateControl?.visibility = View.VISIBLE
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
            rotateControl?.visibility = View.VISIBLE
            Toast.makeText(activity, R.string.browser_pip_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun addRotationControl(options: BrowserSurfaceOptions) {
        val viewport = renderedPage()?.parent as? FrameLayout ?: return
        val shell = viewport.parent as? ManualTabView ?: return
        // ManualTabView's fullscreen row follows the viewport, alongside the existing exit and PiP actions.
        val row = shell.getChildAt(shell.indexOfChild(viewport) + 1) as? LinearLayout ?: return
        val control = ImageButton(activity).apply {
            id = R.id.browser_fullscreen_rotate_lock
            setImageResource(R.drawable.browser_rotation_lock)
            scaleType = android.widget.ImageView.ScaleType.CENTER
            setOnClickListener {
                val wasLocked = rotation.locked
                val orientation = rotation.toggle(activity.requestedOrientation, ActivityInfo.SCREEN_ORIENTATION_LOCKED)
                if (!requestOrientation(orientation)) {
                    if (wasLocked) rotation.toggle(orientation, ActivityInfo.SCREEN_ORIENTATION_LOCKED)
                    else rotation.restore()
                }
                updateRotationControl(this, options)
            }
        }
        updateRotationControl(control, options)
        row.addView(control, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        rotateControl = control
    }

    private fun updateRotationControl(button: ImageButton, options: BrowserSurfaceOptions) {
        val colors = options.palette(activity)
        button.isSelected = rotation.locked
        button.contentDescription = activity.getText(if (rotation.locked) R.string.browser_unlock_rotation else R.string.browser_lock_rotation)
        button.setColorFilter((if (rotation.locked) colors.textOnAction else colors.textPrimary).toInt())
        button.background = RippleDrawable(ColorStateList.valueOf(colors.statePressed.toInt()), GradientDrawable().apply {
            setColor((if (rotation.locked) colors.actionBg else colors.surfaceOverlay).toInt())
            cornerRadius = dp(12).toFloat()
            if (!rotation.locked) setStroke(dp(1), colors.borderSubtle.toInt())
        }, null)
    }

    private fun renderedPage(): GeckoView? {
        val address = activity.findViewById<View>(R.id.browser_address) ?: return null
        val shell = generateSequence(address.parent) { it.parent }.filterIsInstance<ManualTabView>().firstOrNull() ?: return null
        return (0 until shell.childCount).asSequence()
            .mapNotNull { shell.getChildAt(it) as? FrameLayout }
            .mapNotNull { it.getChildAt(0) as? GeckoView }
            .singleOrNull { it.isShown && it.isAttachedToWindow }
    }

    private fun requestOrientation(orientation: Int): Boolean = try {
        activity.requestedOrientation = orientation
        true
    } catch (_: IllegalStateException) {
        false
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
}
