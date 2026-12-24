// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R
import org.lemma.browser.shell.R as ShellR
import org.lemma.browser.shell.companion.CompanionCallPhase
import org.lemma.browser.shell.companion.LineCallTarget
import org.lemma.browser.shell.settings.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.companion.drive.DriveFileVersion
import org.lemma.browser.shell.companion.drive.DriveSourceLine
import org.lemma.browser.shell.companion.drive.DriveVersionPair
import org.lemma.browser.shell.companion.drive.TaskFileTarget
import org.lemma.browser.shell.settings.ToolbarShortcut
import kotlin.math.abs

@Suppress("DEPRECATION")
class LineTargetTest : InstrumentationTestCase() {
    private fun Context.diagnostic(wanted: String, found: Any?): String {
        val config = resources.configuration
        return "width=${config.screenWidthDp}dp textSize=${config.fontScale}x night=$lineNight " +
            "density=${config.densityDpi}dpi wanted=$wanted found=$found"
    }

    private inline fun Context.expect(ok: Boolean, wanted: String, found: () -> Any?) {
        check(ok) { diagnostic(wanted, found()) }
    }

    private fun LineBar.measurements(): String {
        val controls = getChildAt(1)
        val available = editor.width - editor.compoundPaddingLeft - editor.compoundPaddingRight
        val metrics = editor.paint.fontMetricsInt
        return "bar=${width}x${height}px editor=${editor.width}x${editor.height}px " +
            "textSize=${editor.textSize}px lineHeight=${editor.lineHeight}px lines=${editor.lineCount} " +
            "hintWidth=${editor.paint.measureText(editor.hint.toString())}px available=${available}px " +
            "padding=${editor.paddingTop}+${editor.paddingBottom}px minHeight=${editor.minHeight}px " +
            "font=${metrics.ascent}..${metrics.descent}px includeFontPadding=${editor.includeFontPadding} " +
            "fallbackSpacing=${if (android.os.Build.VERSION.SDK_INT >= 28) editor.isFallbackLineSpacing else false} " +
            "controls=${controls.width}x${controls.height}px"
    }

    private fun List<View>.cellSizes() = joinToString { cell ->
        "${cell.contentDescription}@${cell.left},${cell.top} ${cell.width}x${cell.height}px"
    }

