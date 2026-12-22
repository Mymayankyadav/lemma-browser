// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveProfileTones
import org.lemma.browser.approvals.DriveTone
import org.lemma.browser.approvals.driveBelow
import org.lemma.browser.approvals.driveBox
import org.lemma.browser.approvals.driveHeading
import org.lemma.browser.approvals.drivePx
import org.lemma.browser.approvals.driveShape
import org.lemma.browser.approvals.driveText
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/**
 * B59: the head of a blank tab (Drive v7, page 2): which profile this tab uses, in words, an icon and a colour, the
 * search field, and what the profile means for sign-ins and saved activity.
 */
internal class ProfileHomeView(activity: Activity, privateMode: Boolean, tones: DriveProfileTones, search: View) : LinearLayout(activity) {
    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        if (privateMode) id = R.id.new_tab_private_explanation
        // The pointer only makes sense under a toolbar that is above it.
        if (BrowserChromePreferences(activity).addressBarPosition == AddressBarPosition.TOP) addView(SwitchHint(activity,
            if (privateMode) tones.solid else DriveTone(tones.box, tones.ink)).apply {
            setText(if (privateMode) R.string.b59_tap_for_personal else R.string.b59_tap_for_private)
        }, activity.driveBelow(0))
        addView(activity.driveBox(if (privateMode) DriveIcon.PRIVATE else DriveIcon.PERSONAL, DriveTone(tones.box, tones.ink), 75, 46),
            LayoutParams(activity.drivePx(75), activity.drivePx(75)).apply { topMargin = activity.drivePx(36) })
        addView(TextView(activity).apply {
            setText(if (privateMode) R.string.b59_private else R.string.b59_personal)
            driveText(tones.text, 35f, DriveFace.DISPLAY)
            gravity = Gravity.CENTER
            driveHeading()
        }, activity.driveBelow(14))
        addView(TextView(activity).apply {
            setText(if (privateMode) R.string.b59_private_summary else R.string.b59_personal_summary)
            driveText(tones.ink, 15.4f, DriveFace.BOLD)
            gravity = Gravity.CENTER
        }, activity.driveBelow(4))
        addView(search, activity.driveBelow(26))
        fun fact(icon: DriveIcon, title: Int, detail: Int) = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(activity.driveBox(icon, if (privateMode) DriveTone(tones.box, tones.ink) else DriveTone(tones.pill, tones.ink, tones.line), 45, 24),
                LayoutParams(activity.drivePx(45), activity.drivePx(45)).apply { marginEnd = activity.drivePx(15) })
            addView(LinearLayout(activity).apply {
                orientation = VERTICAL
                addView(TextView(activity).apply {
                    setText(title)
                    driveText(tones.text, 16.5f, DriveFace.BOLD)
                })
                addView(TextView(activity).apply {
                    setText(detail)
                    driveText(tones.muted, 14.5f)
                })
            }, LayoutParams(0, WRAP_CONTENT, 1f))
        }
        if (privateMode) {
            addView(fact(DriveIcon.PRIVATE, R.string.b59_private_fresh, R.string.b59_private_fresh_detail), activity.driveBelow(42))
            addView(fact(DriveIcon.CLOCK, R.string.b59_private_memory, R.string.b59_private_memory_detail), activity.driveBelow(24))
        } else {
            addView(fact(DriveIcon.PERSONAL, R.string.b59_personal_profile, R.string.b59_personal_profile_detail), activity.driveBelow(42))
            addView(fact(DriveIcon.CLOCK, R.string.b59_personal_history, R.string.b59_personal_history_detail), activity.driveBelow(24))
        }
        addView(TextView(activity).apply {
            setText(if (privateMode) R.string.b59_private_note else R.string.b59_personal_note)
            driveText(if (privateMode) tones.muted else tones.ink, 14.8f)
            setLineSpacing(0f, 1.15f)
            background = activity.driveShape(tones.note, 18)
            setPadding(activity.drivePx(18), activity.drivePx(16), activity.drivePx(18), activity.drivePx(16))
        }, activity.driveBelow(36))
    }

    /** "Tap here for Personal", with its arrow under the toolbar's switch. The switch has its own spoken label. */
    private class SwitchHint(private val activity: Activity, private val tone: DriveTone) : TextView(activity) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tone.fill }
        private val arrow = Path()
        private val place = IntArray(2)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            driveText(tone.ink, 14.6f, DriveFace.BOLD)
            gravity = Gravity.CENTER
            setPadding(activity.drivePx(16), activity.drivePx(16), activity.drivePx(16), activity.drivePx(8))
        }

        /** The middle of the switch, in this view; the middle of the hint when the toolbar has none. */
        private fun target(): Float {
            val switch = activity.findViewById<View>(R.id.b49_profile_switch) ?: return width / 2f
            switch.getLocationInWindow(place)
            val middle = place[0] + switch.width / 2f
            getLocationInWindow(place)
            return middle - place[0]
        }

        override fun onDraw(canvas: Canvas) {
            val top = activity.drivePx(8).toFloat()
            val half = activity.drivePx(10).toFloat()
            val wide = minOf(width.toFloat(), maxOf(activity.drivePx(272).toFloat(), paint.measureText(text.toString()) + 2 * paddingLeft))
            val middle = target()
            val left = (middle - wide / 2f).coerceIn(0f, width - wide)
            canvas.drawRoundRect(left, top, left + wide, height.toFloat(), half * 1.5f, half * 1.5f, fill)
            val tip = middle.coerceIn(left + 2 * half, left + wide - 2 * half)
            arrow.rewind()
            arrow.moveTo(tip - half, top + 1)
            arrow.lineTo(tip, 0f)
            arrow.lineTo(tip + half, top + 1)
            arrow.close()
            canvas.drawPath(arrow, fill)
            canvas.save()
            canvas.translate(left + wide / 2f - width / 2f, 0f)
            super.onDraw(canvas)
            canvas.restore()
        }
    }
}
