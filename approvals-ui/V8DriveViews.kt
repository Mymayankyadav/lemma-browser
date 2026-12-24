// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import org.lemma.browser.approvals.look.LineEdge
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineAppearance
import org.lemma.browser.approvals.look.lineShape
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.agent.payment.PaymentPrompt
import org.lemma.browser.core.R

internal class V8DriveBand(
    val view: FrameLayout,
    val stop: Button,
    private val copy: LinearLayout,
    private val detail: TextView,
    private val refreshLine: ((DriveBandPresentation) -> Unit)? = null,
) {
    fun update(presentation: DriveBandPresentation) {
        refreshLine?.invoke(presentation)
        if (detail.text.toString() != presentation.detail) detail.text = presentation.detail
        if (copy.contentDescription != presentation.announcement) copy.contentDescription = presentation.announcement
    }
}

internal fun DriveChrome.createV8DriveBand(
    presentation: DriveBandPresentation,
    action: Button?,
    stopDescription: String,
    stop: () -> Unit,
): V8DriveBand {
    val tone = if (presentation.amber) palette.statusWarning
        else if (usesV12DrivePresentation) palette.selectionFg else palette.statusInfo
    val tint = if (presentation.amber) palette.statusWarningSubtle
        else if (usesV12DrivePresentation) palette.selectionSubtle else palette.statusInfoSubtle
    val row = horizontal().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
    }
    val indicator = if (usesV12DrivePresentation)
        label("✦", LemmaTokens.Type.subhead, tone, bold = true).apply { gravity = Gravity.CENTER }
    else DriveEye(context, tone)
    row.addView(indicator.apply {
        background = round(tint, LemmaTokens.Shape.round)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(8) })
    val copy = stack().apply {
        gravity = Gravity.CENTER_VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }
    copy.addView(label(presentation.title, LemmaTokens.Type.supporting, palette.textPrimary, bold = true).apply {
        includeFontPadding = false
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(match, wrap))
    val detail = label("", LemmaTokens.Type.caption, palette.textSecondary).apply {
        includeFontPadding = false
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.MIDDLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    copy.addView(detail, LinearLayout.LayoutParams(match, wrap))
    row.addView(copy, LinearLayout.LayoutParams(0, match, 1f).apply { marginEnd = dp(6) })
    action?.let { row.addView(it, bandButtonLayout()) }
    val stopButton = button("Stop", stopDescription, danger = true, press = stop)
    row.addView(stopButton, bandButtonLayout().apply { marginStart = dp(4) })
    val band = FrameLayout(context).apply {
        setBackgroundColor((if (presentation.amber) tint else palette.surfaceRaised).toInt())
        addView(row, FrameLayout.LayoutParams(match, match))
        addView(divider(), FrameLayout.LayoutParams(match, dp(1), Gravity.BOTTOM))
    }
    return V8DriveBand(band, stopButton, copy, detail).also { it.update(presentation) }
}

internal fun DriveChrome.createActivityCard(
    summary: String,
    steps: List<DriveActivityEntry>,
    expanded: Boolean,
    toggle: () -> Unit,
): Pair<LinearLayout, View> {
    val card = stack().apply {
        background = round(palette.surfaceRaised,
            if (usesV12DrivePresentation) LemmaTokens.Shape.radius4 else LemmaTokens.Shape.radius3, palette.borderSubtle)
    }
    val header = horizontal().apply {
        minimumHeight = dp(48)
        setPadding(dp(if (usesV12DrivePresentation) 16 else 12), dp(4), dp(if (usesV12DrivePresentation) 16 else 12), dp(4))
        gravity = Gravity.CENTER_VERTICAL
        contentDescription = "$summary. ${if (expanded) "Hide" else "Show"} What $questionClient saw"
        isFocusable = true
        setOnClickListener { toggle() }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    header.addView(label(summary,
        if (usesV12DrivePresentation) LemmaTokens.Type.body else LemmaTokens.Type.supporting, palette.textPrimary, bold = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(0, wrap, 1f))
    header.addView(DisclosureIcon(context, palette.textSecondary, expanded).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
    card.addView(header, LinearLayout.LayoutParams(match, wrap))
    if (expanded) {
        card.addView(divider(), LinearLayout.LayoutParams(match, dp(1)))
        card.addView(label("What $questionClient saw", LemmaTokens.Type.supporting, palette.textPrimary, bold = true).apply {
            setPadding(dp(12), dp(8), dp(12), 0)
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
        if (steps.isNotEmpty()) card.addView(activityList(steps), activityListLayout(steps.size))
    }
    return card to header
}

internal fun DriveChrome.createPaymentSheet(
    payment: PaymentPrompt,
    payee: String?,
    openCheckout: () -> Unit,
    retry: () -> Unit,
    giveBack: () -> Unit,
): LinearLayout = sheetBody().apply {
    addView(chip("Owner action", palette.statusWarning, palette.statusWarningSubtle))
    addView(sheetHeadline(payment.amount?.let { "Pay $it" } ?: "Pay in your UPI app"))
    addView(label(if (lineQuestions) "Only you can pay. Open your UPI app while $questionClient waits."
        else "Claude can't pay. Pay in your UPI app; Claude waits.",
        if (usesV12DrivePresentation) LemmaTokens.Type.body else LemmaTokens.Type.supporting, palette.textSecondary))
    val table = detailsTable().apply { id = R.id.b40_payment_details }
    fieldRow(table, "Payee", payee ?: "Shown in your UPI app")
    fieldRow(table, "Site", payment.site)
    addView(table, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(12) })
    addView(sheetNotice("Tap the site's UPI option to open your payment app."),
        LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(12) })
    if (payment.canRetry) {
        addView(button("Continue checkout", "Continue checkout", press = retry),
            LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(12) })
    }
    val checkout = button("Open UPI app", "Open UPI app from the checkout page", primary = true, press = openCheckout).apply {
        id = R.id.b40_open_upi
        isEnabled = !payment.canRetry
    }
    val resume = button("Give back", "Give back to $questionClient after your payment handover", press = giveBack)
    if (usesV12DrivePresentation) {
        addView(horizontal().apply {
            addView(resume, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(checkout, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = dp(8) })
        }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(16) })
    } else {
        addView(checkout, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(12) })
        addView(resume, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(8) })
    }
}

