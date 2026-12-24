// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.text.format.Formatter
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import java.text.NumberFormat

internal class FileChoices(
    private val activity: Activity,
    private val site: String,
    private val rules: FileRules,
    private val rows: List<AppFile>,
    private val phone: () -> Unit,
    private val scan: (() -> Unit)?,
    private val photo: (() -> Unit)?,
    private val give: (AppFile) -> Unit,
    private val cancel: () -> Unit,
) {
    private fun fit(file: AppFile) = rules.check(file.name, file.kind, file.size)
    private val pdf = rules.kinds.singleOrNull() in setOf("application/pdf", ".pdf")

    private fun prompt(): String? {
        val kinds = when {
            pdf -> activity.getString(R.string.line_upload_pdf)
            rules.kinds.isEmpty() || "*/*" in rules.kinds -> null
            rules.kinds == listOf("image/*") -> activity.getString(R.string.line_upload_picture)
            else -> rules.kinds.joinToString(", ") { it.take(64) }.take(160)
        }
        val size = rules.largest?.let {
            val units = if (it >= 1_000_000L) 1_000_000.0 else 1000.0
            val amount = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 6 }.format(it / units)
            amount + if (it >= 1_000_000L) " MB" else " KB"
        }
        return when {
            size != null && kinds != null -> activity.getString(R.string.line_upload_limit, kinds, size)
            size != null -> activity.getString(R.string.line_upload_limit_only, size)
            kinds != null -> activity.getString(R.string.line_upload_kind, kinds)
            else -> null
        }
    }

    fun sheet(): LineSheet = with(activity) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val ranked = rules.fittingFirst(rows, ::fit)
        var selected = ranked.firstOrNull { fit(it) == Fit.OK }
        val send = LineButtons.button(this, getString(R.string.line_upload_give)) { selected?.let(give) }
        send.isEnabled = selected != null
        if (selected == null) send.alpha = .45f
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun select(file: AppFile) {
            selected = file
            ranked.forEachIndexed { index, option ->
                list.getChildAt(index).apply {
                    isSelected = option === file
                    background = if (isSelected) lineShape(LineFill.chosen, 18) else null
                }
            }
        }
        ranked.forEach { file ->
            val image = file.kind.startsWith("image/")
            val match = fit(file)
            val detail = when (match) {
                Fit.OK -> getString(R.string.line_upload_ok, Formatter.formatShortFileSize(activity, file.size))
                Fit.TOO_LARGE -> getString(R.string.line_upload_large, Formatter.formatShortFileSize(activity, file.size))
                Fit.WRONG_KIND -> getString(if (pdf && image) R.string.line_upload_wrong_picture else R.string.line_upload_wrong)
                Fit.UNKNOWN -> getString(R.string.line_upload_unknown)
            }
            val row = LineRows.row(this, file.name, detail,
                if (image) Signs.drawable.line_icon_image else Signs.drawable.line_icon_file,
                onTap = if (match == Fit.OK) ({ select(file) }) else null)
            row.isEnabled = match == Fit.OK
            list.addView(row)
        }
        selected?.let(::select)
        body.addView(list)
        fun option(text: Int, action: () -> Unit) =
            LineButtons.button(activity, activity.getString(text), LineButtons.Style.SECOND, action)
        body.addView(LineButtons.pair(this, option(R.string.line_upload_local, phone),
            scan?.let { option(R.string.line_upload_scan, it) }))
        photo?.let { body.addView(option(R.string.browser_take_photo, it)) }
        body.addView(lineWords(getString(R.string.line_upload_explain, site), LineTypes.second, LineWords.quiet).apply {
            setPadding(0, lineDp(16), 0, lineDp(8))
        })
        LineSheet(this, getString(R.string.line_upload_heading), body, subtitle = prompt(),
            footer = LineButtons.pair(this, option(android.R.string.cancel, cancel), send))
    }
}
