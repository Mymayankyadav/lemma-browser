// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import android.view.Gravity
import android.view.View
import android.widget.Button
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.companion.description
import org.lemma.browser.shell.R
import org.lemma.browser.core.R as Signs
import android.widget.ScrollView
import org.lemma.browser.shell.companion.dp
import org.lemma.browser.shell.companion.driveTaskHeader
import java.time.Instant

/** Task content is independent of the currently selected Personal browser page. */
internal class DriveTaskPane(context: Context, private val binding: DriveTaskCompanionHost, private val available: () -> Boolean,
                             private val close: () -> Unit,
                             private val stop: (DriveTaskRef) -> Unit) : LinearLayout(context) {
    private val modern = BrowserChromePreferences(context).lineLook
    private val header = LinearLayout(context).apply { orientation = VERTICAL }
    private val contents = LinearLayout(context).apply { orientation = VERTICAL }
    private val title = LinearLayout(context).apply { orientation = VERTICAL }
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
            if (modern) addView(title)
            workflow?.let { addView(it) }
            addView(contents)
            addView(thread.cards)
            if (modern) addView(thread.composer)
        })
    }
    private var readerPages = emptyList<ReaderChoices>()
    private val pending = mutableMapOf<ReaderChoices, Any>()

    private fun choices(snapshot: DriveTaskSnapshot, now: Instant): List<ReaderChoices> {
        if (!modern || binding.setReader == null || !binding.enabled) return emptyList()
        val grants = binding.fileReaders?.invoke(snapshot) ?: return emptyList()
        return snapshot.files.mapNotNull { ReaderChoices.current(snapshot, it, grants, now) }
    }

    private fun changeReader(row: ReaderChoices, person: DriveParticipant, requested: Boolean, failed: () -> Unit) {
        val write = binding.setReader ?: return failed()
        val live = binding.snapshot()
        if (!available() || !hasWindowFocus() || !isAttachedToWindow || live == null ||
            !row.canChange(person, requested) || row !in choices(live, Instant.now()) || row in pending) {
            failed()
            return
        }
        val token = Any()
        pending[row] = token
        write(row.task, row.file, person.ref, requested) { result ->
            post {
                if (!pending.remove(row, token) || !available() || !isAttachedToWindow) return@post
                val updated = binding.snapshot() ?: return@post failed()
                if (updated.task != row.task || updated.sessionRef != row.session || updated.generation != row.generation) {
                    return@post failed()
                }
                val now = Instant.now()
                val after = choices(updated, now).singleOrNull { it.file == row.file && it.tab == row.tab }
                if (result != DecisionOutcome.ACCEPTED || after == null ||
                    (person.ref in after.allowed) != requested) failed()
                render(updated, now)
            }
        }
    }

    private var minute: Long? = null
    private var showingSources = false
    private var liveFiles: List<StagedFile> = emptyList()
    init {
        orientation = VERTICAL
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setPadding(context.dp(12), 0, context.dp(12), 0)
        addView(header)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        if (!modern) addView(thread.composer)
        else setBackgroundColor(LineFill.sheet.of(context))
    }

    /** Only the thread scrolls. Stop and Close stay reachable with a tall keyboard or a long task name. */
    private fun taskControls(snapshot: DriveTaskSnapshot): View {
        title.removeAllViews()
        title.addView(context.lineWords(snapshot.title, LineTypes.assistant))
        title.addView(context.lineWords(snapshot.state.description(), LineTypes.second, LineWords.quiet))
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), context.dp(6), context.dp(6), context.dp(6))
            background = context.lineShape(LineFill.marigold, 22)
            addView(context.lineIconButton(context.getText(Signs.string.line_back), Signs.drawable.line_icon_back,
                26, tint = LineWords.onGold, onTap = close))
            addView(context.lineWords(context.getText(R.string.line_task_title), LineTypes.section, LineWords.onGold),
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(context).apply {
                text = context.getText(R.string.companion_stop)
                lineControl()
                background = context.lineShape(LineFill.fieldButton, 26)
                lineAppearance(LineTypes.button, LineWords.buttonWords)
                setOnClickListener {
                    if (isEnabled && previous?.task == snapshot.task) {
                        isEnabled = false
                        stop(snapshot.task)
                    }
                }
            })
        }
    }

    fun render(snapshot: DriveTaskSnapshot, now: Instant) {
        val files = snapshot.files.filter { now < it.expiresAt }
        val bucket = now.epochSecond / 60
        val old = previous
        if (old == null || old.task != snapshot.task || old.title != snapshot.title || old.state != snapshot.state) {
            header.removeAllViews()
            header.addView(if (modern) taskControls(snapshot)
                else driveTaskHeader(context, snapshot.title, snapshot.state, snapshot.taskAction(stop)))
        }
        val metadata = snapshot.copy(files = files, events = emptyList(), participants = emptyList(), liveTabs = emptyList())
        val choices = choices(snapshot, now)
        val sources = modern && binding.enabled && binding.sourceList != null &&
            snapshot.liveTabs.lastOrNull()?.profile != org.lemma.browser.shell.profiles.TabProfileKind.PRIVATE
        if (old != metadata || minute != bucket || liveFiles != files || readerPages != choices || showingSources != sources) {
            contents.removeAllViews()
            snapshot.reports.forEach { contents.addView(ResearchReportCard.view(context, it)) }
            contents.addView(TaskFilesList.view(context, files, now))
            showingSources = sources
            if (sources) contents.addView(LineButtons.button(context, context.getText(R.string.line_task_files_sources),
                LineButtons.Style.SECOND, thread::sources))
            readerPages = choices
            choices.forEach { row ->
                contents.addView(TaskFilesList.readers(context, row, snapshot.assistant) { person, requested, failed ->
                    changeReader(row, person, requested, failed)
                })
            }
        }
        previous = metadata
        workflow?.refresh()
        thread.render(snapshot, now)
        minute = bucket
        liveFiles = files
    }

    fun clear(retire: Boolean = true) {
        previous = null
        showingSources = false
        readerPages = emptyList()
        pending.clear()
        minute = null
        liveFiles = emptyList()
        header.removeAllViews()
        title.removeAllViews()
        contents.removeAllViews()
        workflow?.clear()
        thread.clear(retire)
    }
}
