// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import android.app.Activity
import android.content.SharedPreferences
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.history.*
import org.lemma.browser.shell.library.readingShelf
import android.widget.ImageView
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import org.lemma.browser.shell.webAddress

internal class LineHomeActions(
    val first: () -> Boolean, val count: () -> Int, val pages: () -> Unit,
    val reading: () -> Unit, val history: () -> Unit, val profile: () -> Unit, val canSwitch: () -> Boolean,
)

/** New-tab data retains its existing private/personal owners. No shortcut store or app widget is read on Private. */
internal class LineHome(
    private val activity: Activity, private val privateMode: Boolean, private val history: HistoryStore?,
    private val settings: SharedPreferences?, private val actions: LineHomeActions,
    private val open: (String) -> Unit, private val edit: (NewTabShortcut?) -> Unit,
    private val more: (NewTabShortcut, Int) -> Unit, private val remove: (NewTabShortcut) -> Unit,
    private val save: (NewTabShortcut) -> Unit,
) : LinearLayout(activity) {
    private val carry = column()
    private val places = column()
    private val tasks = column()
    private var taskSubscription: AutoCloseable? = null
    private var currentTask: LineTask? = null
    private val widgets = LineWidgets(activity)
    private val links = column()
    private var generation = 0L
    private var editor: LineSheet? = null
    private var hooks = NewTabHooks()
    private var shortcuts = emptyList<NewTabShortcut?>()
    private var canAdd = false
    private fun column() = LinearLayout(activity).apply { orientation = VERTICAL }
    private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun words(id: Int) = activity.getString(id)
    private fun dp(n: Int) = context.lineDp(n)
    private fun size() = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    private fun inset(vertical: Int = 0) = size().apply { setMargins(dp(20), dp(vertical), dp(20), dp(vertical)) }

    init {
        orientation = VERTICAL
        setBackgroundColor((if (privateMode) LineFill.privateGround else LineFill.ground).of(activity))
    }

    private fun taskSource(): LineTaskSource? {
        if (privateMode || !isAttachedToWindow) return null
        val host = lineHost() as? View ?: return null
        return (host.parent as? CompanionBrowser)?.takeIf { it.browser === host }?.lineTasks
    }

    private fun unbindTasks() {
        taskSubscription?.close()
        taskSubscription = null
        currentTask = null
        tasks.removeAllViews()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (tasks.parent === this) bindTasks()
    }

    override fun onDetachedFromWindow() {
        unbindTasks()
        super.onDetachedFromWindow()
    }

    private fun bindTasks() {
        unbindTasks()
        if (privateMode || !isAttachedToWindow) return
        val source = taskSource()
        if (source == null) renderTasks(null) else taskSubscription = source.listen { task ->
            currentTask = task
            renderTasks(source)
        }
    }

    private fun renderTasks(source: LineTaskSource?) {
        tasks.removeAllViews()
        if (settings?.getBoolean(TASKS, true) == false) return
        val live = currentTask
        val rows = if (source != null && live != null) {
            val name = live.assistant.displayName(context)
            listOf(NewTabRow(live.title, name) { source.open(live) })
        } else continueRows(false, { null }, hooks.rowProviders)
        for (task in rows) {
            tasks.addView(LineRows.row(activity, task.title, task.subtitle,
                end = activity.lineIconButton(task.title, Signs.drawable.line_icon_next, tint = LineWords.onGold,
                    onTap = task.open), tint = LineWords.onGold, onTap = task.open).apply {
                setBackgroundColor(LineFill.marigold.of(activity))
                setPaddingRelative(dp(20), dp(6), dp(12), dp(6))
            })
        }
    }

    fun detach() {
        unbindTasks()
        generation++
        editor?.dismiss()
        editor = null
        widgets.removeAllViews()
    }

    fun refresh(current: NewTabHooks) {
        unbindTasks()
        hooks = current
        val request = ++generation
        removeAllViews()
        setPadding(0, dp(18), 0, dp(16))
        if (privateMode) {
            privatePage()
            return
        }
        if (!actions.first()) {
            addView(activity.lineWords(words(R.string.line_personal_page), LineType(35f, 41f, 640)), inset(8))
            addView(activity.lineWords(words(R.string.line_personal_intro), LineType(19f, 24f, 460)), inset(6))
            addView(activity.lineWords(words(R.string.line_places_you_go), LineTypes.section), inset(12))
            addView(places, inset())
            switch(false)
            return
        }
        if (settings?.getBoolean(CARRY, true) != false) {
            addView(carry, size())
            continuePage(null, null)
            history?.query({
                val page = lastUnfinished()
                page to page?.let { readingPosition(it.address) }
            }) { result ->
                if (request != generation || !isAttachedToWindow) return@query
                val (page, reading) = result.getOrNull() ?: return@query
                continuePage(page?.title, page?.address, reading)
            }
        }
        addView(places, inset(12))
        addView(tasks, size())
        bindTasks()
        if (widgets.bind(actions.first(), privateMode, lineHost()?.services?.widgets)) {
            addView(widgets, size())
            addView(View(activity).apply { setBackgroundColor(LineEdge.bandLine.of(activity)) }, MATCH_PARENT, dp(8))
        }
        addView(links, inset(8))
        val count = current.readingList?.unreadCount?.invoke()
        links(count)
        history?.query({ readingShelf() }) { result ->
            if (request == generation && isAttachedToWindow) result.onSuccess { shelf ->
                links(count ?: shelf.unread.size, shelf.minutes.takeIf { count == null || count == shelf.unread.size })
            }
        }
    }

    private fun privatePage() {
        addView(activity.lineIcon(Signs.drawable.line_icon_eyeoff, 48, LineFill.privateLight),
            LayoutParams(dp(48), dp(48)).apply { marginStart = dp(20); topMargin = dp(28) })
        addView(activity.lineWords(words(R.string.line_home_private_page), LineType(35f, 41f, 640),
            LineWords.privateWords), inset(14))
        val sentences = buildList {
            add(words(R.string.line_start_signed_out))
            add(context.getString(R.string.line_private_intro, Assistant.OTHER.displayName(context, true)))
            if (hooks.privateTabLock?.enabled?.invoke() == true) add(words(R.string.line_private_locks))
            add(words(R.string.line_private_files))
            add(words(R.string.line_private_network))
        }
        for (sentence in sentences) addView(activity.lineWords(sentence, LineType(19f, 25f, 460),
            LineWords.privateQuiet), inset(6))
        switch(true)
    }

    private fun switch(private: Boolean) {
        if (!actions.canSwitch()) return
        val label = words(if (private) R.string.line_home_make_personal else R.string.line_home_make_private)
        val hint = words(if (private) R.string.line_your_sign_ins else R.string.line_signed_out)
        val item = LineRows.row(activity, label, hint,
            if (private) Signs.drawable.line_icon_user else Signs.drawable.line_icon_eyeoff,
            onTap = actions.profile)
        item.setBackgroundColor(LineFill.ground.of(context))
        item.setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
        addView(item, inset(18))
    }

    private fun continuePage(title: String?, address: String?, reading: ReadingPosition? = null) {
        carry.removeAllViews()
        carry.setBackgroundColor(LineFill.tint.of(context))
        carry.setPaddingRelative(dp(20), dp(16), dp(20), dp(18))
        carry.addView(activity.lineWords(words(R.string.line_carry_on_reading), LineType(16f, 18f, 600)))
        val host = address?.let(::webAddress)?.host
        val heading = title?.takeIf { it.isNotBlank() } ?: host ?: words(R.string.line_nothing_yet)
        carry.addView(activity.lineWords(heading, LineType(38f, 44f, 600, serif = true)).apply {
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
        })
        val minutes = reading?.let { minutesLeft(it.words, it.percent) }
        if (reading == null || minutes == null) {
            carry.addView(activity.lineWords(host ?: words(R.string.line_last_read), LineType(18f, 24f, 460)))
        } else {
            val details = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                orientation = if (activity.lineLarge || resources.configuration.screenWidthDp < 360) VERTICAL else HORIZONTAL
            }
            details.addView(activity.lineWords(activity.getString(R.string.line_minutes_left, minutes), LineType(18f, 24f, 460)),
                if (details.orientation == VERTICAL) size() else LayoutParams(0, WRAP_CONTENT, 1f))
            val line = LineWords.words.of(activity)
            val indicator = ImageView(activity).apply {
                setImageDrawable(LineLoopsDrawable(LineLoops.read(reading.percent * 8 / 100),
                    resources.displayMetrics.density, line, line, LineFill.marigold.of(activity), line))
                contentDescription = context.getString(R.string.line_read_percent, reading.percent)
            }
            details.addView(indicator, LayoutParams(dp(158), dp(32)))
            carry.addView(details, size())
        }
        if (address != null) carry.setOnClickListener { open(address) }
        else { carry.setOnClickListener(null); carry.isClickable = false }
    }

    private fun links(unread: Int?, minutes: Int? = null) {
        links.removeAllViews()
        fun link(label: Int, icon: Int, count: Int?, action: () -> Unit) {
            val extra = count?.takeIf { it > 0 }?.let {
                val text = if (label == R.string.line_home_reading && minutes != null)
                    context.getString(R.string.line_unread_total, it, minutes) else it.toString()
                context.lineWords(text, LineTypes.second)
            }
            links.addView(LineRows.row(activity, words(label), icon = icon, end = extra, onTap = action))
        }
        link(R.string.line_open_pages, Signs.drawable.line_icon_layers, actions.count(), actions.pages)
        link(R.string.line_home_reading, Signs.drawable.line_icon_book, unread, hooks.readingList?.open ?: actions.reading)
        link(R.string.line_menu_history, Signs.drawable.line_icon_clock, null, actions.history)
    }

    fun shortcuts(tiles: List<NewTabShortcut?>, mayAdd: Boolean, visible: Boolean) {
        if (privateMode) return
        shortcuts = tiles
        canAdd = mayAdd
        places.removeAllViews()
        if (!visible) return
        drawPlaces(places, false)
        if (shortcuts.none { it != null }) places.addView(activity.lineWords(words(R.string.line_frequent_places),
            LineType(18f, 24f, 460), LineWords.quiet))
    }

    private fun drawPlaces(target: LinearLayout, editing: Boolean) {
        val count = if (activity.lineLarge) 3 else 4
        val actual = shortcuts.withIndex().filter { it.value != null }
        val showAction = !editing || canAdd
        val items = actual.size + if (showAction) 1 else 0
        for (start in 0 until items step count) {
            val line = row().apply { isBaselineAligned = false }
            for (offset in 0 until count) {
                val index = start + offset
                val entry = actual.getOrNull(index)
                val shortcut = entry?.value
                val cell = if (index >= items) View(activity) else column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    val change = !editing && actual.isNotEmpty() && actions.first()
                    val label = shortcut?.name ?: words(if (change) R.string.line_home_change else R.string.line_add)
                    val diameter = if (actions.first()) 56 else 60
                    val disc = activity.lineWords(if (shortcut != null) label.take(1) else "+",
                        LineType(26f, 32f, 600, serif = true))
                    disc.gravity = Gravity.CENTER
                    disc.background = context.lineShape(LineFill.tint, diameter / 2)
                    addView(disc, LayoutParams(dp(diameter), dp(diameter)))
                    addView(context.lineWords(label, LineType(16f, 20f, 500)).apply {
                        gravity = Gravity.CENTER
                        maxLines = if (activity.lineLarge) 3 else 2
                        ellipsize = TextUtils.TruncateAt.END
                    }, size().apply { topMargin = dp(6) })
                    if (editing && shortcut != null) {
                        val take = context.getString(R.string.line_take_place_away, label)
                        addView(context.lineIconButton(take, Signs.drawable.line_icon_minus) {
                            remove(shortcut)
                            manage()
                        })
                    }
                    contentDescription = label
                    setOnClickListener {
                        when {
                            editing -> { editor?.dismiss(); edit(shortcut) }
                            shortcut != null -> open(shortcut.address)
                            change -> manage()
                            canAdd -> edit(null)
                            else -> manage()
                        }
                    }
                    if (shortcut != null) setOnLongClickListener { more(shortcut, checkNotNull(entry).index); true }
                }
                line.addView(cell, LayoutParams(0, WRAP_CONTENT, 1f).apply { bottomMargin = dp(12) })
            }
            target.addView(line, size())
        }
    }

    private fun manage() {
        if (privateMode || !isAttachedToWindow) return
        editor?.dismiss()
        val content = column()
        drawPlaces(content, true)
        val options = column()
        content.addView(options, size())
        if (canAdd && history != null) {
            val month = visitMonth(Instant.now(), ZoneId.systemDefault())
            val held = shortcuts.mapNotNull { it?.site }.toSet()
            val visibleFor = generation
            history.query({ oftenVisited(visitsDuring(month.start, month.endExclusive), held) }) { result ->
                if (!options.isAttachedToWindow || visibleFor != generation || !canAdd) return@query
                val offered = result.getOrNull()?.takeIf { it.isNotEmpty() } ?: return@query
                options.addView(activity.lineWords(words(R.string.line_go_often), LineTypes.section))
                for ((index, site) in offered.withIndex()) {
                    val candidate = newShortcut(site.site, site.address) ?: continue
                    val count = if (index == 0) context.getString(R.string.line_monthly_visits, site.visits,
                        month.month.month.getDisplayName(TextStyle.FULL, Locale.getDefault()))
                    else context.getString(R.string.line_visit_count, site.visits)
                    options.addView(LineRows.row(activity, candidate.name, count,
                        end = LineButtons.button(activity, words(R.string.line_add), LineButtons.Style.SECOND) {
                            if (canAdd && shortcuts.none { it?.site == candidate.site }) {
                                save(candidate)
                                manage()
                            }
                        }))
                }
            }
        }
        content.addView(activity.lineWords(words(R.string.line_places_also), LineTypes.section))
        fun toggle(key: String, title: String) {
            val control = LineButtons.toggle(activity, title, settings?.getBoolean(key, true) != false) { enabled ->
                settings?.edit()?.putBoolean(key, enabled)?.apply()
                refresh(hooks)
            }
            content.addView(LineRows.row(activity, title, end = control))
        }
        toggle(CARRY, words(R.string.line_carry_on_reading))
        if (currentTask != null || hooks.rowProviders.isNotEmpty()) toggle(TASKS, context.getString(R.string.line_home_tasks,
            (currentTask?.assistant ?: lineHost()?.assistant ?: Assistant.OTHER).displayName(context, true)))
        editor = LineSheet(activity, words(R.string.line_change_places), content)
        editor?.show()
    }

    private companion object {
        const val CARRY = "line_show_carry"
        const val TASKS = "line_show_tasks"
    }
}
