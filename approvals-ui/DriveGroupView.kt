// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.core.R
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.approvals.look.*

/** All callbacks are native owner controls. The host must pause and rebind before changing selection. */
class DriveGroupView @JvmOverloads constructor(context: Context, model: DriveGroupPresentation,
                     select: (String) -> Unit, openPrivate: () -> Unit, close: (String) -> Unit,
                     resume: (String) -> Unit, takeOver: () -> Unit, end: () -> Unit,
                     switchMode: ((String) -> Unit)? = null,
                     openPersonal: ((String) -> Unit)? = null, taskChat: (() -> Unit)? = null,
    stop: (() -> Unit)? = null, stopDescription: String = "") : LinearLayout(context) {

    internal var stopControl: Button? = null
        private set
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    private val tiles = mutableListOf<(Map<String, String?>) -> Unit>()
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    init {
        isSaveFromParentEnabled = false
        orientation = VERTICAL
        if (taskChat != null) {
            lineGroup(model, select, openPrivate, close, resume, takeOver, end, switchMode, openPersonal,
                taskChat, stop, stopDescription)
        } else {
            addView(ScrollView(context).apply { addView(body) }, LayoutParams(-1, -1))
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
    }

    private fun lineGroup(model: DriveGroupPresentation, select: (String) -> Unit, openPrivate: () -> Unit,
                          close: (String) -> Unit, resume: (String) -> Unit, takeOver: () -> Unit, end: () -> Unit,
                          switchMode: ((String) -> Unit)?, openPersonal: ((String) -> Unit)?, taskChat: () -> Unit,
                          stop: (() -> Unit)?, stopDescription: String) {
        setBackgroundColor(LineFill.ground.of(context))

        fun button(label: String, press: () -> Unit) = Button(context).apply {
            lineDriveControl(label)
            setOnClickListener { press() }
        }
        val fixed = LinearLayout(context).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(button(context.getString(R.string.b59_new_private_short), openPrivate), LayoutParams(0, -2, 1f))
            if (stop != null) {
                val action = button(context.getString(R.string.b59_stop), stop).apply {
                    contentDescription = stopDescription
                    background = context.lineShape(LineFill.fieldButton, 26)
                    lineAppearance(LineTypes.button, LineWords.buttonWords)
                }
                stopControl = action
                addView(action, LayoutParams(if (context.lineLarge) dp(118) else dp(84), -2).apply { marginStart = dp(10) })
            }
        }
        addView(fixed, LayoutParams(-1, -2))
        addView(ScrollView(context).apply { addView(body) }, LayoutParams(-1, 0, 1f))

        fun append(child: View) {
            body.addView(child, LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        fun words(value: String) = append(context.lineWords(value, LineTypes.read))
        append(context.lineWords(model.heading, LineTypes.sheet))
        words(context.getString(R.string.b50_paused_inspect))
        for (row in model.rows) {
            val tile = DriveTabTile(context, row)
            tile.setOnClickListener { select(row.ref) }
            append(tile)
            if (row.profile == DriveTabProfile.PRIVATE && openPersonal != null) {
                val reveal = button("Open in Personal tab") { openPersonal(row.ref) }
                reveal.visibility = GONE
                tile.setOnLongClickListener {
                    reveal.visibility = VISIBLE
                    reveal.requestFocus()
                    true
                }
                append(reveal)
            }
            tiles += { titles -> tile.title(titles[row.ref]) }
            if (model.rows.size > 1) append(button(context.getString(R.string.b59_close_tab, row.badge)) {
                close(row.ref)
            })
        }
        for (row in model.rows) {
            val switch = switchMode?.takeIf { row.selected }
            if (switch == null && row.opener == null) continue
            words(row.badge)
            val privateTab = row.profile == DriveTabProfile.PRIVATE
            if (switch != null) append(button(if (privateTab) "Switch to Personal" else "Switch to Private") {
                switch(row.ref)
            })
            if (row.opener != null) {
                val parent = model.rows.firstOrNull { it.ref == row.opener }
                words(context.getString(R.string.b50_opened_by, parent?.number ?: row.opener.removePrefix("t")) +
                    if (parent?.profile == row.profile) " · " + context.getString(
                        if (privateTab) R.string.b50_same_temporary else R.string.b50_same_regular) else "")
                words(context.getString(R.string.b50_drive_paused))
                if (parent != null) append(button(context.getString(R.string.b50_close_return, parent.number)) { close(row.ref) })
            }
        }
        append(button(context.getString(R.string.b59_task_chat), taskChat))
        append(button(context.getString(R.string.b50_new_private), openPrivate))
        append(DriveTabActivity.lineView(context, model, takeOver, resume) { tiles += it })
        append(button(context.getString(R.string.b50_end_drive), end))
    }

    /** B60: replaces every page name by its Drive reference. A tab without one says its number, as a new view does. */
    fun titles(titles: Map<String, String?>) = tiles.forEach { it(titles) }
}
