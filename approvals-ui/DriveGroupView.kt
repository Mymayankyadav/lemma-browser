// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.core.R

/** All callbacks are native owner controls. The host must pause and rebind before changing selection. */
class DriveGroupView(context: Context, model: DriveGroupPresentation,
                     select: (String) -> Unit, openPrivate: () -> Unit, close: (String) -> Unit,
                     resume: (String) -> Unit, takeOver: () -> Unit, end: () -> Unit,
                     switchMode: ((String) -> Unit)? = null,
                     openPersonal: ((String) -> Unit)? = null) : ScrollView(context) {
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    private val tiles = mutableListOf<(Map<String, String?>) -> Unit>()
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    init {
        isSaveFromParentEnabled = false
        addView(body)
        body.addView(TextView(context).apply { text = model.heading; textSize = 20f })
        body.addView(TextView(context).apply { text = context.getString(R.string.b50_paused_inspect) })
        model.rows.forEach { row ->
            val personalAction = if (openPersonal != null &&
                row.profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE) Button(context).apply {
                text = "Open in Personal tab"
                isAllCaps = false
                visibility = GONE
                setOnClickListener { openPersonal(row.ref) }
            } else null
            body.addView(Button(context).apply {
                fun label(title: String?) = listOf(row.badge, title.orEmpty(), row.preview, row.state)
                    .filter(String::isNotEmpty).joinToString(" · ")
                text = label(null)
                isAllCaps = false
                minHeight = dp(56)
                setOnClickListener { select(row.ref) }
                if (personalAction != null) {
                    setOnLongClickListener {
                        personalAction.visibility = VISIBLE
                        personalAction.requestFocus()
                        true
                    }
                    contentDescription = "$text · Long press for Open in Personal tab"
                }
                tiles += { titles ->
                    text = label(titles[row.ref])
                    if (personalAction != null) contentDescription = "$text · Long press for Open in Personal tab"
                }
            })
            if (personalAction != null) body.addView(personalAction)
            if (row.selected && switchMode != null) body.addView(Button(context).apply {
                text = "Switch to " + if (row.profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE)
                    "Personal" else "Private"
                isAllCaps = false
                setOnClickListener { switchMode(row.ref) }
            })
            if (row.opener != null) {
                val parent = model.rows.firstOrNull { it.ref == row.opener }
                body.addView(TextView(context).apply {
                    text = context.getString(R.string.b50_opened_by, parent?.number ?: row.opener.removePrefix("t")) +
                        if (parent?.profile == row.profile) " · " + context.getString(
                            if (row.profile == org.lemma.browser.agent.tabs.DriveTabProfile.PRIVATE)
                                R.string.b50_same_temporary else R.string.b50_same_regular)
                        else ""
                })
                body.addView(TextView(context).apply { text = context.getString(R.string.b50_drive_paused) })
                if (parent != null) body.addView(Button(context).apply {
                    text = context.getString(R.string.b50_close_return, parent.number)
                    isAllCaps = false
                    setOnClickListener { close(row.ref) }
                })
            }
        }
        body.addView(Button(context).apply {
            text = context.getString(R.string.b50_new_private)
            contentDescription = "+ · $text"
            isAllCaps = false
            setOnClickListener { openPrivate() }
        })
        val activity = DriveTabActivity.view(context, model, takeOver, resume)
        tiles += { DriveTabActivity.titles(activity, model, it) }
        body.addView(activity)
        body.addView(Button(context).apply {
            text = context.getString(R.string.b50_end_drive)
            isAllCaps = false
            setOnClickListener { end() }
        })
        body.addView(View(context).apply { minimumHeight = dp(8) })
    }

    /** B60: replaces every page name by its Drive reference. A tab without one says its number, as a new view does. */
    fun titles(titles: Map<String, String?>) = tiles.forEach { it(titles) }
}
