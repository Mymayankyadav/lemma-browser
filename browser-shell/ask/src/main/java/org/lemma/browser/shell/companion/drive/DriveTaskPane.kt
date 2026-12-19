// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.shell.companion.dp
import org.lemma.browser.shell.companion.driveTaskHeader
import java.time.Instant

/** Task content is independent of the currently selected Personal browser page. */
internal class DriveTaskPane(context: Context, binding: DriveTaskCompanionHost, available: () -> Boolean,
                             private val stop: (DriveTaskRef) -> Unit) : LinearLayout(context) {
    private val header = LinearLayout(context).apply { orientation = VERTICAL }
    private val contents = LinearLayout(context).apply { orientation = VERTICAL }
    private val thread = DriveThread(context, binding, available, stop)
    private var previous: DriveTaskSnapshot? = null
    private val workflow = binding.workflows?.let { link ->
        DriveWorkflowBar(context, link, includeHistory = true, available = available, scope = { owner ->
            val mounted = previous
            mounted != null && mounted.task.value == owner.taskId && mounted.sessionRef == owner.sessionRef &&
                mounted.generation == owner.generation
        })
    }
    private val scroll = ScrollView(context).apply {
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            workflow?.let { addView(it) }
            addView(contents)
            addView(thread.cards)
        })
    }
    private var minute: Long? = null
    private var liveFiles: List<StagedFile> = emptyList()
    init {
        orientation = VERTICAL
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setPadding(context.dp(12), 0, context.dp(12), 0)
        addView(header)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(thread.composer)
    }

    fun render(snapshot: DriveTaskSnapshot, now: Instant) {
        val files = snapshot.files.filter { now < it.expiresAt }
        val bucket = now.epochSecond / 60
        val old = previous
        if (old == null || old.task != snapshot.task || old.title != snapshot.title || old.state != snapshot.state) {
            header.removeAllViews()
            header.addView(driveTaskHeader(context, snapshot.title, snapshot.state, snapshot.taskAction(stop)))
        }
        val metadata = snapshot.copy(files = files, events = emptyList(), participants = emptyList(), liveTabs = emptyList())
        if (old != metadata || minute != bucket || liveFiles != files) {
            contents.removeAllViews()
            snapshot.reports.forEach { contents.addView(ResearchReportCard.view(context, it)) }
            contents.addView(TaskFilesList.view(context, files, now))
        }
        previous = metadata
        workflow?.refresh()
        thread.render(snapshot, now)
        minute = bucket
        liveFiles = files
    }

    fun clear(retire: Boolean = true) {
        previous = null
        minute = null
        liveFiles = emptyList()
        header.removeAllViews()
        contents.removeAllViews()
        workflow?.clear()
        thread.clear(retire)
    }
}
