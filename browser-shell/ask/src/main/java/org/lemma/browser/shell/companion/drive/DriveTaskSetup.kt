// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.approvals.DriveButton
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveRow
import org.lemma.browser.approvals.DriveSentenceLook
import org.lemma.browser.approvals.DriveSentenceView
import org.lemma.browser.approvals.DriveTone
import org.lemma.browser.approvals.driveBelow
import org.lemma.browser.approvals.driveHeading
import org.lemma.browser.approvals.driveNote
import org.lemma.browser.approvals.driveText
import org.lemma.browser.shell.companion.dp

const val DRIVE_GOAL_LIMIT = 500
private const val TITLE_LIMIT = 80

private fun validText(value: String, limit: Int): Boolean =
    value.codePointCount(0, value.length) <= limit &&
        value.none { it.isISOControl() && it !in "\n\r\t" || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

/** Only the task goal and optional public brief are sent when creating a planning task.
 * Local URIs are passed individually to stageFile, never included in this draft.
 */
data class DriveTaskDraft(val title: String, val goal: String, val publicBrief: String? = null) {
    init {
        require(title.isNotBlank() && validText(title, TITLE_LIMIT))
        require(goal.isNotBlank() && validText(goal, DRIVE_GOAL_LIMIT))
        require(publicBrief == null || publicBrief.isNotBlank() && validText(publicBrief, DRIVE_GOAL_LIMIT))
    }

    companion object {
        fun fromGoal(goal: String, publicBrief: String = ""): DriveTaskDraft? {
            val clean = goal.trim()
            val brief = publicBrief.trim()
            if (clean.isEmpty() || !validText(goal, DRIVE_GOAL_LIMIT) || !validText(publicBrief, DRIVE_GOAL_LIMIT)) return null
            val title = clean.replace(Regex("\\s+"), " ")
            val end = title.offsetByCodePoints(0, minOf(TITLE_LIMIT, title.codePointCount(0, title.length)))
            return DriveTaskDraft(title.substring(0, end), clean, brief.ifBlank { null })
        }
    }
}

/** The New task sheet stays open under the file picker it opened, for one trip away and back.
 * It grants nothing: every task and Drive check still asks whether the owner is here.
 */
internal class SetupPicker {
    private enum class Stage { NONE, ASKED, AWAY, BACK }
    private var stage = Stage.NONE

    fun ask() { stage = Stage.ASKED }

    /** An answer before the owner left means that no picker covers the sheet. */
    fun answered() { if (stage == Stage.ASKED) stage = Stage.NONE }

    fun returned() { if (stage != Stage.ASKED) stage = Stage.NONE }

    /** Called while the owner cannot see the sheet. A resumed activity can still wait for its window. [ended] is a
     * locked device, a closing browser, a bubble or picture-in-picture, which close the sheet even under the picker.
     */
    fun covers(resumed: Boolean, ended: Boolean): Boolean {
        stage = when {
            ended -> Stage.NONE
            stage == Stage.ASKED && !resumed -> Stage.AWAY
            stage == Stage.AWAY -> if (resumed) Stage.BACK else Stage.AWAY
            stage == Stage.BACK && resumed -> Stage.BACK
            else -> Stage.NONE
        }
        return stage != Stage.NONE
    }
}

/** Native, opt-in task preparation. File selection and research settings remain host-owned.
 * No file is staged, and no task is created, until the explicit Create task press.
 */
object DriveTaskSetup {
    fun view(
        context: Context,
        host: DriveTaskHost,
        pickFile: ((DriveTaskFile?) -> Unit) -> Unit,
        viewSettings: () -> Unit,
        stillOpen: () -> Boolean = { true },
        abandon: (DriveTaskRef) -> Unit = {},
        created: (DriveTaskRef, List<StagedFile>, Int) -> Unit,
    ): ScrollView {
        val tones = cardTones(context)
        val main = Handler(Looper.getMainLooper())
        val files = mutableListOf<DriveTaskFile>()
        var busy = false
        var picking = false
        var finished = false
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(4), context.dp(20), context.dp(20))
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        fun label(value: String, heading: Boolean = false) = TextView(context).apply {
            text = value
            driveText(tones.muted, if (heading) 13.5f else 14.5f, if (heading) DriveFace.BOLD else DriveFace.BODY)
            if (heading) driveHeading()
            setPadding(0, context.dp(if (heading) 18 else 6), 0, context.dp(if (heading) 9 else 0))
        }
        fun button(value: String, kind: DriveButtonKind, icon: DriveIcon? = null, action: () -> Unit) = DriveButton(context).apply {
            text = value
            look(tones, kind, icon)
            isSaveEnabled = false
            setOnClickListener { action() }
        }
        fun row(value: String, icon: DriveIcon, tone: DriveTone) = DriveSentenceView(context, DriveSentenceLook(tones.text, tones.muted,
            box = tone, boxIcon = icon, boxSize = 40f)).apply { text = value }
        fun field(hintText: String) = EditText(context).apply {
            hint = hintText
            contentDescription = hintText
            minLines = 2
            maxLines = 6
            isSaveEnabled = false
            gravity = android.view.Gravity.TOP
            taskField(tones, 16)
        }
        body.addView(label("New task").apply { setPadding(0, 0, 0, 0) })
        body.addView(label("TASK", true))
        val goal = field("What do you want to do?")
        body.addView(goal)
        val count = label("0 / 500").apply { gravity = android.view.Gravity.END }
        body.addView(count)
        body.addView(label("SHOW CLAUDE", true))
        val settings = button("View settings", DriveButtonKind.QUIET) { if (!busy && !finished) viewSettings() }.apply { compact() }
        body.addView(DriveRow(context, DriveRow.Kind.SPREAD).apply {
            isSaveFromParentEnabled = false
            addView(row("Research in chat · Public brief only", DriveIcon.SPARK, DriveTone(tones.sunken, tones.muted)))
            addView(settings)
        })
        val brief = field("Public brief (optional)")
        body.addView(brief, context.driveBelow(10))
        body.addView(label("TEMPORARY FILES", true))
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(rows)
        val status = label("")
        lateinit var add: Button
        lateinit var create: Button
        fun draft() = DriveTaskDraft.fromGoal(goal.text.toString(), brief.text.toString())
        fun refresh() {
            val editable = !busy && !finished
            count.text = "${goal.text.toString().codePointCount(0, goal.length())} / 500"
            create.isEnabled = editable && !picking && draft() != null
            add.isEnabled = editable && !picking
            settings.isEnabled = editable
            goal.isEnabled = editable
            brief.isEnabled = editable
            rows.removeAllViews()
            files.forEachIndexed { index, file ->
                val upload = file.access == FileAccess.UPLOAD_ONLY
                rows.addView(row("${file.name} · ${file.size} bytes", if (upload) DriveIcon.LOCK else DriveIcon.FILE,
                    if (upload) DriveTone(tones.berry.fill, tones.berry.ink) else tones.info), context.driveBelow(if (index == 0) 2 else 16))
                val actions = DriveRow(context, DriveRow.Kind.EQUAL).apply { isSaveFromParentEnabled = false }
                rows.addView(actions, context.driveBelow(8))
                actions.addView(button(file.access.label, DriveButtonKind.OUTLINED) {
                    if (!busy && !finished) {
                        files[index] = file.copy(access = if (file.access == FileAccess.UPLOAD_ONLY)
                            FileAccess.MAIN_CAN_READ else FileAccess.UPLOAD_ONLY)
                        refresh()
                    }
                }.apply { narrow(); isEnabled = editable })
                actions.addView(button("Remove ${file.name}", DriveButtonKind.DANGER) {
                    if (!busy && !finished) {
                        files.removeAt(index)
                        refresh()
                    }
                }.apply { narrow(); isEnabled = editable })
            }
        }
        add = button("Add file or photo", DriveButtonKind.SOFT, DriveIcon.PLUS) {
            if (!busy && !picking && !finished) {
                picking = true
                refresh()
                pickFile { file ->
                    main.post {
                        if (picking && !busy && !finished) {
                            picking = false
                            if (file != null) files.add(file)
                            refresh()
                        }
                    }
                }
            }
        }
        body.addView(add, context.driveBelow(12))
        body.addView(label("Files expire in 24 hours. You decide what goes to each site.")
            .apply { driveNote(DriveTone(tones.sunken, tones.muted), DriveIcon.CLOCK) }, context.driveBelow(16))
        body.addView(status)
        create = button("Create task", DriveButtonKind.PRIMARY) {
            val value = draft()
            if (!busy && !picking && !finished && value != null && stillOpen()) {
                busy = true
                val selected = files.toList()
                status.text = "Creating task…"
                refresh()
                var createAnswered = false
                host.createTask(value) { task ->
                    main.post {
                        if (!createAnswered) {
                            createAnswered = true
                            if (task == null) {
                                busy = false
                                status.text = "Task not created."
                                refresh()
                            } else if (!stillOpen()) {
                                abandon(task)
                            } else {
                                val staged = mutableListOf<StagedFile>()
                                var failed = 0
                                fun stage(index: Int) {
                                    if (!stillOpen()) {
                                        abandon(task)
                                    } else if (index == selected.size) {
                                        finished = true
                                        busy = false
                                        files.clear()
                                        goal.setText("")
                                        brief.setText("")
                                        status.text = if (failed == 0) "Task created." else "Task created. $failed file(s) not staged."
                                        refresh()
                                        created(task, staged.toList(), failed)
                                    } else {
                                        val file = selected[index]
                                        var answered = false
                                        host.stageFile(task, file.uri, file.access) { result ->
                                            main.post {
                                                if (!answered) {
                                                    answered = true
                                                    if (result == null) failed++ else staged.add(result)
                                                    stage(index + 1)
                                                }
                                            }
                                        }
                                    }
                                }
                                stage(0)
                            }
                        }
                    }
                }
            }
        }
        body.addView(create, context.driveBelow(6))
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
            override fun afterTextChanged(s: Editable?) = Unit
        }
        goal.addTextChangedListener(watcher)
        brief.addTextChangedListener(watcher)
        refresh()
        return ScrollView(context).apply {
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            addView(body)
        }
    }
}
