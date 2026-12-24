// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineWords
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.companion.dp
import java.lang.ref.WeakReference

/** Compact native controls shared by the task thread and the Drive chrome. Never touches a browser session. */
class DriveWorkflowBar(
    context: Context,
    private val link: DriveWorkflowLink,
    private val includeHistory: Boolean = false,
    private val available: () -> Boolean = { true },
    private val scope: (WorkflowOwner) -> Boolean = { true },
) : LinearLayout(context) {
    private var shown: WorkflowStatus? = null
    private val checkStatus = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            refresh()
            postDelayed(this, 500)
        }
    }

    init {
        orientation = VERTICAL
        visibility = GONE
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(checkStatus)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(checkStatus)
        clear()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clear()
        refresh()
    }

    internal fun clear() {
        shown = null
        visibility = GONE
        removeAllViews()
    }

    fun refresh() {
        val status = if (available()) link.status()?.takeIf { scope(it.selection.owner) } else null
        if (status == null || status.run == null && !status.lostBinding && !includeHistory) {
            if (shown != null) clear()
            return
        }
        if (status === shown) return
        clear()
        shown = status
        visibility = VISIBLE
        val run = status.run
        if (run == null && status.lostBinding) {
            line("Run paused · Participant changed")
            return
        }
        if (run != null) {
            val phase = when (run.phase) {
                WorkflowPhase.RUNNING -> "Running"
                WorkflowPhase.WAITING -> "Waiting"
                WorkflowPhase.PAUSED -> "Paused"
                WorkflowPhase.STOPPED, WorkflowPhase.COMPLETED -> return clear()
            }
            val file = when (status.file) {
                WorkflowFileStatus.READY -> "File ready"
                WorkflowFileStatus.WAITING -> "Waiting for file"
                WorkflowFileStatus.REVOKED -> "File access revoked"
                WorkflowFileStatus.UNAVAILABLE -> "File unavailable"
                null -> null
            }
            val lost = if (status.lostBinding && status.file in listOf(null, WorkflowFileStatus.READY))
                "Tab binding lost" else null
            val modern = BrowserChromePreferences(context).lineLook
            val title = listOfNotNull(if (modern) null else "Run ${run.id}", run.stepLabel, phase, lost, file)
                .joinToString(" · ")
            line(title, heading = true).apply {
                accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
                contentDescription = title
            }
            if (modern) {
                val details = listOfNotNull(
                    status.routineName?.let { context.getString(R.string.line_routine_name, it) },
                    status.runNumber?.let { context.getString(R.string.line_routine_number, it) },
                    when (status.startedBy) {
                        WorkflowStartedBy.YOU -> context.getString(R.string.line_routine_by_owner)
                        null -> null
                    },
                )
                if (details.isNotEmpty()) {
                    addView(context.lineWords(details.joinToString(", "), LineTypes.second, LineWords.claudeWords).apply {
                        isSaveEnabled = false
                        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
                    })
                }
            }
            fun label(id: Int, previous: String) = if (modern) context.getString(id) else previous
            val actions = LinearLayout(context).apply { orientation = HORIZONTAL }
            // Keep Stop first so it is reachable even at the largest type size.
            actions.action(label(R.string.line_menu_stop, "Stop run"), status) { link.stop(status) }
            actions.action(label(R.string.line_routine_open, "Open run"), status) {
                val previous = WeakReference(rootView.findFocus())
                link.open(status) {
                    val focused = previous.get()
                    if (focused != null && focused.isAttachedToWindow && focused.isShown && focused.hasWindowFocus() &&
                        focused.rootView === rootView && available() && isAttachedToWindow && shown === status
                    ) focused.requestFocus()
                }
            }
            if (status.canResume) actions.action(label(R.string.line_routine_resume, "Resume on this tab"), status) { link.resume(status) }
            else if (run.phase != WorkflowPhase.PAUSED) actions.action(label(R.string.line_routine_pause, "Pause run"), status) { link.pause(status) }
            addView(HorizontalScrollView(context).apply {
                isSaveEnabled = false
                addView(actions)
            })
        }
        if (includeHistory && status.history.isNotEmpty()) history(status)
    }

    private fun current(status: WorkflowStatus) =
        isAttachedToWindow && isShown && hasWindowFocus() && available() && scope(status.selection.owner) && shown === status

    private fun LinearLayout.action(title: String, status: WorkflowStatus, invoke: () -> Unit) {
        control(title) {
            if (current(status)) {
                invoke()
                refresh()
            }
        }.apply { minimumHeight = context.dp(48) }
    }

    private fun history(status: WorkflowStatus) {
        val choices = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
        }
        val selected = mutableSetOf<String>()
        action("Create from history", status) {
            choices.visibility = if (choices.visibility == VISIBLE) GONE else VISIBLE
        }
        val boxes = status.history.mapIndexed { index, item ->
            val label = when (item.operation) {
                WorkflowOperation.OPEN_RESOURCE -> "Open resource"
                WorkflowOperation.READ_VALUE -> "Read selected value"
                WorkflowOperation.WAIT -> "Wait for content"
                WorkflowOperation.SAVE_RESULT -> "Save result · Review required"
            }
            CheckBox(context).apply {
                isSaveEnabled = false
                minimumHeight = context.dp(48)
                text = "${index + 1}. $label"
                v12Text(V12Tokens.palette(context).text, 15f, 400)
                choices.addView(this)
            }
        }
        val draft = choices.control("Draft routine") {
            if (current(status) && link.draft(status, selected)) {
                boxes.forEach { it.isChecked = false }
                choices.visibility = GONE
            }
            refresh()
        }.apply {
            minimumHeight = context.dp(48)
            isEnabled = false
        }
        boxes.forEachIndexed { index, box ->
            box.setOnCheckedChangeListener { _, checked ->
                val id = status.history[index].id
                if (checked) selected.add(id) else selected.remove(id)
                draft.isEnabled = selected.isNotEmpty()
            }
        }
        addView(choices)
    }
}