    private fun parts(test: (LinePartsActivity) -> Unit) {
        val intent = Intent(instrumentation.targetContext, LinePartsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as LinePartsActivity
        var result: Result<Unit>? = null
        try {
            instrumentation.runOnMainSync { result = runCatching { test(activity) } }
            checkNotNull(result) { activity.diagnostic("instrumentation result", null) }.getOrThrow()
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

    private fun View.label(): TextView {
        val labels = tree().filterIsInstance<TextView>()
        context.expect(labels.size == 1, "one label") { labels.map { it.text } }
        return labels.single()
    }

    private fun View.fit(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(context.lineDp(width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun Context.checkColour(expected: Int, actual: Int) {
        for (shift in intArrayOf(0, 8, 16, 24)) {
            expect(abs((expected ushr shift and 255) - (actual ushr shift and 255)) <= 2,
                "colour ${expected.toUInt().toString(16)}, channel $shift ±2") { actual.toUInt().toString(16) }
        }
    }

    private fun checkBox(root: ViewGroup, view: View, box: LineTargets.Box, dx: Int, dy: Int) {
        val context = view.context
        val rect = Rect(0, 0, view.width, view.height)
        if (view !== root) root.offsetDescendantRectToMyCoords(view, rect)
        rect.offset(context.lineDp(dx), context.lineDp(dy))
        fun near(measured: Int, expected: Float) = context.expect(
            abs(measured - context.lineDp(expected)) <= context.lineDp(1),
            "${box.name} ${expected}dp (${context.lineDp(expected)}px) ±1dp for $box",
        ) { "${measured}px bounds=$rect" }
        context.expect(view.getTag(R.id.line_box) == box.name, "box ${box.name}") { view.getTag(R.id.line_box) }
        near(rect.left, box.x)
        near(rect.top, box.y)
        near(rect.width(), box.width)
        near(rect.height(), box.height)
        val expected = if (context.lineNight) box.night else box.day
        if (view is TextView) {
            context.expect(view.text.toString() == box.name, "text ${box.name}") { view.text }
            val type = view.getTag(R.id.line_type) as LineType
            context.expect(type.weight == box.weight && type.size == box.size!!.toFloat() &&
                type.lineHeight == box.line!!.toFloat(), "type for $box") { type }
            near(view.layout.getLineBottom(0) - view.layout.getLineTop(0), type.lineHeight)
            context.checkColour(checkNotNull(expected) { context.diagnostic("text colour for $box", null) },
                view.currentTextColor)
        } else if (expected != null) {
            context.checkColour(expected, (view.background as GradientDrawable).color!!.defaultColor)
        }
    }

    fun testWhoSheetAndCallStatesKeepDistinctReachableActions() = matrix { c, width ->
        val viewport = c.lineDp(width + 24)
        val height = c.lineDp(600)
        val inset = c.lineDp(20)
        fun measure(sheet: ViewGroup): ViewGroup {
            sheet.measure(View.MeasureSpec.makeMeasureSpec(viewport, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, viewport, height)
            val scroll = sheet.tree().filterIsInstance<ScrollView>().single()
            c.expect(scroll.left >= 0 && scroll.right <= viewport && scroll.bottom == height &&
                abs(scroll.left - (viewport - scroll.right)) <= 1, "a centred bottom sheet inside the viewport") {
                Rect(scroll.left, scroll.top, scroll.right, scroll.bottom)
            }
            c.checkColour(if (c.lineNight) 0xff163a37.toInt() else 0xffffffff.toInt(),
                (scroll.background as GradientDrawable).color!!.defaultColor)
            val content = scroll.getChildAt(0) as ViewGroup
            c.expect(content.height <= scroll.height || scroll.canScrollVertically(1),
                "all chooser content visible or reachable by scrolling") { "content=${content.height} viewport=${scroll.height}" }
            return content
        }
        fun bounds(parent: ViewGroup, child: View) = Rect(0, 0, child.width, child.height).apply {
            parent.offsetDescendantRectToMyCoords(child, this)
        }
        fun controls(body: ViewGroup, label: Int, count: Int = 1): List<View> {
            val name = c.getString(label)
            val matches = body.tree().filter { it.isClickable && it.getTag(R.id.line_box) == name }
            c.expect(matches.size == count, "$count chooser controls named $name") { matches.cellSizes() }
            for (control in matches) {
                val box = bounds(body, control)
                c.expect(control.isEnabled && box.width() >= c.lineDp(48) && box.height() >= c.lineDp(48) &&
                    box.left >= inset && box.right <= body.width - inset && box.top >= 0 && box.bottom <= body.height,
                    "$name inside the scrollable sheet with a 48dp touch target") { "box=$box body=${body.width}x${body.height}" }
                val text = control.label()
                c.expect(text.text.toString() == name && text.layout != null &&
                    (0 until text.lineCount).none { text.layout.getEllipsisCount(it) > 0 },
                    "$name legible without truncation") { text.text }
            }
            return matches
        }

        val who = measure(LineCallTarget.sheet(c, CompanionCallPhase.NONE))
        val heading = who.tree().filterIsInstance<TextView>().single { it.text.toString() == c.getString(ShellR.string.line_who_title) }
        val titleBox = bounds(who, heading)
        c.expect(titleBox.left == inset && titleBox.right == who.width - inset &&
            heading.getTag(R.id.line_type) == LineTypes.sheet && heading.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE,
            "inset chooser title announced politely") { titleBox }
        c.checkColour(if (c.lineNight) 0xfff2f6ec.toInt() else 0xff12312f.toInt(), heading.currentTextColor)
        val use = controls(who, ShellR.string.line_call_use).single()
        val wake = controls(who, ShellR.string.line_call_wake).single()
        val copies = controls(who, ShellR.string.line_who_copy, 3)
        val recipients = listOf(ShellR.string.line_who_claude, ShellR.string.line_who_codex, ShellR.string.line_call_code)
        val expected = recipients.map { c.getString(ShellR.string.line_call_action,
            c.getText(ShellR.string.line_who_copy), c.getString(it)) }
        c.expect(copies.map { it.contentDescription?.toString() } == expected,
            "separate accessible app names and the page code last") { copies.cellSizes() }
        val ordered = (listOf(use, wake) + copies).map { bounds(who, it) }
        c.expect(ordered.zipWithNext().all { (first, second) -> first.bottom <= second.top } &&
            ordered.all { it.right == who.width - inset }, "ordered, non-overlapping, end-aligned choices") { ordered }

        val missing = LineCallTarget.sheet(c, CompanionCallPhase.NONE, configured = false)
        c.expect(controls(measure(missing), ShellR.string.line_call_set_up).single().performClick(),
            "open the setup steps") { "tap ignored" }
        val setup = measure(missing)
        val paste = controls(setup, ShellR.string.line_call_paste_button).single()
        val routines = controls(setup, ShellR.string.line_call_routines).single()
        c.expect(bounds(setup, paste).bottom <= bounds(setup, routines).top,
            "Paste stays separate from opening Claude") { listOf(paste, routines).cellSizes() }

        val waiting = measure(LineCallTarget.sheet(c, CompanionCallPhase.WAITING))
        val marker = waiting.tree().single { it.contentDescription == c.getString(ShellR.string.line_call_waiting) }
        val cancel = controls(waiting, ShellR.string.line_call_cancel).single()
        c.expect(!marker.isClickable && marker.height >= c.lineDp(28) &&
            !Rect.intersects(bounds(waiting, marker), bounds(waiting, cancel)),
            "noninteractive waiting marker separated from Cancel") { listOf(marker, cancel).cellSizes() }

        val joined = measure(LineCallTarget.sheet(c, CompanionCallPhase.JOINED))
        val bar = joined.tree().filterIsInstance<LineBar>().single()
        val stop = controls(joined, ShellR.string.line_call_stop).single()
        c.expect(bounds(joined, bar).bottom <= bounds(joined, stop).top && !bar.editor.isSaveEnabled,
            "the joined editor and Stop have separate bounds and no saved draft view") { bounds(joined, bar) }
        c.checkColour(Assistant.CHATGPT.colour.of(c),
            (bar.assistantAnchor.getChildAt(0).background as GradientDrawable).color!!.defaultColor)

        val offline = measure(LineCallTarget.sheet(c, CompanionCallPhase.NONE, offline = true))
        c.expect(offline.tree().filterIsInstance<TextView>().any { it.text.toString() == c.getString(ShellR.string.line_chat_offline) } &&
            offline.tree().none { it.isClickable && it.getTag(R.id.line_box) != null },
            "an offline explanation without recipient buttons") { offline.tree().filter { it.isClickable }.cellSizes() }
    }

    fun testListStatesKeepTheRetryAndEmptyActionsInBounds() = matrix { c, width ->
        for (failure in listOf(false, true)) {
            var count = 0
            val action = LineButtons.button(c, if (failure) "Try again" else "Open a page") { count++ }
            val state = LineStates.state(c, "Sample", "Example list", action,
                if (failure) R.drawable.line_sign_failed else R.drawable.line_sign_empty, failed = failure)
            state.fit(width)
            val box = Rect()
            action.getDrawingRect(box)
            state.offsetDescendantRectToMyCoords(action, box)
            c.expect(box.left >= 0 && box.right <= state.width && box.bottom <= state.height &&
                action.height >= c.lineDp(48), "list action within bounds, at least 48dp") {
                "action=$box state=${state.width}x${state.height}"
            }
            action.performClick()
            c.expect(count == 1, "one list action invocation") { count }
        }
        val loading = LineStates.waiting(c, "Loading")
        loading.fit(width)
        c.expect(loading.height >= c.lineDp(28) && !loading.isClickable,
            "noninteractive loading marker at least 28dp high") { "${loading.height}px clickable=${loading.isClickable}" }
    }

    fun testEachAvailableSettingOccursOnce() = parts { activity ->
        val link = BrowserSettingsLink({ "Sample" }, {})
        val options = BrowserSettingsHost(
            toolbarShortcuts = ToolbarShortcut.entries.toSet(), newTabShortcutsAvailable = true,
            linkTargets = LemmaLinkTarget.entries.toSet(), tabSettings = TabSetting.entries.toSet(),
            safeBrowsing = SafeBrowsingStatus.Available("Sample"), deleteBrowsingData = link,
            deleteDataOnExitAvailable = true, reader = ReaderSettings(), translations = TranslationSettings(link),
            downloads = DownloadsSettings(askWhereToSaveAvailable = true, pdfViewers = PdfViewer.entries.toSet()),
            qrCodes = link, defaultChatChoices = AskChat.entries.toSet(), askSharingAvailable = true,
            askScreenshotsAvailable = true, watchFilters = link, browserSafety = link, siteAccess = link,
            mediaSaveRules = link, backgroundPlayAvailable = true, pictureInPictureAvailable = true,
        )
        val prefs = BrowserChromePreferences(activity)
        val prior = prefs.v12Look
        try {
            for (look in listOf(false, true)) {
                prefs.v12Look = look
                for (host in listOf(options, options.copy(privateMode = true), BrowserSettingsHost())) {
                    val gap = LineSettingsWalk.verify(activity, host)
                    activity.expect(gap == null, "one searchable row per catalog entry") {
                        "v12=$look private=${host.privateMode} issue=$gap"
                    }
                }
            }
        } finally {
            prefs.v12Look = prior
        }
    }

    fun testFirstPageWidgetsStayLocalAndShareTheRow() = parts { activity ->
        for (night in listOf(false, true)) {
            val c = activity.display(390, night, 1f)
            val slot = LineWidgets(c)
            var calls = 0
            fun draw(count: Int) = { group: ViewGroup ->
                calls++
                repeat(count) { group.addView(TextView(c).apply { text = "Example" }, -1, c.lineDp(120)) }
            }
            c.expect(!slot.bind(true, false, null), "no provider, no widget row") { slot.childCount }
            c.expect(!slot.bind(true, true, draw(1)), "no private widget row") { slot.childCount }
            c.expect(!slot.bind(false, false, draw(1)), "no extra tab widget row") { slot.childCount }
            c.expect(calls == 0, "zero provider calls") { calls }
            c.expect(!slot.bind(true, false, draw(0)), "empty widget row omitted") { slot.childCount }
            for (count in 1..2) {
                c.expect(slot.bind(true, false, draw(count)), "visible widget row with $count items") { slot.childCount }
                slot.fit(390)
                val items = (0 until slot.childCount).map(slot::getChildAt)
                c.expect(items.size == count && items.all { it.width == c.lineDp(390 / count) },
                    "$count widgets of ${390 / count}dp") { items.cellSizes() }
                c.expect(items.sumOf { it.width } == slot.width && items.all { it.top == 0 },
                    "one row spanning ${slot.width}px") { items.cellSizes() }
            }
            c.expect(!slot.bind(true, true, draw(1)) && slot.childCount == 0 && calls == 3,
                "private clears widgets with three prior personal draws") { "calls=$calls children=${slot.childCount}" }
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
            c.expect(controls.size == 5, "5 controls") { "${controls.size} ${controls.cellSizes()}" }
            (listOf(bar) + controls).zip(LineTargets.page).forEach { (view, box) ->
                checkBox(bar, view, box, 12, 764)
            }
            val row = LineRows.row(c, "Example", icon = R.drawable.line_icon_book, onTap = {})
            row.fit(350)
            checkBox(row, row, LineTargets.sheetRow, 20, 0)
            checkBox(row, row.label(), LineTargets.sheetTitle, 20, 0)
            val button = LineButtons.button(c, "Save", onTap = {}).apply { fit(350) }
            val field = LineButtons.field(c, "Example").apply { fit(350) }
            val toggle = LineButtons.toggle(c, "Example", false) {}.apply { fit(58) }
            c.expect(button.height == c.lineDp(52), "button 52dp") { "${button.height}px" }
            c.expect(field.height == c.lineDp(58), "field 58dp") { "${field.height}px" }
            c.expect(toggle.height == c.lineDp(48), "toggle 48dp") { "${toggle.height}px" }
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
        c.expect(cells.isNotEmpty(), "nonempty row") { bar.measurements() }
        c.expect(cells.first().left == row.paddingLeft && cells.last().right == row.width - row.paddingRight,
            "row edges ${row.paddingLeft}..${row.width - row.paddingRight}px") { cells.cellSizes() }
        for (part in cells) {
            c.expect(part.height == c.lineDp(48) && part.width >= c.lineDp(48),
                "height 48dp and width ≥48dp") { cells.cellSizes() }
            c.expect(part.top == cells.first().top, "top ${cells.first().top}px") { cells.cellSizes() }
            c.expect(part.left >= 0 && part.right <= row.width && part.bottom <= row.height,
                "inside ${row.width}x${row.height}px") { cells.cellSizes() }
        }
        val gaps = cells.zipWithNext { left, right -> right.left - left.right }
        c.expect(gaps.all { it >= c.lineDp(6) } && gaps.count { it > c.lineDp(6) } <= 1,
            "6dp gaps with at most one larger") { "gaps=$gaps px ${cells.cellSizes()}" }
        return cells
    }

    fun testOpenAlsoWhenEmptyAndSixLinesAtMost() = matrix { c, width ->
        val bar = LineBar(c)
        bar.bind(LineBar.Model(microphone = {}, copy = {}, assistantTap = {}, submit = {}))
        bar.openEditor()
        checkRow(bar, width)
        if (!c.lineLarge) c.expect(abs(bar.height - c.lineDp(100)) <= c.lineDp(1),
            "open empty bar 100dp (${c.lineDp(100)}px) ±1dp") { bar.measurements() }
        bar.editor.setText("1\n2\n3\n4\n5\n6")
        checkRow(bar, width)
        val height = bar.height
        bar.editor.append("\n7")
        checkRow(bar, width)
        c.expect(bar.height == height && bar.editor.lineCount >= 7,
            "height capped at ${height}px for ≥7 lines") { bar.measurements() }
    }

    fun testMicrophoneStaysClearStaysCopyGoes() = matrix { c, width ->
        val bar = LineBar(c)
        bar.bind(LineBar.Model(microphone = {}, copy = {}, assistantTap = {}, submit = {}))
        bar.openEditor("Example")
        val cells = checkRow(bar, width)
        c.expect(cells.any { it.contentDescription == "Clear" }, "Clear") { cells.cellSizes() }
        c.expect(cells.any { it.contentDescription == "Say it" }, "Say it") { cells.cellSizes() }
        bar.editor.setSelection(3)
        bar.insertSpeech("more")
        c.expect(bar.editor.text.toString() == "Exa more mple", "Exa more mple") { bar.editor.text }
        bar.closeEditor()
        c.expect(bar.editor.length() == 0, "empty editor") { bar.editor.length() }
        bar.bind(LineBar.Model(private = true, microphone = {}, submit = {}))
        bar.openEditor("Example")
        val privateCells = checkRow(bar, width)
        c.expect(privateCells.none { it.contentDescription == "Say it" }, "no private microphone") { privateCells.cellSizes() }
        bar.insertSpeech("more")
        c.expect(bar.editor.text.toString() == "Example", "Example") { bar.editor.text }
        c.checkColour(0xff241736.toInt(), (bar.background as GradientDrawable).color!!.defaultColor)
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
        if (width == 296) c.expect(cells.none { it.contentDescription == "Copy this page’s address" }, "no copy action") { cells.cellSizes() }
        val expectedStop = if (width == 296) "Stop, Example" else "Stop"
        val stops = cells.filter { it.contentDescription == expectedStop }
        c.expect(stops.size == 1, "one $expectedStop") { cells.cellSizes() }
        stops.single().performClick()
        c.expect(stopped == 1, "one Stop action") { stopped }
    }

    /** These are the same paired footer controls used by setup, progress and changed dates. */
    fun testGroupReadingButtonsAndWatchStopStayReachable() = matrix { c, width ->
        fun bounds(root: ViewGroup, label: String): Rect {
            val matches = root.tree().filter { it.isClickable && it.getTag(R.id.line_box) == label }
            c.expect(matches.size == 1, "one action for $label") { matches.cellSizes() }
            val action = matches.single()
            val box = Rect(0, 0, action.width, action.height)
            root.offsetDescendantRectToMyCoords(action, box)
            val words = action.label()
            c.expect(box.left >= 0 && box.top >= 0 && box.right <= root.width && box.bottom <= root.height &&
                box.width() >= c.lineDp(48) && box.height() >= c.lineDp(48) && words.text.toString() == label &&
                words.layout.lineCount > 0 && words.layout.getEllipsisCount(words.layout.lineCount - 1) == 0,
                "whole label and 48dp target for $label") { "$box in ${root.width}x${root.height} ${words.text}" }
            c.expect(action.isEnabled && action.performClick(), "enabled $label") { action }
            return box
        }
        val stop = c.getString(R.string.line_stop)
        val pairs = listOf(
            c.getString(org.lemma.browser.shell.R.string.line_read_try_now) to
                c.getString(org.lemma.browser.shell.R.string.line_read_setup),
            c.getString(org.lemma.browser.shell.R.string.line_read_disable) to
                c.getString(org.lemma.browser.shell.R.string.line_read_start),
            c.getString(org.lemma.browser.shell.R.string.line_read_watch) to stop,
            c.getString(org.lemma.browser.shell.R.string.line_read_move) to
                c.getString(org.lemma.browser.shell.R.string.line_read_open),
        )
        for ((first, second) in pairs) {
            val pressed = mutableListOf<String>()
            val pair = LineButtons.pair(c,
                LineButtons.button(c, first, if (first == pairs.last().first) LineButtons.Style.MAIN else LineButtons.Style.SECOND) {
                    pressed += first
                },
                LineButtons.button(c, second, when {
                    second == stop -> LineButtons.Style.STOP
                    first == pairs.last().first -> LineButtons.Style.SECOND
                    else -> LineButtons.Style.MAIN
                }) { pressed += second })
            pair.fit(width - 16)
            val left = bounds(pair, first)
            val right = bounds(pair, second)
            c.expect(if (c.lineLarge) left.bottom <= right.top else left.right <= right.left,
                "separate group actions at the current text size") { "$left, $right" }
            c.expect(pressed == listOf(first, second), "one tap per group action") { pressed }
        }
        val list = c.getString(org.lemma.browser.shell.R.string.line_read_list)
        val progress = c.getString(org.lemma.browser.shell.R.string.line_read_reading, 2, 4)
        var stops = 0
        var returns = 0
        val ring = LineStrip.progress(c, LineStrip.State.READ, 1, 4, progress) { returns++ }
        val strip = LineStrip(c, LineStrip.State.READ, progress, "East Hill", list, { returns++ }, { stops++ }, ring)
        strip.fit(width + 24)
        val back = bounds(strip, list)
        val end = bounds(strip, stop)
        c.expect(!Rect.intersects(back, end) && ring.contentDescription == progress && ring.performClick() &&
            returns == 2 && stops == 1, "separate Back to the list, progress and Stop actions") {
            "$back, $end, returns=$returns, stops=$stops"
        }
    }

    fun testTaskFileComparisonAndSourcesRemainReadableAndActionable() = matrix { c, width ->
        val actions = mutableListOf<String>()
        val lines = listOf(
            DriveSourceLine("Send a letter", "Guide.pdf", 3) { _, done -> actions += "open"; done(null) },
            DriveSourceLine("Check the date", "Notes.pdf", 5),
        )
        val pair = DriveVersionPair(DriveFileVersion("Checklist", 4, "Letter"),
            DriveFileVersion("Checklist", 5, "Letter\nDate"))
        fun checkPage(page: ViewGroup, labels: List<String>) {
            page.fit(width - 16)
            val targets = page.tree().filter { it.isClickable }
            c.expect(targets.size == labels.size, "only the available file actions") { targets.cellSizes() }
            val boxes = targets.zip(labels).map { (control, title) ->
                val box = Rect(0, 0, control.width, control.height)
                page.offsetDescendantRectToMyCoords(control, box)
                c.expect(control.getTag(R.id.line_box) == title && box.width() >= c.lineDp(48) &&
                    box.height() >= c.lineDp(48) && box.left >= 0 && box.top >= 0 &&
                    box.right <= page.width && box.bottom <= page.height, "reachable $title") { box }
                c.expect(control.isEnabled && control.performClick(), "clickable $title") { control }
                box
            }
            c.expect(boxes.zipWithNext().none { (a, b) -> Rect.intersects(a, b) }, "non-overlapping targets") { boxes }
            page.tree().filterIsInstance<TextView>().forEach { words ->
                c.expect(words.layout != null && (0 until words.lineCount).none { words.layout.getEllipsisCount(it) > 0 },
                    "untruncated task file labels") { words.text }
            }
        }
        checkPage(TaskFileTarget.versions(c, pair) { actions += "save" },
            listOf(c.getString(org.lemma.browser.shell.R.string.line_task_files_save, 5)))
        checkPage(TaskFileTarget.sources(c, lines) { actions += "pdf" },
            listOf(lines.first().text, c.getString(org.lemma.browser.shell.R.string.line_task_files_pdf)))
        c.expect(actions == listOf("save", "open", "pdf"), "one tap for each supplied action") { actions }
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
            c.expect(!faceBesideBar && empty[1].width == c.lineDp(91), "face inside bar, width 91dp") { "beside=$faceBesideBar ${empty.cellSizes()}" }
            c.expect(empty.none { it.contentDescription == "Clear" || it.contentDescription == "Go" }, "no Clear or Go") { empty.cellSizes() }
            bar.editor.setText("Example")
            val parkedCell = checkRow(bar, width - 24)[1]
            c.expect(parkedCell.width == c.lineDp(if (width == 320) 48 else 91), "parked width ${if (width == 320) 48 else 91}dp") { "${parkedCell.width}px" }
            val wanted = if (width == 320) "Stop, Example task" else "Example task"
            c.expect(parkedCell.contentDescription == wanted, wanted) { parkedCell.contentDescription }
            parkedCell.performClick()
            c.expect(stopCount == 1, "one Stop action") { stopCount }
            bar.editor.text.clear()
            val cleared = checkRow(bar, width - 24)
            c.expect(cleared[1].width == c.lineDp(91), "restored width 91dp") { cleared.cellSizes() }
            bar.closeEditor()
            c.expect(faceBesideBar, "face beside bar") { faceBesideBar }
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
        val labels = bar.tree().filterIsInstance<TextView>()
        c.expect(labels.any { it.text.toString() == draft && it.lineCount == 1 }, "one line of draft text") {
            labels.map { "length=${it.length()} lines=${it.lineCount}" }
        }
        bar.openEditor()
        c.expect(bar.editor.text.toString() == draft, "draft length ${draft.length} restored verbatim") { bar.editor.text }
    }

    fun testPageMenuTilesAndSecondSheetRows() = parts { activity ->
        for (night in listOf(false, true)) {
            val c = activity.display(390, night, 1f)
            val tile = LineButtons.tile(c, "Forward", R.drawable.line_icon_next) {}
            tile.fit(82)
            c.expect(tile.height == c.lineDp(80), "tile 80dp") { "${tile.height}px" }
            val row = LineRows.row(c, "Example", icon = R.drawable.line_icon_translate,
                style = LineRows.Style.SECOND, onTap = {})
            row.fit(350)
            checkBox(row, row, LineTargets.moreRow, 20, 0)
            checkBox(row, row.label(), LineTargets.moreTitle, 20, 0)
        }
    }

    fun testLocalListSearchAndAssistantActions() = matrix { c, width ->
        val bar = LineBar(c)
        val changes = mutableListOf<String>()
        val editing = mutableListOf<Boolean>()
        var taps = 0
        var holds = 0
        bar.bind(LineBar.Model(mode = LineBar.Mode.SEARCH, hint = "Find a star",
            typed = { changes.add(it) }, editing = { editing.add(it) }, dismissOnSubmit = false,
            assistantTap = { taps++ }, assistantHold = { holds++ }, submit = {}))
        bar.fit(width - 4)
        c.expect(bar.assistantAnchor.performLongClick() && holds == 1 && taps == 0,
            "one hold without a tap") { "holds=$holds, taps=$taps" }
        bar.openEditor()
        bar.editor.setText("example")
        checkRow(bar, width - 4)
        c.expect(changes.lastOrNull() == "example", "filter example") { changes }
        bar.closeEditor()
        c.expect(editing == listOf(true, false) && bar.editor.text.isEmpty(),
            "open and close once with filter cleared") { "editing=$editing, text=${bar.editor.text}" }
        bar.bind(LineBar.Model(private = true, assistantHold = { holds++ }, assistantTap = { taps++ }, submit = {}))
        c.expect(!bar.assistantAnchor.isLongClickable && !bar.assistantAnchor.isClickable,
            "private mark has no actions") { "holds=$holds, taps=$taps" }
    }

    fun testAddressButtonPicturesAndNames() = parts { activity ->
        for (night in listOf(false, true)) for (width in listOf(320, 390, 1180)) {
            val c = activity.display(width, night, 1f)
            val phone = LineBar(c)
            val tablet = LineTabletBar(c)
            val pictures = mutableSetOf<Int>()
            val activated = mutableListOf<String>()
            val profile = c.getString(R.string.line_personal)
            val options = listOf(profile to R.drawable.line_icon_user,
                "Share" to R.drawable.line_icon_share, "Read aloud" to R.drawable.line_icon_ear,
                "Star" to R.drawable.line_icon_star, "Draw to ask" to R.drawable.line_icon_pencil)
            for ((title, sign) in options) {
                val action = if (title == profile) null else LineBar.AddressAction(title, sign) { activated += title }
                val model = LineBar.Model(label = "test.example", profile = { activated += profile },
                    pageList = {}, menu = {}, addressAction = action, submit = {})
                val row: View = if (width < 900) phone.apply { bind(model) } else tablet.apply {
                    bind(model, LineTabletBar.Navigation({}, {}, {}, {}, true, true, true, true), false)
                }
                row.fit(width - 24)
                val cells = row.tree().filter { it.isClickable && it.contentDescription == title }
                c.expect(cells.size == 1, "one accessible button for $title") { cells.cellSizes() }
                val cell = cells.single() as ViewGroup
                val height = if (title == profile && width < 900) 56 else 48
                c.expect(cell.width == c.lineDp(48) && cell.height == c.lineDp(height),
                    "48dp touch width for $title") { cells.cellSizes() }
                val disc = cell.getChildAt(0)
                c.expect(disc.width == c.lineDp(38) && disc.height == c.lineDp(38) &&
                    disc.left * 2 + disc.width == cell.width && disc.top * 2 + disc.height == cell.height,
                    "centred 38dp disc for $title") { listOf(disc.left, disc.top, disc.width, disc.height) }
                val bitmap = android.graphics.Bitmap.createBitmap(disc.width, disc.height, android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    disc.draw(android.graphics.Canvas(bitmap))
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    c.expect(pixels.any { it != 0 } && pictures.add(pixels.contentHashCode()),
                        "distinct visible sign for $title") { pictures.size }
                } finally {
                    bitmap.recycle()
                }
                cell.performClick()
            }
            c.expect(activated == options.map { it.first }, "one press per chosen button") { activated }
            phone.bind(LineBar.Model(private = true, profile = {}, label = "test.example",
                addressAction = LineBar.AddressAction("Draw to ask", R.drawable.line_icon_pencil) { error("Private") },
                submit = {}))
            phone.fit(width - 24)
            c.expect(phone.tree().none { it.contentDescription == "Draw to ask" } &&
                phone.tree().any { it.contentDescription == c.getString(R.string.line_private) },
                "private switch retained") { phone.tree().cellSizes() }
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
            c.expect(bar.findViewById<View>(id).isClickable, "clickable id $id") { bar.findViewById<View>(id).isClickable }
        }
        bar.assistantAnchor.performClick()
        c.expect(taps == 1, "one tap") { taps }
        bar.bind(LineBar.Model(ids = ids, private = true, popup = true, pageList = {}, submit = {}))
        bar.fit(366)
        c.expect(!bar.assistantAnchor.isClickable && !bar.assistantAnchor.isLongClickable, "private anchor disabled") { "tap=${bar.assistantAnchor.isClickable} hold=${bar.assistantAnchor.isLongClickable}" }
        c.expect(!bar.assistantAnchor.performClick() && taps == 1, "private tap ignored") { taps }
        c.expect(bar.findViewById<View>(ids.pages).contentDescription == c.getString(R.string.line_close), "closing control") { bar.findViewById<View>(ids.pages).contentDescription }
    }

    fun testPageRowSizesAndClosingTarget() = parts { activity ->
        for (night in listOf(false, true)) {
            val c = activity.display(390, night, 1f)
            val page = LineTiles.Page("Example", "example.org", true, false, {}, {})
            val tile = LineTiles.cell(c, page, false, null)
            tile.view.fit(195)
            c.expect(tile.view.height == c.lineDp(128), "height 128dp") { tile.view.height }
            c.expect(tile.close.left == c.lineDp(146) && tile.close.top == c.lineDp(1), "cross at 146,1dp") { listOf(tile.close.left, tile.close.top) }
            c.expect(tile.close.width == c.lineDp(48) && tile.close.height == c.lineDp(48), "cross 48x48dp") { listOf(tile.close.width, tile.close.height) }
            tile.view.fit(390)
            c.expect(tile.view.height == c.lineDp(128) && tile.close.left == c.lineDp(341), "expanded height 128dp cross left 341dp") { listOf(tile.view.height, tile.close.left) }
            val last = LineTiles.cell(c, page, true, null)
            last.view.fit(390)
            c.expect(last.view.height == c.lineDp(88), "single last height 88dp") { last.view.height }
            val head = LineTiles.head(c, "Group", LineTiles.Group.SEA, 2) {}
            head.fit(390)
            c.expect(head.height == c.lineDp(52), "group heading 52dp") { head.height }
        }
    }

    fun testLockReplacesEveryLiveTitle() = parts { activity ->
        val c = activity.display(390, false, 1f)
        val cell = LineTiles.cell(c, LineTiles.Page("Private 1", "Private", false, true, {}, {}), false, null)
        cell.showTitle("Synthetic heading")
        c.expect(cell.close.contentDescription?.contains("Synthetic heading") == true, "live title in close control") { cell.close.contentDescription }
        cell.showTitle("Private 1")
        for (view in cell.view.tree()) {
            c.expect(!view.contentDescription?.toString().orEmpty().contains("Synthetic heading"), "locked description masked") { view.contentDescription }
            c.expect(!view.getTag(R.id.line_box)?.toString().orEmpty().contains("Synthetic heading"), "locked tag masked") { view.getTag(R.id.line_box) }
            if (view is TextView) c.expect(!view.text.toString().contains("Synthetic heading"), "locked words masked") { view.text }
        }
    }

    fun testTabletAddressStaysOneLineAndKeepsItsTargets() = parts { activity ->
        for (night in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            val c = activity.display(1180, night, scale)
            val ids = LineBar.Ids(1001, 1002, 1003, 1004, 1005, 1006)
            var called = 0
            val bar = LineTabletBar(c)
            val model = LineBar.Model(ids = ids, label = "example.org/a/long/address/that/stays/on/one/line",
                sign = R.drawable.line_icon_lock, assistant = Assistant.CLAUDE, pages = 10,
                assistantTap = { called++ }, profile = {}, pageList = {}, menu = {}, submit = {})
            val navigation = LineTabletBar.Navigation({}, {}, {}, {}, true, true, true, true)
            bar.bind(model, navigation, false)
            bar.fit(1180)
            val field = bar.findViewById<ViewGroup>(ids.address)
            c.expect(bar.height == c.lineDp(72), "wide address height 72dp") { bar.height }
            c.expect(field.left == c.lineDp(230) && field.width == c.lineDp(720), "wide field at230 width720") { listOf(field.left, field.width) }
            c.expect(field.tree().filterIsInstance<TextView>().all { it.lineCount == 1 }, "one address line") {
                field.tree().filterIsInstance<TextView>().map { it.lineCount }
            }
            for (id in listOf(ids.logo, ids.pages, ids.profile, ids.menu)) {
                val target = bar.findViewById<View>(id)
                c.expect(target.width == c.lineDp(48) && target.height == c.lineDp(48), "48dp target$id") { listOf(target.width, target.height) }
            }
            bar.assistantAnchor.performClick()
            c.expect(called == 1, "one native assistant tap") { called }
            bar.bind(model, navigation, true)
            bar.fit(868)
            val alongside = bar.findViewById<View>(ids.address)
            c.expect(alongside.left == c.lineDp(170) && alongside.width == c.lineDp(528), "docked address at170 width528") { listOf(alongside.left, alongside.width) }
            bar.bind(LineBar.Model(private = true, submit = {}), navigation, false)
            bar.assistantAnchor.performClick()
            c.expect(called == 1 && !bar.assistantAnchor.isClickable, "private rebinding withdraws assistant action") { called }
        }
    }

    fun testTabletSecondPageControlIsOnlyOnThePersonalBar() = parts { activity ->
        for (alongside in listOf(false, true)) {
            val width = if (alongside) 868 else 840
            val c = activity.display(width, false, 1f)
            val ids = LineBar.Ids(1101, 1102, 1103, 1104, 1105, 1106)
            val bar = LineTabletBar(c)
            val open = c.getString(R.string.line_two_pages)
            val leave = c.getString(R.string.line_one_again)
            var taps = 0
            fun bind(active: Boolean, privateMode: Boolean) {
                val navigation = LineTabletBar.Navigation({}, {}, {}, {}, true, true, true, true,
                    split = { taps++ }, splitActive = active)
                bar.bind(LineBar.Model(ids = ids, label = "example.org", private = privateMode, pages = 2,
                    profile = {}, pageList = {}, menu = {}, submit = {}), navigation, alongside)
                bar.fit(width)
            }
            fun controls() = bar.tree().filter { it.contentDescription == open || it.contentDescription == leave }
            for (active in listOf(false, true)) {
                bind(active, false)
                val expected = if (active) leave else open
                val control = controls().singleOrNull()
                    ?: error(c.diagnostic("one $expected control", controls().cellSizes()))
                c.expect(control.isSelected == active && control.contentDescription == expected, expected) {
                    listOf(control.contentDescription, control.isSelected)
                }
                c.expect(control.width == c.lineDp(48) && control.height == c.lineDp(48), "48dp target") {
                    controls().cellSizes()
                }
                val field = bar.findViewById<View>(ids.address)
                val menu = bar.findViewById<View>(ids.menu)
                c.expect(field.width > 0 && field.right <= control.left && control.right <= menu.left,
                    "second page control between field and menu") { listOf(field, control, menu).cellSizes() }
                control.performClick()
                c.expect(taps == if (active) 2 else 1, "one tap per change") { taps }
            }
            bind(true, true)
            c.expect(controls().isEmpty() && taps == 2, "no split control in Private") { controls().cellSizes() }
        }
    }

    fun testConversationKeepsItsEditorWhenItMovesBesideThePage() = parts { activity ->
        val bar = LineBar(activity)
        bar.bind(LineBar.Model(mode = LineBar.Mode.BUBBLE, assistant = Assistant.CLAUDE, submit = {}))
        val editor = bar.editor
        editor.setText("A draft retained across a fold")
        editor.setSelection(4, 9)
        val sheet = LineSheet(activity, "Conversation", bar, assistant = true, viewportHeight = activity.lineDp(400))
        try {
            sheet.show()
            sheet.tabletSide(activity.lineDp(390), activity.lineDp(748), activity.lineDp(72))
            sheet.tabletSide(null)
            activity.expect(bar.editor === editor && editor.text.toString() == "A draft retained across a fold",
                "same editor and draft") { editor.text }
            activity.expect(editor.selectionStart == 4 && editor.selectionEnd == 9, "same selected words") {
                listOf(editor.selectionStart, editor.selectionEnd)
            }
        } finally { sheet.dismiss() }
    }
}
