// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R
import kotlin.math.abs

@Suppress("DEPRECATION")
class LineTargetTest : InstrumentationTestCase() {
    private fun parts(test: (LinePartsActivity) -> Unit) {
        val intent = Intent(instrumentation.targetContext, LinePartsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as LinePartsActivity
        var result: Result<Unit>? = null
        try {
            instrumentation.runOnMainSync { result = runCatching { test(activity) } }
            checkNotNull(result).getOrThrow()
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun View.tree(): List<View> = buildList {
        add(this@tree)
        if (this@tree is ViewGroup) for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.VISIBLE) addAll(child.tree())
        }
    }

    private fun View.fit(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(context.lineDp(width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun checkColour(expected: Int, actual: Int) {
        for (shift in intArrayOf(0, 8, 16, 24)) {
            check(abs((expected ushr shift and 255) - (actual ushr shift and 255)) <= 2) {
                "Expected colour ${expected.toUInt().toString(16)}, got ${actual.toUInt().toString(16)}"
            }
        }
    }

    private fun checkBox(root: ViewGroup, view: View, box: LineTargets.Box, dx: Int, dy: Int) {
        val context = view.context
        val rect = Rect(0, 0, view.width, view.height)
        if (view !== root) root.offsetDescendantRectToMyCoords(view, rect)
        rect.offset(context.lineDp(dx), context.lineDp(dy))
        fun near(measured: Int, expected: Float) = check(abs(measured - context.lineDp(expected)) <= context.lineDp(1)) {
            "${box.name}: $rect expected $box"
        }
        check(view.getTag(R.id.line_box) == box.name)
        near(rect.left, box.x)
        near(rect.top, box.y)
        near(rect.width(), box.width)
        near(rect.height(), box.height)
        val expected = if (context.lineNight) box.night else box.day
        if (view is TextView) {
            check(view.text.toString() == box.name)
            val type = view.getTag(R.id.line_type) as LineType
            check(type.weight == box.weight && type.size == box.size!!.toFloat() &&
                type.lineHeight == box.line!!.toFloat())
            near(view.layout.getLineBottom(0) - view.layout.getLineTop(0), type.lineHeight)
            checkColour(checkNotNull(expected), view.currentTextColor)
        } else if (expected != null) {
            checkColour(expected, (view.background as GradientDrawable).color!!.defaultColor)
        }
    }

    fun testBarAndSheetAt320Dpi() = parts { activity ->
        for (night in listOf(false, true)) {
            val c = activity.display(390, night, 1f)
            val bar = LineBar(c)
            bar.bind(LineBar.Model(label = "test.example", sign = R.drawable.line_icon_lock, pages = 10,
                assistantTap = {}, profile = {}, pageList = {}, menu = {}, submit = {}))
            bar.fit(366)
            val controls = bar.tree().filter { it.isClickable }
            check(controls.size == 5)
            (listOf(bar) + controls).zip(LineTargets.page).forEach { (view, box) ->
                checkBox(bar, view, box, 12, 764)
            }
            val row = LineRows.row(c, "Example", icon = R.drawable.line_icon_book, onTap = {})
            row.fit(350)
            checkBox(row, row, LineTargets.sheetRow, 20, 0)
            checkBox(row, row.tree().filterIsInstance<TextView>().single(), LineTargets.sheetTitle, 20, 0)
            check(LineButtons.button(c, "Save", onTap = {}).apply { fit(350) }.height == c.lineDp(52))
            check(LineButtons.field(c, "Example").apply { fit(350) }.height == c.lineDp(58))
            check(LineButtons.toggle(c, "Example", false) {}.apply { fit(58) }.height == c.lineDp(48))
        }
    }

    private fun matrix(run: (Context, Int) -> Unit) = parts { activity ->
        for (night in listOf(false, true)) for (width in listOf(320, 360, 390, 393, 412, 600, 1180)) {
            for (scale in listOf(1f, 2f)) run(activity.display(width, night, scale), width - 24)
        }
    }

    private fun checkRow(bar: LineBar, width: Int): List<View> {
        bar.fit(width)
        val c = bar.context
        val row = bar.getChildAt(1) as ViewGroup
        val cells = (0 until row.childCount).map(row::getChildAt).filter { it.height != 0 }
        check(cells.isNotEmpty())
        check(cells.first().left == row.paddingLeft && cells.last().right == row.width - row.paddingRight)
        for (part in cells) {
            check(part.height == c.lineDp(48) && part.width >= c.lineDp(48))
            check(part.top == cells.first().top)
            check(part.left >= 0 && part.right <= row.width && part.bottom <= row.height)
        }
        val gaps = cells.zipWithNext { left, right -> right.left - left.right }
        check(gaps.all { it >= c.lineDp(6) } && gaps.count { it > c.lineDp(6) } <= 1)
        return cells
    }

    fun testOpenAlsoWhenEmptyAndSixLinesAtMost() = matrix { c, width ->
        val bar = LineBar(c)
        bar.bind(LineBar.Model(microphone = {}, copy = {}, assistantTap = {}, submit = {}))
        bar.openEditor()
        checkRow(bar, width)
        if (!c.lineLarge) check(abs(bar.height - c.lineDp(100)) <= c.lineDp(1))
        bar.editor.setText("1\n2\n3\n4\n5\n6")
        checkRow(bar, width)
        val height = bar.height
        bar.editor.append("\n7")
        checkRow(bar, width)
        check(bar.height == height && bar.editor.lineCount >= 7)
    }

    fun testMicrophoneStaysClearStaysCopyGoes() = matrix { c, width ->
        val bar = LineBar(c)
        bar.bind(LineBar.Model(microphone = {}, copy = {}, assistantTap = {}, submit = {}))
        bar.openEditor("Example")
        val cells = checkRow(bar, width)
        check(cells.any { it.contentDescription == "Clear" })
        check(cells.any { it.contentDescription == "Say it" })
        bar.editor.setSelection(3)
        bar.insertSpeech("more")
        check(bar.editor.text.toString() == "Exa more mple")
        bar.closeEditor()
        check(bar.editor.length() == 0)
        bar.bind(LineBar.Model(private = true, microphone = {}, submit = {}))
        bar.openEditor("Example")
        check(checkRow(bar, width).none { it.contentDescription == "Say it" })
        bar.insertSpeech("more")
        check(bar.editor.text.toString() == "Example")
        checkColour(0xff241736.toInt(), (bar.background as GradientDrawable).color!!.defaultColor)
    }

    fun testButtonNeverDisappearsAndStopIsAlwaysThere() = matrix { c, width ->
        var stopped = 0
        val bar = LineBar(c)
        val parked = LineBar.Aside(91, "Example") {
            c.lineIconButton("Stop", R.drawable.line_icon_stop) { stopped++ }
        }
        bar.bind(LineBar.Model(microphone = {}, copy = {}, aside = parked, assistantTap = {}, submit = {}))
        bar.openEditor("Example")
        val cells = checkRow(bar, width)
        if (width == 296) check(cells.none { it.contentDescription == "Copy this page’s address" })
        cells.single { it.contentDescription == if (width == 296) "Stop, Example" else "Stop" }.performClick()
        check(stopped == 1)
    }

    fun testOnlyThe320WideOpenBarWithTextUsesStopAlone() = parts { activity ->
        for (night in listOf(false, true)) for (width in listOf(320, 360, 393, 412)) {
            val c = activity.display(width, night, 1f)
            var stopCount = 0
            var faceBesideBar = true
            val bar = LineBar(c)
            val parked = LineBar.Aside(91, "Example task") { compact ->
                c.lineIconButton(if (compact) "Stop" else "Example task", R.drawable.line_icon_stop) { stopCount++ }
            }
            bar.bind(LineBar.Model(aside = parked, assistantTap = {}, microphone = {}, copy = {},
                editing = { faceBesideBar = !it }, submit = {}))
            bar.openEditor()
            val empty = checkRow(bar, width - 24)
            check(!faceBesideBar && empty[1].width == c.lineDp(91))
            check(empty.none { it.contentDescription == "Clear" || it.contentDescription == "Go" })
            bar.editor.setText("Example")
            val parkedCell = checkRow(bar, width - 24)[1]
            check(parkedCell.width == c.lineDp(if (width == 320) 48 else 91))
            check(parkedCell.contentDescription == if (width == 320) "Stop, Example task" else "Example task")
            parkedCell.performClick()
            check(stopCount == 1)
            bar.editor.text.clear()
            check(checkRow(bar, width - 24)[1].width == c.lineDp(91))
            bar.closeEditor()
            check(faceBesideBar)
        }
    }

    fun testClosedKeepsHisWords() = matrix { c, width ->
        val bar = LineBar(c)
        bar.bind(LineBar.Model(mode = LineBar.Mode.BUBBLE, assistant = Assistant.OTHER,
            assistantTap = {}, attach = {}, microphone = {}, submit = {}))
        val draft = "A long example ".repeat(10)
        bar.openEditor(draft)
        checkRow(bar, width)
        bar.closeEditor()
        bar.fit(width)
        check(bar.tree().filterIsInstance<TextView>().any { it.text.toString() == draft && it.lineCount == 1 })
        bar.openEditor()
        check(bar.editor.text.toString() == draft)
    }

    fun testPageMenuTilesAndSecondSheetRows() = parts { activity ->
        for (night in listOf(false, true)) {
            val c = activity.display(390, night, 1f)
            val tile = LineButtons.tile(c, "Forward", R.drawable.line_icon_next) {}
            tile.fit(82)
            check(tile.height == c.lineDp(80))
            val row = LineRows.row(c, "Example", icon = R.drawable.line_icon_translate,
                style = LineRows.Style.SECOND, onTap = {})
            row.fit(350)
            checkBox(row, row, LineTargets.moreRow, 20, 0)
            checkBox(row, row.tree().filterIsInstance<TextView>().single(), LineTargets.moreTitle, 20, 0)
        }
    }

    fun testAddressIdsAndPrivateRebinding() = parts { activity ->
        val c = activity.display(390, false, 1f)
        val ids = LineBar.Ids(View.generateViewId(), View.generateViewId(), View.generateViewId(),
            View.generateViewId(), View.generateViewId(), View.generateViewId())
        val bar = LineBar(c)
        var taps = 0
        bar.bind(LineBar.Model(ids = ids, label = "test.example", assistantTap = { taps++ },
            sign = R.drawable.line_icon_lock, siteInfo = {}, pageList = {}, menu = {}, profile = {}, submit = {}))
        bar.fit(366)
        for (id in listOf(ids.address, ids.site, ids.pages, ids.profile, ids.menu, ids.logo)) {
            check(bar.findViewById<View>(id).isClickable)
        }
        bar.assistantAnchor.performClick()
        check(taps == 1)
        bar.bind(LineBar.Model(ids = ids, private = true, popup = true, pageList = {}, submit = {}))
        bar.fit(366)
        check(!bar.assistantAnchor.isClickable && !bar.assistantAnchor.isLongClickable)
        check(!bar.assistantAnchor.performClick() && taps == 1)
        check(bar.findViewById<View>(ids.pages).contentDescription == c.getString(R.string.line_close))
    }
}
