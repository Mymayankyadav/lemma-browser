// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.history.HistoryStore
import java.util.Date

/** In the viewport, leaving the actual address bar and workspace controls in place. */
internal class RestorePanel(
    context: Context,
    val recovery: CrashRestore,
    history: HistoryStore,
    onward: () -> Unit,
    clean: () -> Unit,
    find: () -> Unit,
) : ScrollView(context) {
    init {
        isFillViewport = true
        setBackgroundColor(LineFill.ground.of(context))
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val edge = context.lineDp(22)
            setPadding(edge, edge, edge, edge)
        }
        addView(body, MATCH_PARENT, WRAP_CONTENT)
        fun item(view: View, gap: Int = 0, full: Boolean = true) {
            body.addView(view, LinearLayout.LayoutParams(if (full) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT).apply {
                topMargin = context.lineDp(gap)
            })
        }
        // Two rows per contour keeps the five-wide path planner bounded, including a full tray.
        recovery.back.chunked(10).forEach { block ->
            item(ImageView(context).apply {
                setImageDrawable(LineGridDrawable(LineGrid(block), resources.displayMetrics.density,
                    LineFill.sea.of(context), LineWords.loopDot.of(context)))
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, full = false)
        }
        item(context.lineWords(summary(), LineTypes.page, balanced = true).apply { gravity = Gravity.CENTER }, 18)
        val whenClosed = recovery.ended?.let {
            context.getString(R.string.line_restore_when, DateFormat.getTimeFormat(context).format(Date(it)))
        } ?: context.getString(R.string.line_restore_older)
        item(context.lineWords(whenClosed, LineTypes.read, LineWords.quiet, balanced = true)
            .apply { gravity = Gravity.CENTER }, 8)

        val missing = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        item(missing, 14)
        fun showMissing(titles: Map<String, String>) {
            missing.removeAllViews()
            recovery.missing.values.forEach { id ->
                val title = titles[id]
                val explanation = context.getString(if (title == null) R.string.line_restore_long else R.string.line_restore_history)
                val row = LineRows.row(context, title?.takeUnless(String::isBlank) ?: context.getString(R.string.new_tab),
                    explanation, icon = Signs.drawable.line_icon_clock,
                    end = LineButtons.button(context, context.getString(R.string.line_restore_find), LineButtons.Style.NOTE, find))
                missing.addView(row, MATCH_PARENT, WRAP_CONTENT)
            }
        }
        showMissing(emptyMap())
        val ids = recovery.missing.values.filterNotNull()
        if (ids.isNotEmpty()) history.query({ visitsById(ids).associate { it.id to it.title } }) { result ->
            if (parent != null) result.getOrNull()?.let(::showMissing)
        }
        item(LineRows.row(context, context.getString(R.string.line_restore_private),
            context.getString(R.string.line_restore_means), icon = Signs.drawable.line_sign_private))
        item(LineButtons.button(context, context.getString(R.string.line_restore_go), onTap = onward), 18)
        item(LineButtons.button(context, context.getString(R.string.line_restore_clean), LineButtons.Style.SECOND, clean), 10)
    }

    private fun summary(): String {
        val numbers = resources.getStringArray(R.array.line_restore_counts)
        fun words(n: Int) = numbers.getOrNull(n) ?: n.toString()
        val back = recovery.back.count { it }
        val count = recovery.back.size
        return when {
            count == 1 -> context.getString(if (back == 1) R.string.line_restore_one else R.string.line_restore_missing_one)
            back == count -> context.getString(R.string.line_restore_all, words(count))
            back == 1 -> context.getString(R.string.line_restore_single, words(count))
            else -> context.getString(R.string.line_restore_some,
                words(back).replaceFirstChar { it.titlecase() }, words(count))
        }
    }
}
