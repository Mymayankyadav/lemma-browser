// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Text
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
    @JvmOverloads
    fun view(
        context: Context,
        host: DriveTaskHost,
        pickFile: ((DriveTaskFile?) -> Unit) -> Unit,
        viewSettings: () -> Unit,
        stillOpen: () -> Boolean = { true },
        abandon: (DriveTaskRef) -> Unit = {},
        recipient: Assistant? = null,
        sheetHeading: Boolean = false,
        pickPart: ((String, String, () -> Boolean, (DriveTaskFile?) -> Unit) -> Unit)? = null,
        stageReviewed: ((DriveTaskRef, DriveTaskFile, () -> Boolean, (StagedFile?) -> Unit) -> Unit)? = null,
        created: (DriveTaskRef, List<StagedFile>, Int) -> Unit,
    ): ScrollView {
        val palette = V12Tokens.palette(context)
        val main = Handler(Looper.getMainLooper())
        val files = mutableListOf<DriveTaskFile>()
        var busy = false
        var picking = false
        var finished = false
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(16))
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        fun label(value: String, heading: Boolean = false) = TextView(context).apply {
            text = value
            if (BrowserChromePreferences(context).lineLook) lineAppearance(
                if (heading) LineTypes.section else LineTypes.read, if (heading) LineWords.words else LineWords.quiet)
            else v12Text(if (heading) palette.text else palette.muted, if (heading) 14f else 15f, if (heading) 600 else 400)
            setPadding(0, context.dp(8), 0, context.dp(4))
        }
        fun button(value: String, action: () -> Unit) = Button(context).apply {
            text = value
            isAllCaps = false
            minimumHeight = context.dp(48)
            if (BrowserChromePreferences(context).lineLook) lineControl()
            isSaveEnabled = false
            setOnClickListener { action() }
        }
        fun field(hintText: String) = (if (BrowserChromePreferences(context).lineLook) LineButtons.field(context, hintText) else EditText(context)).apply {
            hint = hintText
            contentDescription = hintText
            minLines = 2
            maxLines = 6
            isSaveEnabled = false
            if (!BrowserChromePreferences(context).lineLook) {
                setTextColor(palette.text)
                setHintTextColor(palette.muted)
            }
        }
        if (!sheetHeading) body.addView(label("New task", true))
        body.addView(label("TASK", true))
        val goal = field("What do you want to do?")
        body.addView(goal)
        val count = label("0 / 500")
        body.addView(count)
        val showTo = if (!BrowserChromePreferences(context).lineLook) "SHOW CLAUDE"
            else "SHOW " + (recipient ?: Assistant.OTHER).displayName(context).uppercase(java.util.Locale.ROOT)
        body.addView(label(showTo, true))
        body.addView(label("Research in chat · Public brief only"))
        val settings = button("View settings") { if (!busy && !finished) viewSettings() }
        body.addView(settings)
        val brief = field("Public brief (optional)")
        body.addView(brief)
        body.addView(label("TEMPORARY FILES", true))
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(rows)
        val status = label("")
        val reader = (recipient ?: Assistant.OTHER).displayName(context)
        var part: Button? = null
        lateinit var add: Button
        lateinit var create: Button
        fun draft() = DriveTaskDraft.fromGoal(goal.text.toString(), brief.text.toString())
        fun refresh() {
            val editable = !busy && !finished
            count.text = "${goal.text.toString().codePointCount(0, goal.length())} / 500"
            create.isEnabled = editable && !picking && draft() != null
            add.isEnabled = editable && !picking
            part?.isEnabled = editable && !picking && draft() != null
            settings.isEnabled = editable
            goal.isEnabled = editable
            brief.isEnabled = editable
            rows.removeAllViews()
            if (files.isNotEmpty() && stageReviewed != null) rows.addView(label("What leaves this phone", true))
            files.forEachIndexed { index, file ->
                rows.addView(label("${file.name} · ${file.size} bytes"))
                if (stageReviewed != null) {
                    rows.addView(label(if (file.access == FileAccess.MAIN_CAN_READ)
                        "$reader may read this file." else "Upload only. The assistant can’t read this file."))
                }
                rows.addView(button(file.access.label) {
                    if (!busy && !finished) {
                        files[index] = file.copy(access = if (file.access == FileAccess.UPLOAD_ONLY)
                            FileAccess.MAIN_CAN_READ else FileAccess.UPLOAD_ONLY)
                        refresh()
                    }
                }.apply { isEnabled = editable })
                rows.addView(button("Remove ${file.name}") {
                    if (!busy && !finished) {
                        files.removeAt(index)
                        refresh()
                    }
                }.apply { isEnabled = editable })
            }
        }
        add = button("Add file or photo") {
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
        body.addView(add)
        if (pickPart != null && stageReviewed != null) {
            part = button("Give part of a file") {
                val original = draft()
                if (original != null && !busy && !picking && !finished && stillOpen()) {
                    picking = true
                    refresh()
                    fun same() = picking && !busy && !finished && stillOpen() && draft() == original
                    pickPart(reader, original.title, ::same) { file ->
                        main.post {
                            if (same() && file != null) files.add(file)
                            picking = false
                            refresh()
                        }
                    }
                }
            }
            body.addView(part)
        }
        body.addView(label("Files expire in 24 hours. You decide what goes to each site."))
        body.addView(status)
        create = button("Create task") {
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
                                        val receive: (StagedFile?) -> Unit = { result ->
                                            main.post {
                                                if (!answered) {
                                                    answered = true
                                                    if (result == null) failed++ else staged.add(result)
                                                    stage(index + 1)
                                                }
                                            }
                                        }
                                        val current = {
                                            !answered && busy && !finished && files == selected && stillOpen()
                                        }
                                        if (stageReviewed != null) stageReviewed(task, file, current, receive)
                                        else host.stageFile(task, file.uri, file.access, receive)
                                    }
                                }
                                stage(0)
                            }
                        }
                    }
                }
            }
        }
        body.addView(create)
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
