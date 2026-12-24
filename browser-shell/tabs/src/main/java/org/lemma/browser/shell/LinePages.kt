// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.newtab.LineTask

import android.app.Activity
import android.os.Build
import android.graphics.Rect
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.omnibox.LinePlaces
import org.lemma.browser.shell.omnibox.LineWays
import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.shell.window.SharedTabKey
import org.lemma.browser.shell.window.placeBetween
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.ReadState
import org.lemma.browser.shell.history.historyAddress
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.chrome.LineDestinations

/** The switcher's line presentation. All reads and changes still go through its original owner. */
internal class LinePages(
    private val activity: Activity, private val privateMode: Boolean, private val preferences: TabPreferences,
    private val tabs: ManualTabs, private val host: TabSwitcher.Host,
    private val backToPage: () -> Unit,
) : LinearLayout(activity) {
    private enum class Mode { GRID, LIST, CHOOSE, SEARCH, GROUP, CLOSED, FORGOTTEN, GROUPS, SORT }
    private val ink get() = if (privateMode) LineWords.privateWords else LineWords.words
    private val ground get() = if (privateMode) LineFill.privateGround else LineFill.ground
    private val insets get() = context.lineDp(16)
    private val header = horizontal()
    private val cards = TabSwitcherGestures(activity)
    private val content = column()
    private val controls = column()
    private val undo = column()
    private val bar = LineBar(activity)
    private val order = LinePageRows(SystemClock::elapsedRealtime)
    private val selected = linkedSetOf<String>()
    private val remote = mutableMapOf<SharedTabKey, (String?) -> Unit>()
    private var mode = Mode.GRID
    private var normal = Mode.GRID
    private var groupId: String? = null
    private var dialog: LineSheet? = null
    private var dirty = false
    private var stopped = false
    private var tabletList = false
    private val tabletFooter = LineDestinations(activity, host::destination).apply { visibility = GONE }
    private var query = ""
    private var submit: (() -> Unit)? = null
    private val others: List<SharedTile> get() = if (host.oneList) host.sharedTiles else emptyList()
    private val large get() = activity.lineLarge
    private val liveTask get() = if (privateMode) null else host.liveTask
    private val total get() = tabs.snapshot.tabs.size + others.size + (liveTask?.pages ?: 0)
    private var boundCount = -1
    private var previousCount = 0
    private val cells = mutableMapOf<String, LineTiles.Cell>()
    private val awayRows = linkedMapOf<String, View>()
    private val awayButtons = mutableMapOf<String, View>()
    private val awayMotion = LineTiles.Away(this, cards)
    private var changingAway = false
    private var previous = emptyMap<String, Rect>()
    private fun text(id: Int, vararg args: Any) = activity.getString(id, *args)
    private fun horizontal() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun column() = LinearLayout(activity).apply { orientation = VERTICAL }
    private fun across() = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    private fun space() = LayoutParams(0, WRAP_CONTENT, 1f)
    private fun title(count: Int) = when (count) {
        0 -> text(R.string.line_list_pages)
        1 -> text(R.string.line_list_one_page)
        else -> text(R.string.line_count_pages, count)
    }

    init {
        orientation = VERTICAL
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        setBackgroundColor(ground.of(activity))
        addView(header, across())
        cards.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(cards, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(controls, across())
        addView(undo, across())
        addView(tabletFooter, across().apply {
            setMargins(context.lineDp(14), context.lineDp(12), context.lineDp(14), context.lineDp(12))
        })
        addView(bar, across().apply { setMargins(context.lineDp(12), context.lineDp(6), context.lineDp(12), context.lineDp(10)) })
        cards.actions = object : TabSwitcherGestures.Actions {
            override fun menu(source: TabSwitcherGestures.Card) {
                tabs.snapshot.tabs.find { it.id == source.tabId }?.let(::tileMenu)
            }

            override fun close(source: TabSwitcherGestures.Card) {
                source.tabId?.let { host.close(listOf(it)) }
            }

            override fun reorder(source: TabSwitcherGestures.Card, target: TabSwitcherGestures.Card) {
                val from = source.tabId ?: return
                val to = target.tabId ?: return
                if (preferences.tabGroupsEnabled && mode == Mode.GRID) return group(source, target)
                order.reset()
                host.change { tabs.reorder(from, to, grouped = preferences.tabGroupsEnabled) }
            }

            override fun group(source: TabSwitcherGestures.Card, target: TabSwitcherGestures.Card) {
                val from = source.tabId ?: return
                if (!preferences.tabGroupsEnabled) return
                val destination = target.groupId
                if (destination != null) host.change { tabs.addToGroup(listOf(from), destination) }
                else target.tabId?.let { nameGroup(null, listOf(from, it)) }
            }

            override fun idle() { if (dirty) post { drawPages() } }
        }
    }

    fun tablet(enabled: Boolean) {
        if (tabletList == enabled) return
        tabletList = enabled
        setBackgroundColor((if (enabled && !privateMode) LineFill.tint else ground).of(activity))
        tabletFooter.setBackgroundColor((if (enabled) LineFill.tint else ground).of(activity))
        drawPages()
    }

    fun release() {
        stopped = true
        awayMotion.finish()
        awayRows.clear()
        awayButtons.clear()
        copies?.close()
        copies = null
        savedHits = emptyList()
        dialog?.dismiss()
        dialog = null
        if (bar.expanded) bar.closeEditor()
        cards.reset()
        cards.cards.clear()
        remote.values.forEach { it(null) }
        remote.clear()
        order.reset()
        cells.clear()
        previous = emptyMap()
        selected.clear()
        removeAllViews()
    }

    fun back(): Boolean {
        when {
            dialog != null -> dialog?.dismiss()
            bar.expanded -> bar.closeEditor()
            mode != normal -> changeMode(normal)
            else -> return false
        }
        return true
    }

    fun showTitles(titles: Map<SharedTabKey, String>) {
        // Do this synchronously even if the next layout is waiting for a drag or sheet to end.
        remote.forEach { (key, set) -> set(titles[key]) }
    }

    private fun changeMode(next: Mode) {
        if (stopped) return
        if (!changingAway) awayMotion.finish()
        if (mode == Mode.CHOOSE && next != Mode.CHOOSE) selected.clear()
        if (next == Mode.LIST || next == Mode.GRID) normal = next
        if (mode == Mode.SORT && next != mode) sorting = null
        if (mode != next) { positionsKey = null; readingSummary = null }
        if (mode == Mode.SEARCH && next != Mode.SEARCH) findInCopies(null)
        mode = next
        cards.scrollTo(0, 0)
        drawPages()
    }

    fun drawPages() {
        if (stopped) return
        if (cards.isTracking || dialog != null || (awayMotion.running && !changingAway)) { dirty = true; return }
        dirty = false
        selected.retainAll(tabs.snapshot.tabs.map { it.id }.toSet())
        if (mode == Mode.GROUP && tabs.snapshot.groups.none { it.id == groupId }) mode = normal
        if (total != boundCount && !bar.expanded) bindBar()
        remote.values.forEach { it(null) }
        remote.clear()
        previous = if (!changingAway && mode == Mode.GRID && total != previousCount) cells.mapNotNull { (ref, cell) ->
            val child = cell.view
            val parent = child.parent as? View ?: return@mapNotNull null
            if (!child.isLaidOut) return@mapNotNull null
            ref to Rect(child.left, parent.top + child.top, child.right, parent.top + child.bottom)
        }.toMap() else emptyMap()
        cells.clear()
        awayRows.clear()
        awayButtons.clear()
        cards.cards.clear()
        cards.canUseGestures = mode == Mode.GRID || mode == Mode.LIST || mode == Mode.GROUP
        cards.canGroup = mode == Mode.GRID && preferences.tabGroupsEnabled
        cards.isFillViewport = mode == Mode.SEARCH
        content.gravity = if (mode == Mode.SEARCH) Gravity.BOTTOM else Gravity.TOP
        content.removeAllViews()
        controls.removeAllViews()
        header.removeAllViews()
        header.visibility = if (mode == Mode.SEARCH) GONE else VISIBLE
        header.minimumHeight = activity.lineDp(60)
        header.setPaddingRelative(activity.lineDp(8), 0, activity.lineDp(8), 0)
        bar.visibility = if (mode == Mode.CHOOSE && large) GONE else VISIBLE
        tabletFooter.visibility = if (tabletList && !privateMode && mode != Mode.SEARCH && mode != Mode.CHOOSE) VISIBLE else GONE
        if (tabletList && mode != Mode.SEARCH && !bar.expanded) bar.visibility = GONE
        when (mode) {
            Mode.GRID, Mode.LIST -> if (tabletList) tabletOverview() else overview()
            Mode.SEARCH -> find()
            Mode.GROUP -> groupPage(tabs.snapshot.groups.first { it.id == groupId })
            Mode.CHOOSE -> choose()
            Mode.CLOSED -> closed()
            Mode.FORGOTTEN -> forgotten()
            Mode.GROUPS -> groupsPage()
            Mode.SORT -> sortPage()
        }
        if (previous.isNotEmpty()) {
            val returning = total > previousCount
            val live = cells.toMap()
            val bounds = previous
            cards.post {
                if (!stopped && !awayMotion.running && previous === bounds && mode == Mode.GRID) {
                    live.forEach { (ref, cell) -> cell.moved(bounds[ref], returning) }
                }
            }
        }
        previousCount = total
        showTitles(host.sharedTitles)
    }

    private fun bindBar() {
        boundCount = total
        val app = if (privateMode) null else activity.window.decorView.lineHost()
        bar.bind(LineBar.Model(
            mode = if (privateMode) LineBar.Mode.ADDRESS else LineBar.Mode.SEARCH,
            private = privateMode, pages = total,
            hint = if (privateMode) null else text(R.string.line_find_page),
            assistant = app?.assistant, assistantTap = app?.onAssistant,
            pageList = if (privateMode) backToPage else null,
            menu = if (privateMode) ::pageMenu else null,
            editing = { editing ->
                query = ""
                changeMode(if (editing) Mode.SEARCH else normal)
            },
            typed = { typed -> query = typed; if (mode == Mode.SEARCH) drawPages() },
            dismissOnSubmit = false, submit = { submit?.invoke() },
        ))
        bar.editor.id = R.id.tab_switcher_search_input
    }

    private fun heading(label: String, back: Boolean = true) {
        if (back) header.addView(activity.lineIconButton(text(R.string.b47i_back_browser),
            Signs.drawable.line_icon_back, tint = ink) { this@LinePages.back() })
        header.addView(activity.lineWords(label, LineType(28f, 34f, 640), ink).apply {
            if (!back) setPaddingRelative(context.lineDp(8), 0, 0, 0)
        }, space())
    }

    private fun taskCard(task: LineTask, compact: Boolean): View {
        val label = text(R.string.line_tray_task_detail, task.assistant.displayName(activity), title(task.pages))
        return LineRows.row(activity, task.title, label, tint = LineWords.onGold) {
            if (task == liveTask) {
                dialog?.dismiss()
                dialog = null
                host.openTask(task)
            }
        }.apply {
            awayRows["task"] = this
            minimumHeight = context.lineDp(if (compact) 64 else 142)
            background = context.lineShape(LineFill.marigold, 16)
            setPaddingRelative(context.lineDp(12), context.lineDp(6), context.lineDp(12), context.lineDp(6))
            contentDescription = text(R.string.line_tray_task_detail, task.title, label)
        }
    }

    private fun overview() {
        heading(title(total), false)
        val actions = if (large || resources.configuration.screenWidthDp < 360) horizontal() else header
        if (actions !== header) {
            actions.gravity = Gravity.END
            content.addView(actions)
        }
        if (total > 0) {
            actions.addView(activity.lineIconButton(text(R.string.switcher_search), Signs.drawable.line_icon_search,
                tint = ink) { bar.openEditor() }.apply { id = R.id.tab_switcher_search })
            val list = mode == Mode.LIST
            actions.addView(activity.lineIconButton(text(if (list) R.string.line_tiles else R.string.line_page_list),
                if (list) Signs.drawable.line_icon_grid else Signs.drawable.line_icon_list, tint = ink) {
                changeMode(if (list) Mode.GRID else Mode.LIST)
            })
        }
        if (tabs.snapshot.tabs.size < MAX_TABS) actions.addView(activity.lineIconButton(text(R.string.line_open_page),
            Signs.drawable.line_icon_plus, tint = ink, onTap = host::newTab).apply { id = R.id.tab_switcher_add })
        actions.addView(activity.lineIconButton(text(R.string.line_list_pages), Signs.drawable.line_icon_more,
            tint = ink, onTap = ::pageMenu))
        val own = lineTabOrder(tabs.snapshot)
        val shared = others
        if (own.isEmpty() && shared.isEmpty()) {
            inset(activity.lineWords(text(R.string.line_empty_pages), LineType(23f, 28f, 640), ink))
            inset(activity.lineWords(text(R.string.line_empty_note), LineType(19f, 24f), ink))
            inset(LineButtons.button(activity, text(R.string.line_open_page), onTap = host::newTab))
            if (!privateMode && tabs.snapshot.recentlyClosed.isNotEmpty()) {
                inset(LineButtons.button(activity, text(R.string.line_closed_lately), LineButtons.Style.SECOND) {
                    changeMode(Mode.CLOSED)
                })
            }
            return
        }
        val mine = own.associateBy { host.reference(it.id) }
        val other = shared.associateBy { it.key.ref }
        val groups = if (preferences.tabGroupsEnabled) tabs.snapshot.groups.associateBy { it.id } else emptyMap()
        val first = mine.keys.firstOrNull()
        val mixed = if (other.isEmpty()) mine.keys.toList() else {
            val blocks = mine.keys.map { setOf(it) to it }
            val placed = placeBetween(host.sharedOrder(), blocks, other.keys.associateWith { it })
            (listOfNotNull(first) + placed + other.keys).distinct()
        }
        val task = liveTask
        val pageRows = order.render(mixed.map { ref ->
            LinePageRows.Item(ref, mine[ref]?.groupId?.takeIf(groups::containsKey))
        }, if (large) 1 else 2)
        val rows = if (task == null) pageRows else pageRows.withTask(tabs.snapshot.selected?.let(host::reference),
            if (large || mode == Mode.LIST) 1 else 2)
        var lastGroup: String? = null
        for (row in rows) {
            val group = groups[row.group]
            val colour = group?.let { LineTiles.Group.stored(it.colour.name) }
            val afterGroup = lastGroup != null && group == null
            if (group != null && group.id != lastGroup && mode == Mode.GRID) {
                val count = own.count { it.groupId == group.id }
                val head = LineTiles.head(activity, group.name, checkNotNull(colour), count) { openGroup(group) }
                head.id = R.id.tab_switcher_group
                awayRows["g:${group.id}"] = head
                head.setOnLongClickListener { groupMenu(group); true }
                content.addView(head)
                cards.cards.add(TabSwitcherGestures.Card(head, group.id, null, groupId = group.id))
            }
            lastGroup = group?.id
            if (group?.collapsed == true && mode == Mode.GRID) {
                if (task != null && TASK_SLOT in row.refs) inset(taskCard(task, true))
                continue
            }
            val line = horizontal().apply { isBaselineAligned = false }
            for (ref in row.refs) {
                if (task != null && ref == TASK_SLOT) {
                    if (mode == Mode.LIST) inset(taskCard(task, true))
                    else line.addView(taskCard(task, false), LayoutParams(0, MATCH_PARENT, 1f).apply {
                        setMargins(activity.lineDp(5), activity.lineDp(5), activity.lineDp(5), activity.lineDp(5))
                    })
                    continue
                }
                val local = mine[ref]
                val sharedPage = other[ref]
                if (mode == Mode.LIST) {
                    if (local != null) localListRow(local)
                    if (sharedPage != null) sharedListRow(sharedPage)
                } else {
                    val cell = if (local != null) localCell(local, ref, !row.tall, colour)
                        else sharedCell(checkNotNull(sharedPage), !row.tall)
                    cells[ref] = cell
                    line.addView(cell.view, LayoutParams(0, MATCH_PARENT, 1f))
                }
            }
            if (line.childCount > 0) content.addView(line, across().apply {
                if (afterGroup) topMargin = activity.lineDp(12)
            })
        }
        val locked = shared.filter { it.kind == TabProfileKind.PRIVATE && it.locked }
        when {
            privateMode -> note(text(R.string.line_private_final))
            locked.isNotEmpty() -> {
                val label = when (locked.size) {
                    1 -> text(R.string.line_page_locked)
                    2 -> text(R.string.line_two_locked)
                    else -> text(R.string.line_pages_locked, locked.size)
                }
                inset(LineRows.row(activity, label, icon = Signs.drawable.line_icon_finger,
                    end = LineButtons.button(activity, text(R.string.line_unlock), LineButtons.Style.SECOND) {
                        host.openShared(locked.first().key)
                    }))
            }
            preferences.tabGroupsEnabled && mode == Mode.GRID && own.size >= 2 -> note(text(R.string.line_group_hint))
        }
        reminder()
    }

    private fun tabletOverview() {
        header.minimumHeight = activity.lineDp(74)
        header.setPadding(activity.lineDp(14), activity.lineDp(10), activity.lineDp(14), 0)
        header.addView(activity.lineWords(title(total), LineType(25f, 31f, 660), ink).apply {
            setPaddingRelative(activity.lineDp(10), 0, 0, 0)
            setOnLongClickListener { pageMenu(); true }
        }, space())
        if (total > 0) header.addView(activity.lineIconButton(text(R.string.switcher_search),
            Signs.drawable.line_icon_search, tint = ink) { bar.visibility = VISIBLE; bar.openEditor() }.apply {
            id = R.id.tab_switcher_search
        })
        if (tabs.snapshot.tabs.size < MAX_TABS) header.addView(activity.lineIconButton(text(R.string.line_open_page),
            Signs.drawable.line_icon_plus, 27, tint = ink, onTap = host::newTab).apply { id = R.id.tab_switcher_add })
        val own = lineTabOrder(tabs.snapshot)
        val mine = own.associateBy { host.reference(it.id) }
        val shared = others.associateBy { it.key.ref }
        val mixed = if (shared.isEmpty()) mine.keys.toList() else {
            val blocks = mine.keys.map { setOf(it) to it }
            (placeBetween(host.sharedOrder(), blocks, shared.keys.associateWith { it }) + shared.keys).distinct()
        }
        val groups = if (preferences.tabGroupsEnabled) tabs.snapshot.groups.associateBy { it.id } else emptyMap()
        val painted = mutableSetOf<String>()
        for (ref in mixed) {
            val tab = mine[ref]
            if (tab != null) {
                val group = tab.groupId?.let(groups::get)
                if (group != null && painted.add(group.id)) {
                    val head = LineTiles.head(activity, group.name, LineTiles.Group.stored(group.colour.name),
                        own.count { it.groupId == group.id }, compact = true) { openGroup(group) }
                    head.id = R.id.tab_switcher_group
                    awayRows["g:${group.id}"] = head
                    head.setOnLongClickListener { groupMenu(group); true }
                    content.addView(head, across().apply {
                        setMargins(activity.lineDp(14), if (content.childCount == 0) 0 else activity.lineDp(8), activity.lineDp(14), 0)
                    })
                    cards.cards.add(TabSwitcherGestures.Card(head, group.id, null, group.id))
                }
                if (group?.collapsed == true) {
                    if (tab.id == tabs.snapshot.selected) liveTask?.let { inset(taskCard(it, true)) }
                    continue
                }
                val row = LineTiles.sidePage(activity, host.presentation(tab).title,
                    tab.id == tabs.snapshot.selected, privateMode) { host.open(tab.id) }
                if (!privateMode && host.secondPage == tab.id) {
                    val band = row.getChildAt(row.childCount - 1) as LinearLayout
                    band.addView(activity.lineIcon(Signs.drawable.line_icon_split, 20, LineWords.quiet),
                        LinearLayout.LayoutParams(activity.lineDp(20), activity.lineDp(20)))
                    row.contentDescription = text(R.string.line_second_page_name, host.presentation(tab).title)
                }
                awayRows["t:${tab.id}"] = row
                row.id = R.id.tab_switcher_tab
                row.tag = tab.id
                row.setOnLongClickListener { tileMenu(tab); true }
                cards.cards.add(TabSwitcherGestures.Card(row, tab.id, tab.id, tab.groupId, menuAnchor = row))
                content.addView(row, across().apply {
                    marginStart = activity.lineDp(if (group != null) 32 else 14)
                    marginEnd = activity.lineDp(14)
                })
                if (tab.id == tabs.snapshot.selected) liveTask?.let { inset(taskCard(it, true)) }
            } else shared[ref]?.let { tile ->
                val secret = tile.kind == TabProfileKind.PRIVATE
                val fallback = text(if (secret) R.string.b60_private_tile_number else R.string.b60_personal_tile_number, tile.number)
                val row = LineTiles.sidePage(activity, fallback, false, secret) { host.openShared(tile.key) }
                row.tag = tile.key.ref
                val body = row.getChildAt(row.childCount - 1) as LinearLayout
                val name = body.getChildAt(body.childCount - 1) as TextView
                remote[tile.key] = { value ->
                    val title = value?.takeUnless { tile.locked } ?: fallback
                    name.text = title
                    name.lineBox(title)
                    row.lineBox(title)
                    row.contentDescription = title
                }
                content.addView(row, across().apply {
                    setMargins(activity.lineDp(14), activity.lineDp(6), activity.lineDp(14), 0)
                })
            }
        }
        if (mixed.isEmpty()) note(text(R.string.line_empty_pages))
        reminder()
        if (!privateMode && (tabs.snapshot.parked.isNotEmpty() || tabs.snapshot.parkedGroups.isNotEmpty())) {
            inset(LineRows.row(activity, text(R.string.line_tray_away), icon = Signs.drawable.line_icon_folder) {
                allGroups()
            })
        }
    }

    private fun localCell(tab: ManualTab, ref: String, odd: Boolean, colour: LineTiles.Group?): LineTiles.Cell {
        val presentation = host.presentation(tab)
        val cell = LineTiles.cell(activity, LineTiles.Page(presentation.title, presentation.host.orEmpty(),
            tab.id == tabs.snapshot.selected, privateMode,
            { if (order.mayOpen(ref)) host.open(tab.id) }, { host.close(listOf(tab.id)) }, privateWindow = privateMode), odd, colour)
        card(tab, cell.view, cell.close)
        return cell
    }

    private fun card(tab: ManualTab, view: View, cross: View) {
        awayRows["t:${tab.id}"] = view
        view.id = R.id.tab_switcher_tab
        view.tag = tab.id
        cross.id = R.id.tab_switcher_close_tab
        cards.cards.add(TabSwitcherGestures.Card(view, tab.id, tab.id, tab.groupId, cross, view))
        view.setOnLongClickListener { tileMenu(tab); true }
    }

    private fun sharedCell(tile: SharedTile, odd: Boolean): LineTiles.Cell {
        val secret = tile.kind == TabProfileKind.PRIVATE
        val fallback = text(if (secret) R.string.b60_private_tile_number else R.string.b60_personal_tile_number, tile.number)
        val detail = text(when {
            tile.locked -> R.string.line_private_locked
            secret -> R.string.switcher_private
            else -> R.string.switcher_personal
        })
        val cell = LineTiles.cell(activity, LineTiles.Page(fallback, detail, false, secret,
            { if (order.mayOpen(tile.key.ref)) host.openShared(tile.key) }, { host.closeShared(tile.key) },
            personalSign = !secret, privateWindow = privateMode), odd, null)
        cell.view.tag = tile.key.ref
        awayRows["s:${tile.key.ref}"] = cell.view
        remote[tile.key] = { label -> cell.showTitle(label?.takeUnless { tile.locked } ?: fallback) }
        return cell
    }

    private fun sharedListRow(tile: SharedTile) {
        val secret = tile.kind == TabProfileKind.PRIVATE
        val fallback = text(if (secret) R.string.b60_private_tile_number else R.string.b60_personal_tile_number, tile.number)
        val name = activity.lineWords(fallback, LineTypes.row, ink)
        val item = horizontal()
        awayRows["s:${tile.key.ref}"] = item
        val cross = activity.lineIconButton(fallback, Signs.drawable.line_icon_close, tint = ink) { host.closeShared(tile.key) }
        item.addView(activity.lineIcon(if (secret) Signs.drawable.line_icon_eyeoff else Signs.drawable.line_icon_user,
            24, ink))
        val details = column()
        details.setPaddingRelative(activity.lineDp(14), activity.lineDp(8), 0, activity.lineDp(8))
        details.addView(name)
        val description = when {
            mode == Mode.CHOOSE && secret -> R.string.line_private_chosen
            tile.locked -> R.string.line_private_locked
            secret -> R.string.switcher_private
            else -> R.string.switcher_personal
        }
        details.addView(activity.lineWords(text(description), LineTypes.second, ink))
        item.addView(details, space())
        if (mode != Mode.CHOOSE) {
            item.addView(cross)
            item.setOnClickListener { host.openShared(tile.key) }
        }
        inset(item)
        remote[tile.key] = { label ->
            val shown = label?.takeUnless { tile.locked } ?: fallback
            name.text = shown
            name.lineBox(shown)
            cross.contentDescription = text(R.string.close_tab, shown)
        }
    }

    private fun localListRow(tab: ManualTab, detail: String? = null) {
        val presentation = host.presentation(tab)
        val cross = activity.lineIconButton(text(R.string.close_tab, presentation.title),
            Signs.drawable.line_icon_close, tint = ink) { host.close(listOf(tab.id)) }
        val item = LineRows.row(activity, presentation.title, detail ?: presentation.host,
            if (privateMode) Signs.drawable.line_icon_eyeoff else Signs.drawable.line_icon_globe,
            end = cross, tint = ink) { host.open(tab.id) }
        card(tab, item, cross)
        inset(item)
    }

    private fun inset(view: View) = content.addView(view, across().apply { marginStart = insets; marginEnd = insets })
    private fun note(words: String) = inset(activity.lineWords(words, LineType(16f, 22f), ink).apply {
        setPadding(0, context.lineDp(16), 0, context.lineDp(16))
    })

    private var copies: TabTextSearch? = null
    private var lastPrefix: String? = null
    private var savedHits = emptyList<PageHit>()

    private fun hitLabel(prefix: String, count: Int): String =
        if (count == 1) text(R.string.line_tray_hit, prefix) else text(R.string.line_tray_hits, prefix, count)

    private fun findInCopies(prefix: String?) {
        if (lastPrefix == prefix) return
        copies?.cancel()
        lastPrefix = prefix
        savedHits = emptyList()
        if (privateMode || prefix == null || stopped) return
        val search = copies ?: TabTextSearch(HistoryStore.personal(activity), activity.applicationContext.contentResolver)
            .also { copies = it }
        search.find(prefix) { hits ->
            if (!stopped && lastPrefix == prefix && mode == Mode.SEARCH) {
                savedHits = hits
                drawPages()
            }
        }
    }

    private var lastStarQuery: String? = null
    private var stars = emptyList<Pair<String, String>>()

    private fun find() {
        submit = null
        val raw = query
        val prefix = mentionPrefix(raw, privateMode)
        findInCopies(prefix)
        val places = if (!privateMode && raw.startsWith('/')) host.places() else null
        if (places != null) {
            val found = checkNotNull(LineWays.find(places, raw))
            LinePlaces(activity, content, host::openPlace) { replacement ->
                bar.editor.setText(replacement)
                bar.editor.setSelection(replacement.length)
            }.render(places, raw, found)
            bar.submission(text(R.string.line_open), found.opens != null)
            submit = found.opens?.let { way -> { host.openPlace(way) } }
            return
        }
        val words = raw.trim()
        bar.submission(null, words.isNotEmpty())
        if (words.isBlank()) return
        if (!privateMode && lastStarQuery != words) {
            lastStarQuery = words
            stars = emptyList()
            host.searchStars(words) { matches ->
                if (!stopped && mode == Mode.SEARCH && query.trim() == words && lastStarQuery == words) {
                    stars = matches
                    drawPages()
                }
            }
        }
        fun fits(tab: ManualTab) = tab.title.contains(words, true) || tab.address.orEmpty().contains(words, true)
        fun section(id: Int) = inset(activity.lineWords(text(id), LineTypes.row, ink))
        val away = if (privateMode) emptyList() else tabs.snapshot.parked.map { it.value }.filter(::fits)
        if (away.isNotEmpty()) {
            section(R.string.line_tray_away)
            for (tab in away.asReversed()) {
                val shown = host.presentation(tab)
                val detail = if (tabs.snapshot.parkedGroups.any { it.value.id == tab.groupId })
                    text(R.string.line_tray_search_away) else shown.host
                inset(LineRows.row(activity, shown.title, detail, Signs.drawable.line_icon_folder) {
                    bringBack(listOf(tab))
                    if (tabs.snapshot.tabs.any { it.id == tab.id }) host.open(tab.id)
                })
            }
        }
        val recent = if (privateMode) emptyList() else tabs.snapshot.recentlyClosed.filter { it.tabs.any(::fits) }
        if (recent.isNotEmpty()) {
            section(R.string.line_closed_lately)
            recent.asReversed().forEach(::closedRow)
        }
        if (stars.isNotEmpty() && !privateMode) {
            section(R.string.line_stars)
            for ((title, address) in stars.asReversed()) {
                inset(LineRows.row(activity, title, webAddress(address)?.host, Signs.drawable.line_icon_star) {
                    host.openAddress(address)
                })
            }
        }
        val open = lineTabOrder(tabs.snapshot)
        val counts = if (prefix == null) emptyMap() else open.associate { it.id to host.loadedMentions(it.id, prefix) }
        val matches = open.filter { fits(it) || counts.getOrDefault(it.id, 0) > 0 }
        val saved = savedHits.filterNot { hit -> matches.any { it.address == hit.address } }
        if (saved.isNotEmpty()) {
            section(R.string.line_tray_saved_copies)
            for (hit in saved.asReversed()) {
                inset(LineRows.row(activity, hit.title.ifBlank { hit.address }, hitLabel(words, hit.count),
                    Signs.drawable.line_icon_globe) { host.openAddress(hit.address) })
            }
        }
        if (matches.isNotEmpty()) {
            section(R.string.line_open_now)
            for (tab in matches.asReversed()) {
                val shown = host.presentation(tab)
                val mentions = counts[tab.id]?.takeIf { it > 0 }?.let { hitLabel(words, it) }
                inset(LineRows.row(activity, shown.title, mentions ?: shown.host, Signs.drawable.line_icon_globe, tint = ink) {
                    host.open(tab.id)
                })
            }
            submit = { host.open(matches.first().id) }
        } else {
            submit = if (saved.isNotEmpty()) ({ host.openAddress(saved.first().address) }) else ({ host.submit(words) })
            if (stars.isEmpty() && recent.isEmpty() && away.isEmpty() && saved.isEmpty()) {
                inset(LineRows.row(activity, text(R.string.line_search_web, words), text(R.string.line_nothing_matched),
                    Signs.drawable.line_icon_search, tint = ink) { host.submit(words) })
            }
        }
        cards.post { if (!stopped && mode == Mode.SEARCH) cards.fullScroll(FOCUS_DOWN) }
    }

    private fun openGroup(group: TabGroup) {
        if (group.collapsed) host.change { tabs.setGroupCollapsed(group.id, false) }
        groupId = group.id
        changeMode(Mode.GROUP)
    }

    private fun weekly(group: TabGroup): ManualTabView? {
        if (privateMode || !preferences.tabGroupsEnabled) return null
        return (lineHost() as? ManualTabView)?.takeIf { GroupReading.available(it, group.id) }
    }

    private fun groupPage(group: TabGroup) {
        val members = tabs.snapshot.tabs.filter { it.groupId == group.id }
        heading(group.name)
        if (members.any { it.host != null }) header.addView(activity.lineIconButton(text(R.string.line_share_group),
            Signs.drawable.line_icon_share, tint = ink) { host.share(members) })
        header.addView(activity.lineIconButton(text(R.string.switcher_group_actions, group.name),
            Signs.drawable.line_icon_more, tint = ink) { groupMenu(group) })
        val reading = reading(members)
        val minutes = reading?.totalMinutesLeft
        if (minutes != null) {
            val left = resources.getQuantityString(R.plurals.line_tray_left, minutes, minutes)
            note(text(R.string.line_tray_group_time, counted(members.size), left))
        } else note(groupDetail(group, members.size))
        for (member in members) {
            val detail = reading?.rows?.get(member.id)?.let { state ->
                listOfNotNull(host.presentation(member).host, progressName(state.progress)).joinToString(", ")
            }
            localListRow(member, detail)
        }
        weekly(group)?.let { owner ->
            inset(LineRows.row(activity, text(R.string.line_read_every), icon = Signs.drawable.line_icon_clock) {
                GroupReading.open(owner, group.id, false)
            })
        }
        if (!privateMode && members.any { it.host != null } && lineHost()?.services?.giveToTutor != null) {
            inset(LineRows.row(activity, text(R.string.line_multi_tutor_title), icon = Signs.drawable.line_icon_share) {
                tutor(members)
            })
        }
        if (tabs.snapshot.tabs.size < MAX_TABS) inset(LineRows.row(activity, text(R.string.line_new_in_group),
            icon = Signs.drawable.line_icon_plus, tint = ink) { host.addInGroup(group.id) })
    }

    private fun choose() {
        header.addView(activity.lineIconButton(text(R.string.switcher_close), Signs.drawable.line_icon_close,
            tint = ink) { changeMode(normal) })
        heading(text(R.string.line_chosen, selected.size), false)
        val own = lineTabOrder(tabs.snapshot)
        header.addView(LineButtons.button(activity, text(R.string.line_choose_all), LineButtons.Style.SECOND) {
            if (selected.size == own.size) selected.clear() else selected.addAll(own.map { it.id })
            drawPages()
        })
        for (tab in own) {
            val shown = host.presentation(tab)
            val mark = tab.id in selected
            val face = FrameLayout(activity).apply {
                background = activity.lineShape(if (mark) LineFill.marigold else LineFill.tint, 22)
                if (mark) addView(activity.lineIcon(Signs.drawable.line_icon_check, 24, LineWords.onGold),
                    FrameLayout.LayoutParams(context.lineDp(24), context.lineDp(24), Gravity.CENTER))
            }
            inset(LineRows.row(activity, shown.title, shown.host, face = face, tint = ink) {
                if (!selected.add(tab.id)) selected.remove(tab.id)
                drawPages()
            }.apply { isSelected = mark; awayRows["t:${tab.id}"] = this })
        }
        others.forEach(::sharedListRow)
        val chosen = own.filter { it.id in selected }
        if (chosen.isEmpty()) return
        val ids = chosen.map { it.id }
        val buttons = mutableListOf<View>()
        fun button(label: String, action: () -> Unit) {
            buttons.add(LineButtons.button(activity, label, LineButtons.Style.SECOND, action))
        }
        if (preferences.tabGroupsEnabled) button(text(R.string.line_group_chosen)) { chooseGroup(ids) }
        if (!privateMode) button(text(R.string.switcher_bookmark)) { host.bookmark(chosen); changeMode(normal) }
        if (!privateMode && chosen.any { it.host != null }) {
            button(text(R.string.line_multi_later)) { readLater(chosen) }
            if (lineHost()?.services?.giveToTutor != null) {
                val label = if (chosen.size == 1) text(R.string.line_multi_tutor_title)
                    else text(R.string.line_multi_tutor, number(chosen.size))
                button(label) { tutor(chosen) }
            }
        }
        if (!privateMode) button(text(R.string.line_tray_away)) { putAway(chosen) }
        if (chosen.any { it.host != null }) button(text(R.string.switcher_share_links)) { host.share(chosen) }
        button(text(R.string.line_close_chosen, chosen.size)) {
            changeMode(normal)
            host.close(ids, R.string.switcher_tabs_closed)
        }
        val target = if (large) content else controls
        buttons.chunked(2).forEach { row ->
            target.addView(LineButtons.pair(activity, row.first(), row.getOrNull(1)), across().apply {
                marginStart = insets
                marginEnd = insets
            })
        }
    }

    private fun ownerPages(pages: List<ManualTab>): List<Pair<String, String>> {
        if (!foreground()) return emptyList()
        val active = tabs.snapshot.tabs.associateBy(ManualTab::id)
        if (pages.any { active[it.id] != it }) return emptyList()
        return pages.mapNotNull { page ->
            val address = page.address?.takeIf { page.host != null }?.let(::historyAddress) ?: return@mapNotNull null
            host.presentation(page).title to address
        }
    }

    private fun readLater(pages: List<ManualTab>) {
        val selected = ownerPages(pages)
        if (selected.isEmpty()) return
        val store = HistoryStore.personal(activity)
        changeMode(normal)
        store.addReadingListBatch(selected) { result ->
            if (stopped || privateMode) return@addReadingListBatch
            val batch = result.getOrNull()
            if (batch == null) { notice(text(R.string.library_error)); return@addReadingListBatch }
            when (val size = batch.count) {
                0 -> notice(text(R.string.line_multi_present))
                else -> {
                    val message = if (size == 1) text(R.string.line_multi_added_one)
                        else text(R.string.line_multi_added, counted(size))
                    notice(message, text(R.string.library_undo)) {
                        if (foreground()) store.undoReadingListBatch(batch) { answer ->
                            if (answer.isFailure) notice(text(R.string.library_error))
                        }
                    }
                }
            }
        }
    }

    private var giving = false

    private fun tutor(pages: List<ManualTab>) {
        val owner = lineHost() ?: return
        val services = owner.services
        val give = services.giveToTutor ?: return
        val selected = ownerPages(pages)
        if (giving || selected.isEmpty() || owner.page?.isPrivate == true) return
        giving = true
        if (mode == Mode.CHOOSE) changeMode(normal)
        give(TutorNote(selected)) { receipt -> post {
            giving = false
            if (stopped || privateMode || lineHost() !== owner || owner.services !== services) return@post
            if (receipt == null) notice(text(R.string.library_error))
            else notice(text(R.string.line_multi_sent), text(R.string.library_undo)) {
                if (foreground() && lineHost() === owner && owner.services === services) receipt.undo()
            }
        } }
    }

    private fun closedRow(entry: ClosedTabs) {
        val page = entry.tabs.firstOrNull()
        val label = if (entry.isGroup) entry.groups.firstOrNull()?.name else page?.title?.takeIf { it.isNotBlank() }
        val title = label ?: page?.host ?: text(R.string.new_tab)
        val base = if (entry.isGroup) text(R.string.line_tray_group_count, number(entry.tabs.size))
            else if (entry.tabs.size > 1) this@LinePages.title(entry.tabs.size) else page?.host
        val detail = entry.closedAt?.let { time ->
            val clock = android.text.format.DateFormat.getTimeFormat(activity).format(java.util.Date(time))
            if (base == null) clock else text(R.string.line_tray_closed_at, base, clock)
        } ?: base
        inset(LineRows.row(activity, title, detail,
            if (entry.isGroup) Signs.drawable.line_icon_folder else Signs.drawable.line_icon_clock,
            end = activity.lineIconButton(text(R.string.line_bring_back), Signs.drawable.line_icon_undo) {
                host.restore(entry)
            }) { host.restore(entry) })
    }

    private fun closed() {
        heading(text(R.string.line_closed_lately))
        if (!privateMode) {
            val entries = tabs.snapshot.recentlyClosed
            entries.forEach(::closedRow)
            TabTimeLabels.restoreWindow(entries.map { it.closedAt }, System.currentTimeMillis())?.let { window ->
                val label = when (window.kind) {
                    ClosedTabsWindowKind.TODAY -> R.string.line_tray_bulk_today
                    ClosedTabsWindowKind.THIS_MORNING -> R.string.line_tray_bulk_morning
                    ClosedTabsWindowKind.YESTERDAY -> R.string.line_tray_bulk_yesterday
                }
                val batch = entries.filter { window.contains(it.closedAt) }
                inset(LineButtons.button(activity, text(label)) {
                    var restored = false
                    host.change { restored = tabs.restoreAll(batch) }
                    if (restored) changeMode(normal) else notice(text(R.string.line_tray_limit))
                })
            }
        }
        note(text(R.string.line_closed_private))
    }

    private val inactiveDays get() = BrowserPreferences.from(activity)[BrowserPreferences.InactiveTabsDays].days

    private fun forgottenState(shown: Boolean = false): ForgottenTabsState {
        if (privateMode) return ForgottenTabsState()
        // The task controller's private tray has separate opaque references. Only owner pages are candidates here.
        return ForgottenTabs.evaluate(
            tabs.snapshot.tabs, privateMode, System.currentTimeMillis(), inactiveDays, preferences.forgottenSince,
            soundingIds = host.soundingIds(), excludedIds = setOfNotNull(tabs.snapshot.selected), rowShown = shown,
        )
    }

    private fun foreground() = !stopped && !privateMode && activity.hasWindowFocus() &&
        isAttachedToWindow && isShown && windowVisibility == VISIBLE && !activity.isFinishing &&
        !activity.isDestroyed && activity.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == false

    private fun rememberSince(value: Long?) {
        try { preferences.forgottenSince = value } catch (_: java.io.IOException) {
            notice(text(R.string.tab_save_failed))
        }
    }

    private fun reminder() {
        if (privateMode) return
        val state = forgottenState()
        if (state.ids.isEmpty()) {
            if (state.forgottenSince == null && preferences.forgottenSince != null && foreground()) rememberSince(null)
            return
        }
        val row = LineRows.row(activity, forgottenTitle(state.ids.size), state.putAwayAt?.let { deadline(it, state.ids.size) },
            end = LineButtons.button(activity, text(R.string.line_look_pages), LineButtons.Style.SECOND) {
                changeMode(Mode.FORGOTTEN)
            }) { changeMode(Mode.FORGOTTEN) }
        inset(row)
        // Scrolling off-screen rows into view starts the reminder, never constructing the tray in the background.
        val listener = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (row.parent !== content || stopped || !row.isAttachedToWindow) return true
                if (!foreground() || !row.getGlobalVisibleRect(Rect())) return true
                if (row.viewTreeObserver.isAlive) row.viewTreeObserver.removeOnPreDrawListener(this)
                row.post {
                    if (row.parent !== content || !foreground()) return@post
                    val live = forgottenState(true)
                    if (live.ids != state.ids) { drawPages(); return@post }
                    if (live.dueIds.isNotEmpty()) {
                        putAway(tabs.snapshot.tabs.filter { it.id in live.dueIds })
                    } else if (live.forgottenSince != state.forgottenSince) {
                        rememberSince(live.forgottenSince)
                        if (preferences.forgottenSince == live.forgottenSince) drawPages()
                    }
                }
                return true
            }
        }
        row.addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnPreDrawListener(listener)
            }
        })
        row.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun day(time: Long) = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("d MMMM"))

    private fun deadline(time: Long, size: Int) =
        text(if (size == 1) R.string.line_tray_by_one else R.string.line_tray_by, day(time))

    private fun forgottenTitle(count: Int) = if (count == 1) text(R.string.line_forgotten_one)
        else text(R.string.line_forgotten, count)

    private fun forgotten() {
        val state = forgottenState()
        val forgotten = tabs.snapshot.tabs.filter { it.id in state.ids }
        val reading = reading(forgotten)
        heading(forgottenTitle(forgotten.size))
        inactiveDays?.let { note(text(R.string.line_not_recent, it)) }
        for (page in forgotten) {
            val last = text(R.string.line_tray_last, day(page.lastTouchedAt))
            val progress = reading?.rows?.get(page.id)
            val detail = when {
                progress?.neverScrolled == true -> text(R.string.line_tray_unscrolled)
                progress?.fullMinutes != null -> resources.getQuantityString(R.plurals.line_tray_minutes,
                    progress.fullMinutes, progress.fullMinutes)
                else -> null
            }
            localListRow(page, listOfNotNull(last, detail).joinToString(", "))
            val star = if (page.host == null) null else LineButtons.button(activity,
                text(R.string.line_reader_star), LineButtons.Style.SECOND) { host.bookmark(listOf(page)) }
            val away = LineButtons.button(activity, text(R.string.line_tray_away), LineButtons.Style.SECOND) {
                if (page.id in forgottenState().ids) putAway(listOf(page))
            }
            inset(if (star == null) away else LineButtons.pair(activity, star, away))
        }
        if (forgotten.isEmpty()) return
        state.putAwayAt?.let { note(deadline(it, forgotten.size)) }
        val keep = LineButtons.button(activity, text(R.string.line_keep_open), LineButtons.Style.SECOND) {
            val live = forgottenState().ids
            host.change { tabs.keepOpen(live.toSet()) }
            if (forgottenState().ids.isEmpty()) rememberSince(null)
            changeMode(normal)
        }
        val away = when (forgotten.size) {
            1 -> text(R.string.line_tray_away)
            2 -> text(R.string.line_tray_both)
            else -> text(R.string.line_tray_put_all, number(forgotten.size))
        }
        inset(LineButtons.pair(activity, keep, LineButtons.button(activity, away) {
            if (state.ids == forgottenState().ids) putAway(forgotten) else drawPages()
        }))
    }

    private var positionsKey: List<Pair<String, String?>>? = null
    private var readingSummary: LineReadingSummary? = null

    private fun reading(members: List<ManualTab>): LineReadingSummary? {
        if (privateMode || stopped || members.isEmpty()) return null
        val key = members.map { it.id to it.address }
        if (positionsKey == key) return readingSummary
        positionsKey = key
        readingSummary = null
        HistoryStore.personal(activity).query({
            lineReadingSummary(members, privateMode) { address ->
                historyAddress(address)?.let(::readingPosition)
            }
        }) { result ->
            if (!stopped && positionsKey === key && (mode == Mode.FORGOTTEN || mode == Mode.GROUP)) {
                readingSummary = result.getOrNull()
                drawPages()
            }
        }
        return null
    }

    private fun progressName(state: ReadState): String = text(when (state) {
        ReadState.NOT_OPENED -> R.string.line_tray_unopened
        ReadState.BEGUN -> R.string.line_tray_begun
        ReadState.HALF -> R.string.line_tray_half
        ReadState.NEARLY -> R.string.line_tray_nearly
        ReadState.READ -> R.string.line_tray_read
    })

    private inner class Options(val column: LinearLayout) {
        fun item(label: String, sign: Int, detail: String? = null, action: () -> Unit) {
            column.addView(LineRows.row(activity, label, detail, sign) {
                val current = dialog ?: return@row
                dialog = null
                current.dismiss()
                if (!stopped) action()
            })
        }
    }

    private fun sheet(label: String, subtitle: String? = null, build: Options.() -> Unit) {
        if (stopped || activity.isFinishing || activity.isDestroyed) return
        dialog?.dismiss()
        val options = Options(column()).apply(build)
        val next = LineSheet(activity, label, options.column, subtitle)
        if (privateMode) next.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        next.setOnDismissListener {
            if (dialog === next) dialog = null
            if (!stopped && dirty) drawPages()
        }
        dialog = next
        next.show()
    }

    private fun pageMenu() = sheet(text(R.string.line_list_pages)) {
        liveTask?.let { column.addView(taskCard(it, true), across()) }
        if (tabs.snapshot.tabs.isNotEmpty()) item(text(R.string.line_choose_pages), Signs.drawable.line_icon_check,
            text(R.string.line_choose_note)) { changeMode(Mode.CHOOSE) }
        if (preferences.tabGroupsEnabled && privateMode && tabs.snapshot.groups.isNotEmpty()) {
            item(text(R.string.line_all_groups), Signs.drawable.line_icon_folder) { privateGroups() }
        }
        if (!privateMode && preferences.tabGroupsEnabled) {
            item(text(R.string.line_all_groups), Signs.drawable.line_icon_folder) { allGroups() }
            item(text(R.string.line_tray_sort), Signs.drawable.line_icon_spark) { suggestSorting() }
        }
        if (!privateMode && (tabs.snapshot.parked.isNotEmpty() || tabs.snapshot.parkedGroups.isNotEmpty())) {
            item(text(R.string.line_tray_away), Signs.drawable.line_icon_folder) { allGroups() }
        }
        if (!privateMode && tabs.snapshot.recentlyClosed.isNotEmpty()) item(text(R.string.line_closed_lately),
            Signs.drawable.line_icon_undo, text(R.string.line_private_final)) { changeMode(Mode.CLOSED) }
        if (!privateMode && preferences.lockPrivateTabs && others.any { !it.locked }) {
            item(text(R.string.line_lock_now), Signs.drawable.line_icon_eyeoff) { host.lockPrivateNow() }
        }
        if (host.privateAvailable || privateMode) item(text(if (privateMode) R.string.switcher_personal else R.string.switcher_private),
            if (privateMode) Signs.drawable.line_icon_user else Signs.drawable.line_icon_eyeoff) { host.switchProfile() }
        val count = tabs.snapshot.tabs.size + others.size
        if (count > 0) item(text(R.string.line_close_group, count), Signs.drawable.line_icon_close,
            when {
                privateMode -> text(R.string.line_private_final)
                others.isNotEmpty() -> text(R.string.line_restore_personal)
                else -> text(R.string.line_restore_note)
            }) {
            val before = tabs.snapshot
            val remote = others.map { it.key }
            fun closePages() {
                if (stopped || tabs.snapshot !== before || others.map { it.key } != remote) return
                remote.forEach { host.closeShared(it) }
                host.closeAll()
            }
            val task = liveTask
            if (task == null) closePages() else {
                sheet(text(R.string.line_tray_close_question, count), text(R.string.line_tray_task_stays, task.title)) {
                    item(text(R.string.line_close_group, count), Signs.drawable.line_icon_close) { closePages() }
                    item(text(R.string.line_tray_sort_cancel), Signs.drawable.line_icon_back) { }
                }
            }
        }
    }

    private fun tileMenu(tab: ManualTab) = sheet(host.presentation(tab).title) {
        item(text(if (tab.pinned) R.string.switcher_unpin else R.string.switcher_pin), Signs.drawable.line_icon_pin) {
            host.change { tabs.pin(tab.id, !tab.pinned) }
        }
        if (preferences.tabGroupsEnabled) item(text(R.string.switcher_add_to_group), Signs.drawable.line_icon_folder) {
            chooseGroup(listOf(tab.id))
        }
        if (!privateMode) item(text(R.string.line_tray_away), Signs.drawable.line_icon_down) { putAway(listOf(tab)) }
        if (!privateMode && host.privateAvailable) item(text(R.string.switcher_move_private), Signs.drawable.line_icon_eyeoff) {
            host.moveToPrivate(listOf(tab))
        }
        item(text(R.string.switcher_close), Signs.drawable.line_icon_close) { host.close(listOf(tab.id)) }
    }

    private fun chooseGroup(ids: List<String>) = sheet(text(R.string.switcher_add_to_group)) {
        item(text(R.string.switcher_new_group), Signs.drawable.line_icon_plus) { nameGroup(null, ids) }
        for (group in tabs.snapshot.groups) item(group.name, Signs.drawable.line_icon_folder) {
            host.change { tabs.addToGroup(ids, group.id) }
            changeMode(normal)
        }
    }

    private fun number(value: Int): String =
        resources.getStringArray(R.array.line_tray_numbers).getOrNull(value) ?: value.toString()

    private fun counted(value: Int): String = if (value == 1) title(1)
        else text(R.string.line_tray_pages, number(value)).replaceFirstChar { it.titlecase() }

    private fun groupDetail(group: TabGroup, count: Int): String {
        val settings = weekly(group)?.groupSource(group.id, false)?.settings()
        if (settings?.enabled == true) {
            val days = java.time.DayOfWeek.entries.filter { settings.weekdays and (1 shl it.ordinal) != 0 }
            val display = days.joinToString(", ") {
                it.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) + "s"
            }
            return text(R.string.line_read_summary, count, display)
        }
        val age = TabTimeLabels.groupAge(group.madeAt, System.currentTimeMillis()) ?: return title(count)
        fun dated(pattern: String) = age.date.format(java.time.format.DateTimeFormatter.ofPattern(pattern))
        val since = when (age.kind) {
            TabGroupAgeKind.TODAY -> text(R.string.line_tray_group_today)
            TabGroupAgeKind.YESTERDAY -> text(R.string.line_tray_group_yesterday)
            TabGroupAgeKind.WEEKDAY -> dated("EEEE")
            TabGroupAgeKind.DATE -> dated("d MMMM")
            TabGroupAgeKind.MONTH -> dated("MMMM")
        }
        return text(if (group.fromTrail) R.string.line_tray_group_trail else R.string.line_tray_group_since,
            title(count), since)
    }

    private fun allGroups() {
        if (privateMode) return
        changeMode(Mode.GROUPS)
    }

    private fun groupsPage() {
        if (privateMode) return
        heading(text(R.string.line_tray_groups))
        header.addView(activity.lineIconButton(text(R.string.line_tray_sort), Signs.drawable.line_icon_spark) {
            suggestSorting()
        })
        header.addView(activity.lineIconButton(text(R.string.line_tray_new_group), Signs.drawable.line_icon_plus) {
            nameGroup(null)
        })
        val snapshot = tabs.snapshot
        val bands = TabGroupsPage(activity)
        for (group in snapshot.groupsByUse()) {
            val members = snapshot.tabs.filter { it.groupId == group.id }
            awayRows["g:${group.id}"] = bands.band(group, members, groupDetail(group, members.size), { host.presentation(it).title },
                { openGroup(group) }, { groupMenu(group) }, { host.open(it.id) })
        }
        content.addView(bands, across())
        liveTask?.let { inset(taskCard(it, true)) }
        inset(activity.lineWords(text(R.string.line_tray_away), LineTypes.section, ink))
        val hidden = snapshot.parkedGroups.map { it.value.id }.toSet()
        for (record in snapshot.parkedGroups.sortedByDescending { it.putAwayAt }) {
            val group = record.value
            val pages = snapshot.parked.filter { it.value.groupId == group.id }.map { it.value }
            fun restore() = bringBack(pages, group)
            val open = LineButtons.button(activity, text(R.string.line_tray_open), LineButtons.Style.SECOND) { restore() }
            awayButtons["g:${group.id}"] = open
            inset(LineRows.row(activity, group.name, groupDetail(group, pages.size), Signs.drawable.line_icon_folder,
                end = open) { restore() }.also { awayRows["p:g:${group.id}"] = it })
        }
        val singles = snapshot.parked.filterNot { it.value.groupId in hidden }
        if (singles.isNotEmpty()) {
            inset(activity.lineWords(text(R.string.line_tray_singles), LineTypes.row, ink))
            for (entry in singles.sortedByDescending { it.putAwayAt }) {
                val page = entry.value
                val view = host.presentation(page)
                inset(LineRows.row(activity, view.title, view.host, Signs.drawable.line_icon_globe,
                    end = LineButtons.button(activity, text(R.string.line_tray_open), LineButtons.Style.SECOND) {
                        bringBack(listOf(page))
                    }) { bringBack(listOf(page)) })
            }
        } else if (snapshot.parkedGroups.isEmpty()) note(text(R.string.line_tray_empty))
    }

    private fun notice(label: String, button: String? = null, retainForAction: Boolean = false, action: () -> Unit = {}): View? {
        if (stopped || privateMode) return null
        undo.removeAllViews()
        val row = horizontal()
        row.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        row.setPaddingRelative(insets, 0, insets, 0)
        row.minimumHeight = context.lineDp(52)
        row.addView(activity.lineWords(label, LineType(17f, 22f)), space())
        var used = false
        if (button != null) row.addView(LineButtons.button(activity, button, LineButtons.Style.NOTE) {
            if (!used && !stopped && row.parent === undo) {
                used = true
                if (!retainForAction) undo.removeView(row)
                action()
            }
        })
        undo.addView(row, across())
        undo.postDelayed({ if (row.parent === undo) undo.removeView(row) }, 6_000)
        return row
    }

    private fun awayKeys(pages: List<ManualTab>, group: TabGroup?) = buildSet {
        pages.forEach { add("t:${it.id}") }
        pages.mapNotNull { it.groupId }.forEach { add("g:$it") }
        group?.let { add("g:${it.id}") }
    }

    private fun afterAway() { if (dirty && !stopped) post { drawPages() } }

    private fun putAway(pages: List<ManualTab>, group: TabGroup? = null) {
        if (stopped || privateMode) return
        val label = group?.name ?: pages.singleOrNull()?.let { host.presentation(it).title }
        changingAway = true
        awayMotion.begin(awayRows.toMap(), awayKeys(pages, group), false, message = undo.getChildAt(0))
        try {
            var moved = false
            host.change { moved = tabs.putAway(pages.map { it.id }.toSet(), group?.id) }
            if (!moved) { awayMotion.finish(); return }
            if (forgottenState().ids.isEmpty()) rememberSince(null)
            if (mode == Mode.FORGOTTEN && forgottenState().ids.isEmpty()) changeMode(normal)
            if (mode == Mode.CHOOSE || mode == Mode.GROUP) changeMode(normal) else drawPages()
            val words = if (label != null) text(R.string.line_tray_moved, label)
                else text(R.string.line_tray_moved_count, counted(pages.size))
            val message = notice(words, text(R.string.line_bring_back), retainForAction = true) { bringBack(pages, group) }
            awayMotion.play(awayRows.toMap(), message, ::afterAway)
        } finally { changingAway = false }
    }

    private fun bringBack(pages: List<ManualTab>, group: TabGroup? = null) {
        if (stopped || privateMode) return
        val label = group?.name ?: pages.singleOrNull()?.let { host.presentation(it).title } ?: title(pages.size)
        val message = undo.getChildAt(0)
        val button = group?.let { awayButtons["g:${it.id}"] }
            ?: (message as? android.view.ViewGroup)?.let { it.getChildAt(it.childCount - 1) }
        val before = awayRows.toMutableMap()
        group?.let { before.remove("p:g:${it.id}")?.let { row -> before["g:${group.id}"] = row } }
        changingAway = true
        awayMotion.begin(before, awayKeys(pages, group), true, button, message)
        try {
            var restored = false
            host.change { restored = tabs.bringBack(pages.map { it.id }.toSet(), group?.id) }
            if (restored) {
                drawPages()
                awayMotion.play(awayRows.toMap(), message) {
                    if (!stopped) notice(text(R.string.line_tray_restored, label))
                    afterAway()
                }
            } else {
                awayMotion.finish()
                notice(text(R.string.line_tray_limit))
            }
        } finally { changingAway = false }
    }

    private fun announceGrouping(edit: TabGroupEdit?) {
        if (edit == null) { notice(text(R.string.line_tray_sort_stale)); return }
        val label = when {
            edit.created > 1 -> text(R.string.line_tray_sort_done, groupCount(edit.created).replaceFirstChar { it.titlecase() })
            edit.created == 1 -> text(R.string.line_tray_sort_one)
            edit.reused != null -> text(R.string.line_tray_sort_added, edit.reused.name)
            else -> text(R.string.line_tray_sort_closed)
        }
        notice(label, text(R.string.library_undo)) {
            var undone = false
            host.change { undone = tabs.undoGrouping(edit) }
            if (!undone) notice(text(R.string.line_tray_sort_stale))
        }
    }

    private class Sorting(val before: TabSnapshot, val plan: TabSortingSuggestion) {
        val names = plan.groups.map { it.nameSuggestions.firstOrNull().orEmpty() }.toMutableList()
        val omitted = mutableSetOf<Int>()
        val duplicates = linkedSetOf<TabSortingDuplicate>()
        val editing = mutableSetOf<Int>()
    }

    private var sorting: Sorting? = null

    private fun groupCount(count: Int) = if (count == 1) text(R.string.line_tray_sort_one_group)
        else text(R.string.line_tray_sort_groups, number(count))

    private fun suggestSorting() {
        if (privateMode) return
        val before = tabs.snapshot
        val excluded = before.tabs.filter { it.host == null }.map { it.id }.toSet()
        sorting = Sorting(before, TabSorting.suggest(before.tabs, false, excluded, host.openerByTab(), before.selected))
        changeMode(Mode.SORT)
    }

    private fun sortPage() {
        val draft = sorting ?: return
        val proposal = draft.plan
        val pages = draft.before.tabs.associateBy { it.id }
        val shown = proposal.groups.indices.filterNot(draft.omitted::contains)
        heading(text(R.string.line_tray_sort_count, counted(proposal.examinedIds.size), groupCount(shown.size)))
        note(text(R.string.line_tray_sort_note))
        for (index in shown) {
            val group = proposal.groups[index]
            val band = LineTiles.Group.entries[index % LineTiles.Group.entries.size].band
            val block = column()
            block.setBackgroundColor(band.of(activity))
            block.setPaddingRelative(insets, activity.lineDp(6), insets, activity.lineDp(10))
            val row = horizontal()
            val name = draft.names[index]
            if (index in draft.editing || name.isEmpty()) {
                val field = LineButtons.field(activity, text(R.string.line_group_name), name)
                field.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
                field.imeOptions = field.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                field.addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: android.text.Editable?) { draft.names[index] = s.toString() }
                })
                row.addView(field, space())
                if (index in draft.editing) field.requestFocus()
            } else {
                row.addView(activity.lineWords(name, LineTypes.section, LineWords.white), space())
                row.addView(activity.lineIconButton(text(R.string.line_tray_sort_rename, name),
                    Signs.drawable.line_icon_pencil, tint = LineWords.white) {
                    draft.editing.clear()
                    draft.editing.add(index)
                    drawPages()
                })
            }
            row.addView(activity.lineIconButton(text(R.string.line_tray_sort_skip), Signs.drawable.line_icon_close,
                tint = LineWords.white) { draft.omitted.add(index); drawPages() })
            block.addView(row, across())
            val detail = group.ids.mapNotNull(pages::get).joinToString(". ") { host.presentation(it).title }
            block.addView(activity.lineWords(detail, LineType(17f, 22f), LineWords.white))
            content.addView(block, across().apply { bottomMargin = activity.lineDp(8) })
        }
        if (shown.isEmpty()) note(text(R.string.line_tray_sort_zero))
        for (copy in proposal.duplicates) {
            val page = pages[copy.keepId] ?: continue
            val chosen = copy in draft.duplicates
            inset(LineRows.row(activity, text(R.string.line_tray_sort_duplicate, host.presentation(page).title),
                text(R.string.line_tray_sort_older), Signs.drawable.line_icon_globe,
                end = LineButtons.button(activity, text(R.string.line_tray_sort_yes),
                    if (chosen) LineButtons.Style.CHOSEN else LineButtons.Style.SECOND) {
                    if (!draft.duplicates.add(copy)) draft.duplicates.remove(copy)
                    drawPages()
                }.apply { isSelected = chosen }))
        }
        if (others.any { it.kind == TabProfileKind.PRIVATE }) note(text(R.string.line_tray_sort_private))
        val cancel = LineButtons.button(activity, text(R.string.line_tray_sort_cancel), LineButtons.Style.SECOND) {
            changeMode(normal)
        }
        val use = if (shown.isNotEmpty() || draft.duplicates.isNotEmpty()) {
            val label = if (draft.omitted.isEmpty() || shown.isEmpty()) text(R.string.line_tray_sort_use)
                else text(R.string.line_tray_sort_use_count, number(shown.size))
            LineButtons.button(activity, label) {
                if (stopped || sorting !== draft || privateMode) return@button
                val blank = shown.firstOrNull { draft.names[it].isBlank() }
                if (blank != null) {
                    draft.editing.clear()
                    draft.editing.add(blank)
                    drawPages()
                    return@button
                }
                val selectedNames = shown.map { draft.names[it] to proposal.groups[it].ids }
                var result: TabGroupEdit? = null
                host.change { result = tabs.useGroups(draft.before, selectedNames, draft.duplicates.toList()) }
                changeMode(normal)
                announceGrouping(result)
            }
        } else null
        controls.addView(LineButtons.pair(activity, cancel, use), across().apply { marginStart = insets; marginEnd = insets })
    }

    private fun privateGroups() = sheet(text(R.string.line_all_groups)) {
        for (group in tabs.snapshot.groups) item(group.name, Signs.drawable.line_icon_folder,
            title(tabs.snapshot.tabs.count { it.groupId == group.id })) { openGroup(group) }
    }

    private fun nameGroup(group: TabGroup?, ids: List<String> = emptyList(), editing: Boolean = false) {
        if (!privateMode && group == null && !editing) {
            val before = tabs.snapshot
            val labels = TabSorting.names(before.tabs.filter { it.id in ids })
            sheet(text(R.string.line_group_prompt)) {
                for (name in labels) item(name, Signs.drawable.line_icon_folder) {
                    var edit: TabGroupEdit? = null
                    host.change { edit = tabs.useGroups(before, listOf(name to ids), colour = nextLineGroupColour(before.groups)) }
                    changeMode(normal)
                    announceGrouping(edit)
                }
                item(text(R.string.line_tray_another), Signs.drawable.line_icon_pencil) { nameGroup(null, ids, true) }
            }
            return
        }
        sheet(text(if (group == null) R.string.line_group_prompt else R.string.line_group_name)) {
            val field = LineButtons.field(activity, text(R.string.line_group_name), group?.name.orEmpty())
            field.id = R.id.tab_switcher_group_name
            field.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
            field.imeOptions = field.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            column.addView(field, across())
            fun save(value: String) {
                val name = value.trim()
                if (name.isBlank()) { field.requestFocus(); return }
                dialog?.dismiss()
                dialog = null
                if (stopped) return
                if (!privateMode && group == null) {
                    val before = tabs.snapshot
                    var edit: TabGroupEdit? = null
                    host.change { edit = tabs.useGroups(before, listOf(name to ids), colour = nextLineGroupColour(before.groups)) }
                    changeMode(normal)
                    announceGrouping(edit)
                    return
                }
                host.change {
                    if (group != null) tabs.renameGroup(group.id, name)
                    else if (ids.isNotEmpty() && ids.all { id -> tabs.snapshot.tabs.any { it.id == id } }) {
                        val created = tabs.createGroup(name, nextLineGroupColour(tabs.snapshot.groups), ids)
                        tabs.setGroupCollapsed(created.id, false)
                    }
                }
                changeMode(normal)
            }
            if (privateMode && group == null) {
                val labels = tabs.snapshot.tabs.filter { it.id in ids }.mapNotNull { it.host }.distinct()
                labels.take(3).forEach { label -> item(label, Signs.drawable.line_icon_folder) { save(label) } }
            }
            val button = activity.lineIconButton(text(R.string.line_group_name), Signs.drawable.line_icon_check,
                tint = LineWords.onGold, fill = LineFill.marigold) { save(field.text.toString()) }
            column.addView(button, LayoutParams(context.lineDp(48), context.lineDp(48)).apply { gravity = Gravity.END })
        }
    }

    private fun groupMenu(group: TabGroup) {
        val members = tabs.snapshot.tabs.filter { it.groupId == group.id }
        sheet(group.name, groupDetail(group, members.size)) {
            weekly(group)?.let { owner ->
                item(text(R.string.line_read_every), Signs.drawable.line_icon_clock) {
                    post { if (!stopped && weekly(group) === owner) GroupReading.open(owner, group.id, false) }
                }
            }
            if (!privateMode) item(text(R.string.line_tray_away), Signs.drawable.line_icon_down) { putAway(members, group) }
            item(text(R.string.line_group_name), Signs.drawable.line_icon_pencil) { nameGroup(group) }
            item(text(R.string.line_fold_group), Signs.drawable.line_icon_collapse, text(R.string.line_fold_note)) {
                host.change { tabs.setGroupCollapsed(group.id, true) }
                changeMode(normal)
            }
            if (tabs.snapshot.tabs.size < MAX_TABS) item(text(R.string.line_new_in_group), Signs.drawable.line_icon_plus) {
                host.addInGroup(group.id)
            }
            if (members.any { it.host != null }) item(text(R.string.line_share_group), Signs.drawable.line_icon_share) {
                host.share(members)
            }
            item(text(R.string.line_split_group), Signs.drawable.line_icon_split, text(R.string.line_split_note)) {
                host.change { tabs.ungroup(group.id) }
                changeMode(normal)
            }
            item(text(R.string.line_close_group, members.size), Signs.drawable.line_icon_close,
                text(if (privateMode) R.string.line_private_final else R.string.line_restore_note)) {
                host.closeGroup(group.id)
                changeMode(normal)
            }
        }
    }

    fun undo(entry: ClosedTabs?) {
        undo.removeAllViews()
        if (privateMode || entry == null) return
        val tab = entry.tabs.firstOrNull()
        val title = entry.groups.firstOrNull()?.name?.takeIf { entry.isGroup }
            ?: tab?.title?.takeIf(String::isNotBlank) ?: tab?.host ?: text(R.string.new_tab)
        val row = horizontal()
        row.setPaddingRelative(insets, 0, insets, 0)
        row.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        row.addView(activity.lineWords(title.take(1), LineTypes.second).apply {
            gravity = Gravity.CENTER
            background = activity.lineShape(LineFill.tint, 4)
        }, LayoutParams(activity.lineDp(28), activity.lineDp(28)))
        val message = if (entry.tabs.size > 1 && !entry.isGroup) text(R.string.switcher_tabs_closed)
            else text(R.string.line_pages_close, title)
        row.addView(activity.lineWords(message, LineType(17f, 22f)).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, space().apply { marginStart = activity.lineDp(10) })
        row.addView(LineButtons.button(activity, text(R.string.line_bring_back), LineButtons.Style.NOTE) {
            host.restore(entry)
        }.apply { id = R.id.tab_switcher_undo })
        undo.addView(row, across())
    }
}
