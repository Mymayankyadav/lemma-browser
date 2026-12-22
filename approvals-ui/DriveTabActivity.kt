// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.R

object DriveTabActivity {
    private fun line(row: DriveGroupRow, title: String?) = listOfNotNull(row.badge, title, row.state).joinToString(" · ")

    internal fun titles(view: LinearLayout, model: DriveGroupPresentation, titles: Map<String, String?>) =
        model.rows.forEachIndexed { index, row -> (view.getChildAt(index + 1) as TextView).text = line(row, titles[row.ref]) }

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
