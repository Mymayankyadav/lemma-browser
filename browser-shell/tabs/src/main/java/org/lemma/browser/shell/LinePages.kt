// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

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
import org.lemma.browser.shell.chrome.LineDestinations

/** The switcher's line presentation. All reads and changes still go through its original owner. */
internal class LinePages(
    private val activity: Activity, private val privateMode: Boolean, private val preferences: TabPreferences,
    private val tabs: ManualTabs, private val host: TabSwitcher.Host,
    private val backToPage: () -> Unit,
) : LinearLayout(activity) {
    private enum class Mode { GRID, LIST, CHOOSE, SEARCH, GROUP, CLOSED, FORGOTTEN }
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
    private val total get() = tabs.snapshot.tabs.size + others.size
    private var boundCount = -1
    private var previousCount = 0
    private val cells = mutableMapOf<String, LineTiles.Cell>()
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
        if (mode == Mode.CHOOSE && next != Mode.CHOOSE) selected.clear()
        if (next == Mode.LIST || next == Mode.GRID) normal = next
        mode = next
        cards.scrollTo(0, 0)
        drawPages()
    }

    fun drawPages() {
        if (stopped) return
        if (cards.isTracking || dialog != null) { dirty = true; return }
        dirty = false
        selected.retainAll(tabs.snapshot.tabs.map { it.id }.toSet())
        if (mode == Mode.GROUP && tabs.snapshot.groups.none { it.id == groupId }) mode = normal
        if (total != boundCount && !bar.expanded) bindBar()
        remote.values.forEach { it(null) }
        remote.clear()
        previous = if (mode == Mode.GRID && total != previousCount) cells.mapNotNull { (ref, cell) ->
            val child = cell.view
            val parent = child.parent as? View ?: return@mapNotNull null
            if (!child.isLaidOut) return@mapNotNull null
            ref to Rect(child.left, parent.top + child.top, child.right, parent.top + child.bottom)
        }.toMap() else emptyMap()
        cells.clear()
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
        }
        if (previous.isNotEmpty()) {
            val returning = total > previousCount
            val live = cells.toMap()
            val bounds = previous
            cards.post {
                if (!stopped && previous === bounds && mode == Mode.GRID) {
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
        val rows = order.render(mixed.map { ref ->
            LinePageRows.Item(ref, mine[ref]?.groupId?.takeIf(groups::containsKey))
        }, if (large) 1 else 2)
        var lastGroup: String? = null
        for (row in rows) {
            val group = groups[row.group]
            val colour = group?.let { LineTiles.Group.stored(it.colour.name) }
            val afterGroup = lastGroup != null && group == null
            if (group != null && group.id != lastGroup && mode == Mode.GRID) {
                val count = own.count { it.groupId == group.id }
                val head = LineTiles.head(activity, group.name, checkNotNull(colour), count) { openGroup(group) }
                head.id = R.id.tab_switcher_group
                head.setOnLongClickListener { groupMenu(group); true }
                content.addView(head)
                cards.cards.add(TabSwitcherGestures.Card(head, group.id, null, groupId = group.id))
            }
            lastGroup = group?.id
            if (group?.collapsed == true && mode == Mode.GRID) continue
            val line = horizontal().apply { isBaselineAligned = false }
            for (ref in row.refs) {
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
        if (!privateMode) {
            val count = inactive().size
            if (count > 0) inset(LineRows.row(activity, forgottenTitle(count), end =
                LineButtons.button(activity, text(R.string.line_look_pages), LineButtons.Style.SECOND) {
                    changeMode(Mode.FORGOTTEN)
                }))
        }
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
                    head.setOnLongClickListener { groupMenu(group); true }
                    content.addView(head, across().apply {
                        setMargins(activity.lineDp(14), if (content.childCount == 0) 0 else activity.lineDp(8), activity.lineDp(14), 0)
                    })
                    cards.cards.add(TabSwitcherGestures.Card(head, group.id, null, group.id))
                }
                if (group?.collapsed == true) continue
                val row = LineTiles.sidePage(activity, host.presentation(tab).title,
                    tab.id == tabs.snapshot.selected, privateMode) { host.open(tab.id) }
                row.id = R.id.tab_switcher_tab
                row.tag = tab.id
                row.setOnLongClickListener { tileMenu(tab); true }
                cards.cards.add(TabSwitcherGestures.Card(row, tab.id, tab.id, tab.groupId, menuAnchor = row))
                content.addView(row, across().apply {
                    marginStart = activity.lineDp(if (group != null) 32 else 14)
                    marginEnd = activity.lineDp(14)
                })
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
        remote[tile.key] = { label -> cell.showTitle(label?.takeUnless { tile.locked } ?: fallback) }
        return cell
    }

    private fun sharedListRow(tile: SharedTile) {
        val secret = tile.kind == TabProfileKind.PRIVATE
        val fallback = text(if (secret) R.string.b60_private_tile_number else R.string.b60_personal_tile_number, tile.number)
        val name = activity.lineWords(fallback, LineTypes.row, ink)
        val item = horizontal()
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

    private fun localListRow(tab: ManualTab) {
        val presentation = host.presentation(tab)
        val cross = activity.lineIconButton(text(R.string.close_tab, presentation.title),
            Signs.drawable.line_icon_close, tint = ink) { host.close(listOf(tab.id)) }
        val item = LineRows.row(activity, presentation.title, presentation.host,
            if (privateMode) Signs.drawable.line_icon_eyeoff else Signs.drawable.line_icon_globe,
            end = cross, tint = ink) { host.open(tab.id) }
        card(tab, item, cross)
        inset(item)
    }

    private fun inset(view: View) = content.addView(view, across().apply { marginStart = insets; marginEnd = insets })
    private fun note(words: String) = inset(activity.lineWords(words, LineType(16f, 22f), ink).apply {
        setPadding(0, context.lineDp(16), 0, context.lineDp(16))
    })

    private var lastStarQuery: String? = null
    private var stars = emptyList<Pair<String, String>>()

    private fun find() {
        submit = null
        val raw = query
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
        val matches = lineTabOrder(tabs.snapshot).filter(::fits)
        if (matches.isNotEmpty()) {
            section(R.string.line_open_now)
            for (tab in matches.asReversed()) {
                val shown = host.presentation(tab)
                inset(LineRows.row(activity, shown.title, shown.host, Signs.drawable.line_icon_globe, tint = ink) {
                    host.open(tab.id)
                })
            }
            submit = { host.open(matches.first().id) }
        } else {
            submit = { host.submit(words) }
            if (stars.isEmpty() && recent.isEmpty()) {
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

    private fun groupPage(group: TabGroup) {
        val members = tabs.snapshot.tabs.filter { it.groupId == group.id }
        heading(group.name)
        if (members.any { it.host != null }) header.addView(activity.lineIconButton(text(R.string.line_share_group),
            Signs.drawable.line_icon_share, tint = ink) { host.share(members) })
        header.addView(activity.lineIconButton(text(R.string.switcher_group_actions, group.name),
            Signs.drawable.line_icon_more, tint = ink) { groupMenu(group) })
        note(title(members.size))
        members.forEach(::localListRow)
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
            }.apply { isSelected = mark })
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

    private fun closedRow(entry: ClosedTabs) {
        val page = entry.tabs.firstOrNull()
        val label = if (entry.isGroup) entry.groups.firstOrNull()?.name else page?.title?.takeIf { it.isNotBlank() }
        val title = label ?: page?.host ?: text(R.string.new_tab)
        val detail = if (entry.isGroup || entry.tabs.size > 1) this@LinePages.title(entry.tabs.size) else page?.host
        inset(LineRows.row(activity, title, detail,
            if (entry.isGroup) Signs.drawable.line_icon_folder else Signs.drawable.line_icon_clock,
            end = activity.lineIconButton(text(R.string.line_bring_back), Signs.drawable.line_icon_undo) {
                host.restore(entry)
            }) { host.restore(entry) })
    }

    private fun closed() {
        heading(text(R.string.line_closed_lately))
        if (!privateMode) tabs.snapshot.recentlyClosed.forEach(::closedRow)
        note(text(R.string.line_closed_private))
    }

    private fun inactive() = if (privateMode) emptyList() else {
        val days = preferences.inactiveTabsDays ?: 14
        tabs.inactiveTabs(days).filter { it.id != tabs.snapshot.selected }
    }

    private fun forgottenTitle(count: Int) = if (count == 1) text(R.string.line_forgotten_one)
        else text(R.string.line_forgotten, count)

    private fun forgotten() {
        val forgotten = inactive()
        heading(forgottenTitle(forgotten.size))
        note(text(R.string.line_not_recent, preferences.inactiveTabsDays ?: 14))
        for (page in forgotten) {
            localListRow(page)
            if (page.host != null) inset(LineButtons.button(activity, text(R.string.line_reader_star), LineButtons.Style.SECOND) {
                host.bookmark(listOf(page))
            })
        }
        inset(LineButtons.button(activity, text(R.string.line_keep_open)) {
            host.change { forgotten.forEach { tabs.touch(it.id) } }
            changeMode(normal)
        })
    }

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
        if (tabs.snapshot.tabs.isNotEmpty()) item(text(R.string.line_choose_pages), Signs.drawable.line_icon_check,
            text(R.string.line_choose_note)) { changeMode(Mode.CHOOSE) }
        if (preferences.tabGroupsEnabled && tabs.snapshot.groups.isNotEmpty()) {
            item(text(R.string.line_all_groups), Signs.drawable.line_icon_folder) { allGroups() }
        }
        if (!privateMode && tabs.snapshot.recentlyClosed.isNotEmpty()) item(text(R.string.line_closed_lately),
            Signs.drawable.line_icon_undo, text(R.string.line_private_final)) { changeMode(Mode.CLOSED) }
        if (!privateMode && preferences.lockPrivateTabs && others.any { !it.locked }) {
            item(text(R.string.line_lock_now), Signs.drawable.line_icon_eyeoff) { host.lockPrivateNow() }
        }
        if (host.privateAvailable || privateMode) item(text(if (privateMode) R.string.switcher_personal else R.string.switcher_private),
            if (privateMode) Signs.drawable.line_icon_user else Signs.drawable.line_icon_eyeoff) { host.switchProfile() }
        if (total > 0) item(text(R.string.line_close_group, total), Signs.drawable.line_icon_close,
            when {
                privateMode -> text(R.string.line_private_final)
                others.isNotEmpty() -> text(R.string.line_restore_personal)
                else -> text(R.string.line_restore_note)
            }) {
            val remoteTabs = others
            remoteTabs.forEach { host.closeShared(it.key) }
            host.closeAll()
        }
    }

    private fun tileMenu(tab: ManualTab) = sheet(host.presentation(tab).title) {
        item(text(if (tab.pinned) R.string.switcher_unpin else R.string.switcher_pin), Signs.drawable.line_icon_pin) {
            host.change { tabs.pin(tab.id, !tab.pinned) }
        }
        if (preferences.tabGroupsEnabled) item(text(R.string.switcher_add_to_group), Signs.drawable.line_icon_folder) {
            chooseGroup(listOf(tab.id))
        }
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

    private fun allGroups() = sheet(text(R.string.line_all_groups)) {
        for (group in tabs.snapshot.groups) item(group.name, Signs.drawable.line_icon_folder,
            title(tabs.snapshot.tabs.count { it.groupId == group.id })) { openGroup(group) }
    }

    private fun nameGroup(group: TabGroup?, ids: List<String> = emptyList()) {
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
                host.change {
                    if (group != null) tabs.renameGroup(group.id, name)
                    else if (ids.isNotEmpty() && ids.all { id -> tabs.snapshot.tabs.any { it.id == id } }) {
                        val created = tabs.createGroup(name, nextLineGroupColour(tabs.snapshot.groups), ids)
                        tabs.setGroupCollapsed(created.id, false)
                    }
                }
                changeMode(normal)
            }
            if (group == null) {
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
        sheet(group.name, title(members.size)) {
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
