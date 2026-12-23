// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.core.R as Signs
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
    internal var pageCount = 0
    private val line = BrowserChromePreferences(context).lineLook
    private val title = if (line) context.lineWords("", LineType(30f, 35f, 640), LineWords.privateWords,
        balanced = true).apply {
        id = R.id.private_tab_lock_heading
        gravity = Gravity.CENTER
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    } else TextView(context).apply {
        id = R.id.private_tab_lock_heading
        textSize = 26f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }
    private val message = if (line) context.lineWords("", LineType(18f, 24f, 460), LineWords.privateQuiet,
        balanced = true).apply {
        id = R.id.private_tab_lock_message
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(0, dp(10), 0, dp(24))
    } else TextView(context).apply {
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
        setBackgroundColor(if (line) LineFill.privateGround.of(context) else Color.rgb(35, 20, 57))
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
            if (line) {
                setPadding(dp(34), dp(24), dp(34), dp(24))
                addView(context.lineIcon(Signs.drawable.line_icon_lock, 48, LineFill.privateLight),
                    LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(24) })
            } else setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(message, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val personal = gateButton(if (line) R.string.line_back_personal else R.string.personal_tabs, onPersonal)
            personal.id = R.id.private_tab_lock_personal
            val actions = if (line) LinearLayout(context).also { row ->
                row.gravity = Gravity.CENTER
                if (context.lineLarge || resources.configuration.screenWidthDp < 390) row.orientation = LinearLayout.VERTICAL
                addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            } else this
            actions.addView(unlock, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            actions.addView(personal, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (line && actions.orientation == LinearLayout.VERTICAL) topMargin = dp(10)
                else if (line) marginStart = dp(10)
            })
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        showLocked(null, authenticating = false, failed = false)
    }

    fun showLocked(unavailable: String?, authenticating: Boolean, failed: Boolean) {
        if (line && pageCount > 0) {
            val label = when (pageCount) {
                1 -> context.getString(R.string.line_page_locked)
                2 -> context.getString(R.string.line_two_locked)
                else -> context.getString(R.string.line_pages_locked, pageCount)
            }
            title.text = label.removeSuffix(".")
        } else title.setText(R.string.private_tab_lock_title)
        message.text = unavailable ?: context.getString(
            when {
                failed -> R.string.private_tab_lock_try_again
                line -> R.string.line_private_explanation
                else -> R.string.private_tab_lock_description
            },
        )
        unlock.visibility = View.VISIBLE
        unlock.isEnabled = unavailable == null && !authenticating
        unlock.setText(when {
            authenticating -> R.string.private_tab_lock_unlocking
            line -> R.string.line_unlock
            else -> R.string.private_tab_lock_unlock
        })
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
        if (line) {
            val primary = label == R.string.private_tab_lock_unlock
            background = if (primary) context.lineShape(LineFill.privateLight, 26)
                else context.lineShape(null, 26, LineFill.privateLight)
            setTextColor((if (primary) LineWords.onPrivateLight else LineWords.privateWords).of(context))
            typeface = context.lineWords("", LineTypes.row).typeface
            textSize = 17f
            minimumHeight = dp(52)
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + 0.5f).toInt()
}
