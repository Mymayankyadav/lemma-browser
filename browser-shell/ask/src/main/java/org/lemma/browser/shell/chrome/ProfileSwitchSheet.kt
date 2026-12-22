// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.Activity
import android.app.Dialog
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.DriveButton
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveRow
import org.lemma.browser.approvals.DriveTone
import org.lemma.browser.approvals.DriveTones
import org.lemma.browser.approvals.driveBadge
import org.lemma.browser.approvals.driveBelow
import org.lemma.browser.approvals.driveCardShape
import org.lemma.browser.approvals.driveGlyph
import org.lemma.browser.approvals.driveIcon
import org.lemma.browser.approvals.driveText
import org.lemma.browser.core.R as CoreR
import org.lemma.browser.shell.R
import org.lemma.browser.shell.profiles.TabProfileKind

internal class ProfileSwitchSheet(
    activity: Activity,
    from: TabProfileKind,
    tabNumber: String,
    onSwitch: () -> Unit,
    onDismiss: () -> Unit,
) {
    private val dialog: Dialog

    init {
        val privateMode = from == TabProfileKind.PRIVATE
        val palette = V12Tokens.palette(activity)
        val tones = DriveTones.of(V12Sheet.night(activity))
        val title = activity.getString(if (privateMode) R.string.b49_switch_personal_title else R.string.b49_switch_private_title)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(activity.v12Px(22), activity.v12Px(14), activity.v12Px(22), activity.v12Px(20))
            // The frames name both ends of the switch; the title already says it, so TalkBack skips the pair.
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                fun badge(private: Boolean) = TextView(activity).apply {
                    setText(if (private) CoreR.string.b50_mode_private else CoreR.string.b50_mode_personal)
                    driveBadge((if (private) tones.violet else tones.mint).let { DriveTone(it.fill, it.ink) },
                        if (private) DriveIcon.PRIVATE else DriveIcon.PERSONAL)
                    // The pair stays on one line at any text size; the button below names the target at full size.
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(textSize, activity.v12Px(18).toFloat()))
                    isSingleLine = true
                }
                addView(badge(privateMode))
                addView(ImageView(activity).apply { setImageDrawable(activity.driveGlyph(DriveIcon.CHEVRON, tones.muted, 18)) },
                    LinearLayout.LayoutParams(activity.v12Px(18), activity.v12Px(18)).apply {
                        marginStart = activity.v12Px(10)
                        marginEnd = activity.v12Px(10)
                    })
                addView(badge(!privateMode))
            })
            addView(TextView(activity).apply {
                text = activity.getString(if (privateMode) R.string.b49_close_private_page else R.string.b49_close_personal_page, tabNumber)
                driveText(tones.muted, 15.5f)
                setLineSpacing(0f, 1.12f)
            }, activity.driveBelow(16))
            val to = if (privateMode) tones.mint else tones.violet
            addView(LinearLayout(activity).apply {
                driveCardShape(to.fill, to.fill)
                listOf(R.string.b49_cancel_pending to DriveIcon.CLOSE, R.string.b49_keep_history to DriveIcon.CHECK,
                    R.string.b49_leave_other_tabs to DriveIcon.CHECK).forEachIndexed { index, (line, icon) ->
                    addView(TextView(activity).apply {
                        setText(line)
                        driveText(to.ink, 15f)
                        compoundDrawablePadding = activity.v12Px(13)
                        setCompoundDrawablesRelative(activity.driveIcon(icon, to.ink, 17), null, null, null)
                    }, activity.driveBelow(if (index == 0) 0 else 12))
                }
            }, activity.driveBelow(16))
        }
        dialog = v12SheetDialog(activity, palette, title, activity.getString(R.string.b49_stay), content, secure = privateMode,
            titleLook = { driveText(tones.text, V12Sheet.TITLE_SP + if (resources.configuration.fontScale > 1.2f) 0f else 2f, DriveFace.BOLD) })
        content.addView(DriveRow(activity, DriveRow.Kind.LEAD).apply {
            addView(DriveButton(activity).apply {
                setText(R.string.b49_stay)
                look(tones, DriveButtonKind.OUTLINED)
                setOnClickListener { dialog.dismiss() }
            })
            addView(DriveButton(activity).apply {
                setText(if (privateMode) R.string.b49_switch_personal else R.string.b49_switch_private)
                look(tones, DriveButtonKind.PRIMARY)
                setOnClickListener {
                    dialog.dismiss()
                    onSwitch()
                }
            })
        }, activity.driveBelow(20))
        dialog.setOnDismissListener { onDismiss() }
    }

    fun show() = dialog.show()
    fun dismiss() = dialog.dismiss()
}
