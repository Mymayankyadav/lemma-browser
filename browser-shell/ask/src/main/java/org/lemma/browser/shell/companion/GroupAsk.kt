// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ReadingTarget

/** The list contains only Personal display records, never page contents or another profile's title. */
internal class GroupAsk(pages: List<ReadingTarget>) {
    private val remaining = pages.filter { it.personal }.toMutableList()
    val privateCount = pages.count { !it.personal }
    val named: List<ReadingTarget> get() = remaining.toList()
    val chosen: List<ReadingTarget> get() = remaining.take(LIMIT)
    private var used = false

    init { require(remaining.distinctBy { it.handle }.size == remaining.size) }

    fun leaveOut(page: ReadingTarget): Boolean = !used && page in chosen && remaining.remove(page)

    /** The exact ordered display list is a one-use receipt. It cannot be extended after the tap. */
    fun take(words: String, displayed: List<ReadingTarget>): List<ReadingTarget>? {
        if (used || !validQuestion(words) || displayed.size !in 1..LIMIT || displayed != chosen ||
            displayed.any { !it.personal || it.title.isBlank() || webUri(it.address) == null }) return null
        used = true
        return displayed.toList()
    }

    companion object { const val LIMIT = 5 }
}

private val groups = listOf(LineFill.chartSea, LineFill.chartNeel, LineFill.chartBrick,
    LineFill.chartLeaf, LineFill.chartStone)

/** A number is shown only for an actual page in the submitted question. */
internal fun groupNumber(context: android.content.Context, number: Int, allowed: Boolean = true) =
    context.lineWords(number.toString(), LineTypes.section, if (allowed) LineWords.buttonWords else LineWords.quiet).apply {
        gravity = Gravity.CENTER
        background = if (allowed) context.lineShape(groups[number - 1], 22)
            else context.lineShape(null, 22, LineWords.quiet)
    }

internal fun Activity.groupQuestion(
    ask: GroupAsk, assistant: Assistant, send: (String, List<ReadingTarget>) -> Unit,
): LineSheet {
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val writer = LineBar(this)
    writer.editor.isSaveEnabled = false
    val name = assistant.displayName(this, true)
    val sheet = LineSheet(this, getText(R.string.line_group_ask), list,
        getString(R.string.line_group_no_press, name), footer = writer)
    sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    fun render() {
        list.removeAllViews()
        val displayed = ask.chosen
        val words = resources.getStringArray(R.array.line_group_counts)[displayed.size]
        val overflow = ask.named.size > GroupAsk.LIMIT
        sheet.replaceTitle(if (overflow) getString(R.string.line_group_five)
            else getString(R.string.line_group_all, words))
        ask.named.forEachIndexed { index, page ->
            val allowed = index < GroupAsk.LIMIT
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = lineDp(65)
                setPadding(0, lineDp(8), 0, lineDp(8))
            }
            row.addView(groupNumber(this, index + 1, allowed), lineDp(44), lineDp(44))
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(lineDp(14), 0, 0, 0)
                addView(lineWords(page.title, LineTypes.row, if (allowed) LineWords.words else LineWords.quiet))
                addView(lineWords(if (allowed) webUri(page.address)?.host.orEmpty()
                    else getString(R.string.line_group_limit), LineTypes.second, LineWords.quiet))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (allowed) row.addView(lineIconButton(getString(R.string.line_group_out, page.title), Signs.drawable.line_icon_close) {
                if (sheet.acceptingInput && ask.leaveOut(page)) render()
            })
            list.addView(row, MATCH_PARENT, WRAP_CONTENT)
        }
        if (ask.privateCount > 0) {
            val message = if (ask.privateCount == 1) getString(R.string.line_group_private_one, name)
                else getString(R.string.line_group_private_many, ask.privateCount, name)
            list.addView(lineWords(message, LineTypes.second, LineWords.privateWords).apply {
                background = lineShape(LineFill.privateRaised, 20)
                setPadding(lineDp(16), lineDp(12), lineDp(16), lineDp(12))
            })
        }
        val hint = getString(if (overflow) R.string.line_group_these else R.string.line_group_ask_app, name, words)
        writer.bind(LineBar.Model(mode = LineBar.Mode.BUBBLE, assistant = assistant, hint = hint,
            typed = { writer.submission(getText(R.string.companion_send), displayed.isNotEmpty() && validQuestion(it)) },
            submit = { question ->
                if (sheet.acceptingInput) ask.take(question, displayed)?.let { confirmed ->
                    sheet.dismissImmediately()
                    send(question, confirmed)
                }
            }), writer.editor.text.toString())
        writer.submission(getText(R.string.companion_send), displayed.isNotEmpty() && validQuestion(writer.editor.text.toString()))
    }
    render()
    return sheet
}