internal fun DriveChrome.createOrderConfirmation(
    order: DriveOrderConfirmation,
    task: String,
    activity: List<DriveActivityEntry>,
    open: () -> Unit,
): ScrollView = ScrollView(context).apply {
    if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = "Order confirmed"
    setBackgroundColor(palette.surfacePage.toInt())
    addView(sheetBody().apply {
        addView(sheetHeadline("Order confirmed"))
        val card = stack().apply {
            background = round(palette.surfaceRaised,
                if (usesV12DrivePresentation) LemmaTokens.Shape.radius4 else LemmaTokens.Shape.radius3, palette.borderSubtle)
            setPadding(dp(16), dp(if (usesV12DrivePresentation) 16 else 12), dp(16), dp(12))
            addView(chip("Confirmed", palette.statusSuccess, palette.statusSuccessSubtle))
            if (task.isNotBlank()) addView(heading(task).apply { setPadding(0, dp(8), 0, 0) })
            order.details().forEach { (name, value) -> fieldRow(this, name, value) }
            addView(button("Open order", "Open the merchant's order page", primary = true, press = open),
                LinearLayout.LayoutParams(if (usesV12DrivePresentation) match else wrap, wrap).apply { topMargin = dp(8) })
        }
        addView(card, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(8) })
        if (activity.isNotEmpty()) {
            addView(heading("What $questionClient saw").apply { setPadding(0, dp(20), 0, dp(8)) })
            addView(activityList(activity).apply {
                background = round(palette.surfaceRaised, LemmaTokens.Shape.radius3, palette.borderSubtle)
            }, activityListLayout(activity.size))
        }
    }, FrameLayout.LayoutParams(match, wrap))
}

/** v12 detail destinations: the existing host owns the routes and callbacks. */
internal fun DriveChrome.createDriveTasksPage(
    task: String, active: Boolean, waiting: Boolean, status: String, summary: String?,
    startTask: (() -> Unit)?, openCurrentTask: (() -> Unit)?,
): ScrollView = driveDetailPage("Drive tasks") {
    addView(label("Review tasks, decisions and outcomes.", LemmaTokens.Type.body, palette.textSecondary))
    startTask?.let { start ->
        addView(button("Start a task", "Start a task", primary = true, press = start), detailPageRow(16))
    }
    addView(heading("Active").apply { setPadding(0, dp(20), 0, dp(8)) })
    if (active && task.isNotBlank()) {
        addView(taskCard(task, status, summary, true, waiting, openCurrentTask), detailPageRow())
    } else {
        addView(sheetNotice("No active task"), detailPageRow())
    }
    addView(heading("Past tasks").apply { setPadding(0, dp(20), 0, dp(8)) })
    if (!active && task.isNotBlank()) {
        addView(taskCard(task, status, summary, false, false, openCurrentTask), detailPageRow())
    } else {
        // There is no historical task store in DriveChrome. Never invent a previous task.
        addView(sheetNotice("Past tasks are not available in this view"), detailPageRow())
    }
    addView(sheetNotice("Session scope and approvals are attached to the current task."), detailPageRow(16))
}

