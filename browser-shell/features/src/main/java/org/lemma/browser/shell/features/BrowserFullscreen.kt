// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import org.lemma.browser.shell.R

internal class BrowserFullscreen(private val activity: Activity, private val privateMode: Boolean) {
    private var windowFlags: Int? = null
    private var legacyVisibility = 0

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
        } else if (!enabled && windowFlags != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.show(WindowInsets.Type.systemBars())
            } else {
                if (windowFlags!! and WindowManager.LayoutParams.FLAG_FULLSCREEN == 0) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                }
                window.decorView.systemUiVisibility = legacyVisibility
            }
            windowFlags = null
        }
    }

    fun enterPictureInPicture() {
        if (!supportsPictureInPicture || activity.isInPictureInPictureMode) return
        val entered = try {
            activity.enterPictureInPictureMode(PictureInPictureParams.Builder().build())
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
        if (!entered) Toast.makeText(activity, R.string.browser_pip_unavailable, Toast.LENGTH_SHORT).show()
    }
}