/** Deliberately no navigation, input, scroll, screenshot or tab-selection operation. */
internal class GroupDocument(
    val tab: CompanionTab, val current: () -> Boolean,
    val readText: () -> java.util.concurrent.CompletableFuture<CaptureDraft>,
)

internal class GroupSend : AutoCloseable {
    private var closed = false
    private var started = false
    private var responded = false
    private var permit: CompanionGroupReadPermit? = null
    var remove: () -> Unit = {}

    fun start(
        page: CompanionTab, attachment: CompanionAttachment, topic: Long, question: String, documents: List<GroupDocument>,
        authorize: (String, List<CompanionTab>, (CompanionGroupReadPermit?) -> Unit) -> Unit,
        sender: CompanionSender, main: java.util.concurrent.Executor, visible: () -> Boolean,
        finish: (CompanionAnswerRoute?) -> Unit,
    ) {
        val targets = documents.map { it.tab }
        fun current() = !closed && visible() && documents.all { it.current() }
        if (started || !current() || !validQuestion(question) || targets.size !in 1..GroupAsk.LIMIT ||
            targets.any { it.group != page.group } || targets.distinctBy { it.id }.size != targets.size) return finish(null)
        started = true
        runCatching { authorize(page.id, targets.toList()) { grant ->
            main.execute {
                if (closed || responded) {
                    if (grant !== permit) grant?.close()
                    return@execute
                }
                responded = true
                permit = grant
                fun allowed() = current() && grant != null && runCatching { grant.current() }.getOrDefault(false)
                if (!allowed()) return@execute finish(null)
                var chain = java.util.concurrent.CompletableFuture.completedFuture(emptyList<CaptureDraft>())
                for ((index, doc) in documents.withIndex()) {
                    chain = chain.thenComposeAsync({ collected ->
                        check(allowed())
                        doc.readText().thenApply { capture ->
                            check(allowed() && capture.page == doc.tab && capture.kind == CaptureKind.PAGE &&
                                capture.jpeg == null && capture.video == null && capture.drawing == null)
                            // Only the page map has removed protected words from the title.
                            collected + capture.copy(safeTitle = "${index + 1}. ${capture.safeTitle}".trimEnd())
                        }
                    }, main)
                }
                chain.thenComposeAsync({ drafts ->
                    check(allowed())
                    var confirmed: CompanionAnswerRoute? = null
                    sender.send(page, question, drafts, attachment, PageLabel("", ""), { uploaded ->
                        val source = uploaded.flatMap { item -> item.elementIds.map { it to item.draft.page } }
                            .groupBy { it.first }.mapNotNull { (id, rows) ->
                                rows.map { it.second }.distinct().singleOrNull()?.let { id to it }
                            }.toMap()
                        confirmed = CompanionAnswerRoute(topic, page, source, targets, numbered = true)
                    }, ::allowed).thenApply { result -> confirmed.takeIf { result == SendResult.Live } }
                }, main).whenCompleteAsync({ route, _ -> if (!closed) finish(route?.takeIf { allowed() }) }, main)
            }
        } }.onFailure { finish(null) }
    }

    override fun close() {
        if (closed) return
        closed = true
        remove()
        permit?.close()
        permit = null
    }
}

/** A number comes from a verified reference into a named capture, never from the order of returned text. */
internal fun groupSentences(
    answer: CompanionSay, sources: Map<String, CompanionTab>, sent: List<CompanionTab>,
): List<Pair<Int, String>> {
    val lines = answer.text.lines().filter(String::isNotBlank)
    if (lines.isEmpty() || lines.size != answer.references.size || sent.size !in 1..GroupAsk.LIMIT) return emptyList()
    return lines.mapIndexed { index, line ->
        val reference = answer.references[index]
        val source = sources[reference.elementId] ?: return emptyList()
        val position = sent.indexOf(source)
        if (position < 0 || reference.number != position + 1) return emptyList()
        reference.number to line
    }
}