internal fun DriveChrome.createStoppedDrivePage(
    client: String, task: String, steps: List<DriveActivityEntry>,
    viewTasks: (() -> Unit)?, returnToPage: (() -> Unit)?,
): ScrollView = driveDetailPage("Drive session stopped") {
    addView(label("$client has stopped browsing. Review the activity from this session.",
        LemmaTokens.Type.body, palette.textSecondary))
    addView(stack().apply {
        background = round(palette.surfaceRaised, LemmaTokens.Shape.radius4, palette.borderSubtle)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        addView(chip("Stopped", palette.statusDanger, palette.statusDangerSubtle))
        addView(heading(task).apply { setPadding(0, dp(12), 0, dp(6)) })
        addView(label("No further actions will be taken in this session.",
            LemmaTokens.Type.body, palette.textSecondary))
        if (viewTasks != null || returnToPage != null) {
            addView(horizontal().apply {
                viewTasks?.let { addView(button("View Drive tasks", "View Drive tasks", primary = true, press = it),
                    LinearLayout.LayoutParams(0, wrap, 1f)) }
                returnToPage?.let { addView(button("Return to page", "Return to page", press = it),
                    LinearLayout.LayoutParams(0, wrap, 1f).apply { if (viewTasks != null) marginStart = dp(8) }) }
            }, detailPageRow(16))
        }
    }, detailPageRow(16))
    addView(heading("What $questionClient saw").apply { setPadding(0, dp(20), 0, dp(8)) })
    if (steps.isEmpty()) addView(sheetNotice("No activity yet"), detailPageRow())
    else addView(stack().apply {
        background = round(palette.surfaceRaised, LemmaTokens.Shape.radius4, palette.borderSubtle)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        steps.forEachIndexed { index, step ->
            if (index != 0) addView(divider(), LinearLayout.LayoutParams(match, dp(1)))
            addView(detailRow(if (lineQuestions) step.description else step.label, step.detail, fallback = "Applied").apply { minimumHeight = dp(48) })
            stepPicture(step)?.let { addView(it) }
        }
    }, detailPageRow())
}

private fun DriveChrome.driveDetailPage(title: String, content: LinearLayout.() -> Unit): ScrollView =
    ScrollView(context).apply {
        if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = title
        setBackgroundColor(palette.surfacePage.toInt())
        isFillViewport = true
        addView(sheetBody().apply {
            addView(sheetHeadline(title))
            content()
        }, FrameLayout.LayoutParams(match, wrap))
    }

