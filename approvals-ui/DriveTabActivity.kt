// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.R
import org.lemma.browser.approvals.look.*

object DriveTabActivity {
    private fun line(row: DriveGroupRow, title: String?) = listOfNotNull(row.badge, title, row.state).joinToString(" · ")

    internal fun titles(view: LinearLayout, model: DriveGroupPresentation, titles: Map<String, String?>) =
        model.rows.forEachIndexed { index, row -> (view.getChildAt(index + 1) as TextView).text = line(row, titles[row.ref]) }

    internal fun lineView(context: Context, model: DriveGroupPresentation,
                          takeOver: () -> Unit, resume: (String) -> Unit,
                          onTitles: ((Map<String, String?>) -> Unit) -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(context.lineWords(context.getText(R.string.b50_activity), LineTypes.section))
        for (row in model.rows) {
            val sentence = context.lineWords(row.activityWords(), LineTypes.read).apply { isSaveEnabled = false }
            addView(sentence)
            onTitles { latest -> sentence.text = row.activityWords(latest[row.ref]) }
        }
        addView(context.lineWords(context.getText(R.string.b50_switch_cancel), LineTypes.second, LineWords.quiet))
        addView(Button(context).apply {
            lineDriveControl(context.getString(R.string.b47c_take_over))
            setOnClickListener { takeOver() }
        })
        model.rows.singleOrNull { it.selected }?.let { row ->
            addView(Button(context).apply {
                lineDriveControl(context.getString(R.string.b50_resume_tab, row.number))
                setOnClickListener { resume(row.ref) }
            })
        }
    }

    fun view(context: Context, model: DriveGroupPresentation, takeOver: () -> Unit,
             resume: (String) -> Unit): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply { text = context.getString(R.string.b50_activity); textSize = 18f })
        model.rows.forEach { row -> addView(TextView(context).apply { text = line(row, null) }) }
        addView(TextView(context).apply { text = context.getString(R.string.b50_switch_cancel) })
        model.rows.singleOrNull { it.selected }?.let { row ->
            addView(Button(context).apply {
                text = context.getString(R.string.b50_resume_tab, row.number)
                isAllCaps = false
                setOnClickListener { resume(row.ref) }
            })
        }
        addView(Button(context).apply {
            text = context.getString(R.string.b47c_take_over)
            isAllCaps = false
            setOnClickListener { takeOver() }
        })
    }
}
