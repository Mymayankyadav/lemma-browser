// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.core.R

object DriveTabActivity {
    fun view(context: Context, model: DriveGroupPresentation, takeOver: () -> Unit,
             resume: (String) -> Unit): LinearLayout = view(context, model, takeOver, resume) { _, _ -> }

    /** [row] receives, for each tab, how to give its row a page title or take it away. */
    internal fun view(context: Context, model: DriveGroupPresentation, takeOver: () -> Unit, resume: (String) -> Unit,
                      row: (String, (String?) -> Unit) -> Unit): LinearLayout = LinearLayout(context).apply {
        val tones = DriveTones.of(context)
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply {
            text = context.getString(R.string.b50_activity)
            driveText(tones.text, 21f, DriveFace.BOLD)
            driveHeading()
        })
        model.rows.forEachIndexed { index, tab ->
            val private = tab.profile == DriveTabProfile.PRIVATE
            val soft = if (private) tones.violet else tones.mint
            if (index > 0 && !tab.selected && !model.rows[index - 1].selected) addView(context.driveRule(tones.hairline).apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = context.drivePx(62)
            })
            addView(DriveSentenceView(context, DriveSentenceLook(tones.text, tones.muted, restSp = 14.5f, gap = 3f,
                badge = DriveTone(soft.fill, soft.ink), badgeIcon = if (private) DriveIcon.PRIVATE else DriveIcon.PERSONAL,
                box = if (private) tones.violetBox else tones.slate, boxText = tab.number, boxSize = 39f)).apply {
                fun title(value: String?) = titled(tab.activityWords(value), tab.badge, DriveGroupRow.plainTitle(value), tab.state)
                title(null)
                row(tab.ref, ::title)
                setPadding(context.drivePx(10), context.drivePx(12), context.drivePx(10), context.drivePx(12))
                if (tab.selected) background = context.driveShape(soft.fill, 14)
            }, context.driveBelow(if (index == 0) 12 else 0))
        }
        addView(TextView(context).apply {
            text = context.getString(R.string.b50_switch_cancel)
            driveNote(DriveTone(tones.sunken, tones.muted), DriveIcon.CLOCK)
        }, context.driveBelow(14))
        addView(DriveRow(context, DriveRow.Kind.LEAD).apply {
            addView(DriveButton(context).apply {
                text = context.getString(R.string.b47c_take_over)
                look(tones, DriveButtonKind.OUTLINED)
                setOnClickListener { takeOver() }
            })
            model.rows.singleOrNull { it.selected }?.let { tab ->
                addView(DriveButton(context).apply {
                    text = context.getString(R.string.b50_resume_tab, tab.number)
                    look(tones, DriveButtonKind.PRIMARY)
                    setOnClickListener { resume(tab.ref) }
                })
            }
        }, context.driveBelow(18))
    }
}
