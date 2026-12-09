// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The actual lock screen, kept separate from authentication so its native controls can be tested. */
class PrivateTabLockView(
    context: Context,
    onUnlock: () -> Unit,
    onPersonal: () -> Unit,
) : ScrollView(context) {
    private val title = TextView(context).apply {
        id = R.id.private_tab_lock_heading
        textSize = 26f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }
    private val message = TextView(context).apply {
        id = R.id.private_tab_lock_message
        textSize = 16f
        setTextColor(Color.rgb(231, 218, 248))
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(0, dp(12), 0, dp(20))
    }
    private val unlock = gateButton(R.string.private_tab_lock_unlock, onUnlock).apply {
        id = R.id.private_tab_lock_unlock
    }

    init {
        id = R.id.private_tab_lock_screen
        setBackgroundColor(Color.rgb(35, 20, 57))
        isFillViewport = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(message, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(unlock, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(gateButton(R.string.personal_tabs, onPersonal).apply {
                id = R.id.private_tab_lock_personal
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        showLocked(null, authenticating = false, failed = false)
    }

    fun showLocked(unavailable: String?, authenticating: Boolean, failed: Boolean) {
        title.setText(R.string.private_tab_lock_title)
        message.text = unavailable ?: context.getString(
            if (failed) R.string.private_tab_lock_try_again else R.string.private_tab_lock_description,
        )
        unlock.visibility = View.VISIBLE
        unlock.isEnabled = unavailable == null && !authenticating
        unlock.setText(if (authenticating) R.string.private_tab_lock_unlocking else R.string.private_tab_lock_unlock)
    }

    internal fun showUnavailable() {
        title.setText(R.string.private_tab_unavailable)
        message.setText(R.string.private_tab_requires_android_10)
        unlock.visibility = View.GONE
    }

    private fun gateButton(label: Int, action: () -> Unit) = Button(context).apply {
        setText(label)
        isAllCaps = false
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + 0.5f).toInt()
}