private fun DriveChrome.taskCard(
    task: String, status: String, summary: String?, active: Boolean, waiting: Boolean, open: (() -> Unit)?,
): LinearLayout = horizontal().apply {
    gravity = Gravity.CENTER_VERTICAL
    background = round(palette.surfaceRaised, LemmaTokens.Shape.radius4, palette.borderSubtle)
    setPadding(dp(12), dp(12), dp(12), dp(12))
    minimumHeight = dp(48)
    addView(label("✦", LemmaTokens.Type.subhead, palette.selectionFg, bold = true).apply {
        gravity = Gravity.CENTER
        background = round(palette.selectionSubtle, LemmaTokens.Shape.radius3)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
    addView(stack().apply {
        addView(heading(task))
        addView(label(status, LemmaTokens.Type.supporting, palette.textSecondary))
        summary?.takeIf(String::isNotBlank)?.let {
            addView(label(it, LemmaTokens.Type.caption, palette.textSecondary))
        }
    }, LinearLayout.LayoutParams(0, wrap, 1f))
    addView(chip(
        when { waiting -> "Waiting"; active -> "Active"; else -> "Stopped" },
        when { waiting -> palette.statusWarning; active -> palette.selectionFg; else -> palette.statusDanger },
        when { waiting -> palette.statusWarningSubtle; active -> palette.selectionSubtle; else -> palette.statusDangerSubtle },
    ))
    open?.let {
        isFocusable = true
        setOnClickListener { _ -> it() }
    }
}

private fun DriveChrome.detailPageRow(top: Int = 0) =
    LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(top) }

internal fun DriveChrome.sheetBody() = stack().apply {
    setPadding(dp(16), dp(if (usesV12DrivePresentation) 16 else 12), dp(16), dp(if (usesV12DrivePresentation) 20 else 12))
}

internal fun DriveChrome.sheetHeadline(text: String) = heading(text).apply {
    if (lineQuestions) lineAppearance(LineTypes.sheet)
    else {
        textSize = if (usesV12DrivePresentation) LemmaTokens.Type.headline else 32f
        typeface = resources.getFont(R.font.lemma_drive_display_medium)
    }
    setPadding(0, dp(8), 0, dp(if (usesV12DrivePresentation) 12 else 6))
}

internal fun DriveChrome.detailsTable() = stack().apply {
    background = if (lineQuestions) context.lineShape(LineFill.tint, 18)
        else if (usesV12DrivePresentation) round(palette.surfaceRaised, LemmaTokens.Shape.radius3, palette.borderSubtle)
        else round(palette.surfaceMuted, LemmaTokens.Shape.radius2, palette.borderSubtle)
    setPadding(dp(12), dp(if (usesV12DrivePresentation) 8 else 4), dp(12), dp(if (usesV12DrivePresentation) 8 else 4))
}

internal fun DriveChrome.sheetNotice(text: String) = label(text, LemmaTokens.Type.supporting, palette.textSecondary).apply {
    setPadding(dp(12), dp(10), dp(12), dp(10))
    background = if (lineQuestions) context.lineShape(LineFill.marigoldPale, 16)
        else round(if (usesV12DrivePresentation) palette.selectionSubtle else palette.surfaceMuted, LemmaTokens.Shape.radius2)
}

internal fun DriveChrome.chip(text: String, foreground: Long, fill: Long) =
    label(text, LemmaTokens.Type.caption, foreground, bold = true).apply {
        setPadding(dp(if (usesV12DrivePresentation) 10 else 7), dp(4), dp(if (usesV12DrivePresentation) 10 else 7), dp(4))
        if (lineQuestions) {
            lineAppearance(LineTypes.chip, LineWords.words)
            background = context.lineShape(if (foreground == palette.statusWarning) LineFill.hibiscusPale else LineFill.tint, 16)
        } else background = round(fill, if (usesV12DrivePresentation) LemmaTokens.Shape.round else LemmaTokens.Shape.radius1)
        layoutParams = LinearLayout.LayoutParams(wrap, wrap)
    }

internal fun DriveChrome.divider() = View(context).apply {
    setBackgroundColor(if (lineQuestions) LineEdge.line.of(context) else palette.borderSubtle.toInt())
}

private fun DriveChrome.bandButtonLayout() = LinearLayout.LayoutParams(wrap, dp(48))

private fun DriveChrome.activityListLayout(size: Int) = LinearLayout.LayoutParams(match, dp(minOf(size, 4) * 44))

private fun DriveChrome.activityList(steps: List<DriveActivityEntry>) = ListView(context).apply {
    divider = null
    setPadding(dp(12), 0, dp(12), dp(8))
    adapter = object : BaseAdapter() {
        override fun getCount() = steps.size
        override fun getItem(position: Int) = steps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = false
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = getItem(position)
            val words = detailRow(row.description, row.detail, fallback = "Applied").apply {
                minimumHeight = dp(44)
                if (row.time != null && row.outcome == org.lemma.browser.agent.StepOutcome.BLOCKED) {
                    for (index in 0 until childCount) {
                        (getChildAt(index) as? TextView)?.lineAppearance(LineTypes.second, LineWords.alarmWords)
                    }
                }
            }
            val image = stepPicture(row) ?: return words
            return stack().apply { addView(words); addView(image) }
        }
    }
}

private const val match = FrameLayout.LayoutParams.MATCH_PARENT
private const val wrap = FrameLayout.LayoutParams.WRAP_CONTENT

private class DriveEye(context: Context, tint: Long) : View(context) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        strokeJoin = Paint.Join.ROUND
    }
    private val outline = Path().apply {
        moveTo(2f, 10f)
        cubicTo(6f, 3f, 14f, 3f, 18f, 10f)
        cubicTo(14f, 17f, 6f, 17f, 2f, 10f)
        close()
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height) * 0.63f
        canvas.save()
        canvas.translate((width - size) / 2, (height - size) / 2)
        canvas.scale(size / 20f, size / 20f)
        canvas.drawPath(outline, stroke)
        canvas.drawCircle(10f, 10f, 2.6f, stroke)
        canvas.restore()
    }
}

private class DisclosureIcon(context: Context, tint: Long, private val expanded: Boolean) : View(context) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint.toInt()
        strokeWidth = resources.displayMetrics.density * 1.6f
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val middle = height * 0.5f
        val rise = height * if (expanded) -0.13f else 0.13f
        canvas.drawLine(width * 0.3f, middle - rise, width * 0.5f, middle + rise, stroke)
        canvas.drawLine(width * 0.5f, middle + rise, width * 0.7f, middle - rise, stroke)
    }
}
