// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.newtab.LineTask

import org.lemma.browser.shell.chrome.v12PopupContext
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.approvals.look.Way
import org.lemma.browser.shell.chrome.V12AlertBuilder
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12DialogsOn
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12Text
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.TabSwitcherIcon.*
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.window.SharedTabKey
import org.lemma.browser.shell.window.placeBetween

internal class TabSwitcher(
    private val activity: Activity,
    private val privateMode: Boolean,
    private val preferences: TabPreferences,
    private val tabs: ManualTabs,
    private val host: Host,
) : LinearLayout(activity) {
    data class Presentation(
        val title: String,
        val host: String?,
        val preview: Bitmap? = null,
        val favicon: Bitmap? = null,
        val badge: TabBadge? = null,
    )

    interface Host {
        val secondPage: String? get() = null
        fun openerByTab(): Map<String, String> = emptyMap()
        val liveTask: LineTask? get() = null
        fun openTask(task: LineTask) = Unit
        fun soundingIds(): Set<String> = emptySet()
        fun loadedMentions(tabId: String, prefix: String): Int = 0
        val privateAvailable: Boolean
        val sendToWebAvailable: Boolean
        fun switchProfile()
        fun open(id: String)
        fun newTab()
        fun close(ids: List<String>, label: Int = R.string.switcher_tab_closed)
        fun closeAll()
        fun closeGroup(id: String)
        fun restore(entry: ClosedTabs)
        fun change(action: () -> Unit)
        fun bookmark(tabs: List<ManualTab>)
        fun share(tabs: List<ManualTab>)
        fun citedPages(groupId: String): List<String>
        fun openCitedPage(groupId: String, address: String)
        fun moveToPrivate(tabs: List<ManualTab>)
        fun sendToWeb(tabs: List<ManualTab>)
        fun settings()
        fun presentation(tab: ManualTab): Presentation

        /** B60: both windows' tabs stand in one list. Off, each window lists only its own. */
        val oneList: Boolean get() = false
        val sharedTiles: List<SharedTile> get() = emptyList()
        val sharedTitles: Map<SharedTabKey, String> get() = emptyMap()
        fun reference(id: String): String = id
        /** The references of both windows' tabs, as they stand in the one list. */
        fun sharedOrder(): List<String> = emptyList()
        fun openShared(tab: SharedTabKey) = Unit
        fun closeShared(tab: SharedTabKey) = Unit
        fun places(): List<Way>? = null
        fun openPlace(way: Way) = Unit
        fun openAddress(address: String) = Unit
        fun submit(words: String) = Unit
        fun searchStars(words: String, answer: (List<Pair<String, String>>) -> Unit) = Unit
        fun addInGroup(id: String) = Unit
        fun lockPrivateNow() = Unit
        fun destination(route: String) = Unit
    }

    private val style = TabSwitcherStyle(context, privateMode)
    private var pages: LinePages? = null
    private var tabletList = false

    fun tablet(enabled: Boolean) {
        if (tabletList == enabled) return
        tabletList = enabled
        pages?.tablet(enabled)
    }

    fun lineUndo(entry: ClosedTabs?) { pages?.undo(entry) }

    private fun detachPages() {
        pages?.let { it.release(); removeView(it) }
        pages = null
        header.visibility = VISIBLE
        scroll.visibility = VISIBLE
    }
    /** B60: one list for both windows, so both draw it in the same places. Only colours differ then. */
    private val oneList: Boolean get() = style.isV12 && host.oneList
    /** The Private window's own layout, for a host that keeps two lists. */
    private val privateLayout: Boolean get() = privateMode && !oneList

    /** B43 (v9-b03): the v12 detail bar's Back leaves the switcher for the page it came from. */
    var onBack: (() -> Unit)? = null
    private val header = LinearLayout(context).apply { orientation = VERTICAL }
    private var citedPagePicker: View? = null
    private val content = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = TabSwitcherGestures(context).apply { isFillViewport = true }
    private val selected = linkedSetOf<String>()
    private var selecting = false
    private var listMode = false
    private var searchMode = false
    private var inactiveExpanded = false
    private var query = ""
    private var selectionCount: TextView? = null
    private var selectionMenu: View? = null
    private var clearQuery: View? = null
    private var canAdd: View? = null
    private var doneButton: View? = null
    private var searchField: EditText? = null
    private var popup: PopupMenu? = null
    private var dialog: Dialog? = null
    private var dirty = false
    private var groupedTabIds = emptySet<String>()
    private val previews = mutableMapOf<String, MutableList<ImageView>>()
    private val favicons = mutableMapOf<String, MutableList<FrameLayout>>()
    private val sharedCards = mutableListOf<SharedTabCard>()
    private val redrawWhenIdle = Runnable { if (dirty && visibility == VISIBLE) refresh() }

    init {
        id = R.id.tab_switcher
        isClickable = true
        isFocusableInTouchMode = true
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isSaveFromParentEnabled = false
        visibility = GONE
        orientation = VERTICAL
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(scroll, LayoutParams(MATCH_PARENT, 0, 1f))
        scroll.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        scroll.actions = object : TabSwitcherGestures.Actions {
            override fun menu(source: TabSwitcherGestures.Card) {
                val tab = tabs.snapshot.tabs.firstOrNull { it.id == source.tabId } ?: return
                cardMenu(checkNotNull(source.menuAnchor), tab)
            }

            override fun close(source: TabSwitcherGestures.Card) {
                source.tabId?.let { host.close(listOf(it)) }
            }

            override fun reorder(source: TabSwitcherGestures.Card, target: TabSwitcherGestures.Card) {
                val from = source.tabId ?: return
                val to = target.tabId ?: return
                host.change { tabs.reorder(from, to, grouped = showingGroups(), groupMembers = groupedTabIds) }
            }

            override fun group(source: TabSwitcherGestures.Card, target: TabSwitcherGestures.Card) {
                val from = source.tabId ?: return
                if (!preferences.tabGroupsEnabled) return
                val groupId = target.groupId
                val to = target.tabId
                host.change {
                    if (groupId != null) {
                        tabs.addToGroup(listOf(from), groupId)
                    } else if (to != null) {
                        tabs.groupTogether(from, to, context.getString(R.string.switcher_default_group))
                    }
                }
            }

            override fun idle() {
                if (dirty) post(redrawWhenIdle)
            }
        }
    }

    fun show() {
        if (visibility == VISIBLE) return
        visibility = VISIBLE
        if (!BrowserChromePreferences(activity).lineLook) styleHeader()
        refresh()
        requestFocus()
    }

    fun hide() {
        if (pages != null) detachPages()
        dismissMenus()
        closeCitedPages()
        hideKeyboard()
        scroll.reset()
        removeCallbacks(redrawWhenIdle)
        visibility = GONE
        selected.clear()
        selecting = false
        searchMode = false
        query = ""
        inactiveExpanded = false
        dirty = false
        scroll.cards.clear()
        previews.clear()
        favicons.clear()
        sharedCards.clear()
        header.removeAllViews()
        searchField = null
        selectionCount = null
        selectionMenu = null
        content.removeAllViews()
    }

    fun onBackPressed(): Boolean {
        pages?.let { return it.back() }
        if (citedPagePicker != null) {
            closeCitedPages()
        } else if (selecting) {
            selectMode(false)
        } else if (searchMode) {
            showSearch(false)
        } else {
            return false
        }
        return true
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (visibility != VISIBLE) return
        dismissMenus()
        scroll.reset()
        if (pages == null) styleHeader()
        refresh()
    }

    fun refresh() {
        if (visibility != VISIBLE) return
        if (BrowserChromePreferences(activity).lineLook) {
            val current = pages ?: LinePages(activity, privateMode, preferences, tabs, host) { onBack?.invoke() }.also {
                header.visibility = GONE
                scroll.visibility = GONE
                pages = it
                addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            current.tablet(tabletList)
            current.drawPages()
            return
        }
        if (pages != null) { detachPages(); styleHeader() }
        if (scroll.isTracking || popup != null || dialog != null) {
            dirty = true
            return
        }
        dirty = false
        canAdd?.isEnabled = tabs.snapshot.tabs.size < MAX_TABS
        doneButton?.isEnabled = tabs.snapshot.selected != null
        val all = tabs.snapshot.tabs
        selected.retainAll(all.map(ManualTab::id).toSet())
        updateSelectionTools()
        scroll.canUseGestures = !selecting
        val groupsEnabled = preferences.tabGroupsEnabled
        scroll.canGroup = groupsEnabled && !(style.isV12 && searchMode)
        val oldScroll = scroll.scrollY
        scroll.cards.clear()
        content.removeAllViews()
        previews.clear()
        favicons.clear()
        sharedCards.clear()

        val visible = if (query.isBlank()) all else all.filter(::matchesQuery)
        val pinned = visible.filter(ManualTab::pinned)
        val inlineSearch = style.isV12 && searchMode && !selecting
        val recent = if (inlineSearch && !privateMode) tabs.snapshot.recentlyClosed.filter { entry ->
            query.isBlank() || entry.tabs.any { recentTitle(it).contains(query, ignoreCase = true) ||
                it.host?.contains(query, ignoreCase = true) == true } ||
                entry.groups.any { it.name.contains(query, ignoreCase = true) }
        } else emptyList()
        val days = preferences.inactiveTabsDays
        val inactive = if (query.isBlank() && days != null && !inlineSearch) tabs.inactiveTabs(days) else emptyList()
        val active = visible.filterNot { it.pinned || it in inactive }
        groupedTabIds = active.mapTo(mutableSetOf(), ManualTab::id)
        if (pinned.isNotEmpty()) {
            sectionHeading(R.string.switcher_pinned)
            addCards(pinned.map { tabCard(it, compact = true) }, columns = 1)
        }
        if (days != null && inactive.isNotEmpty()) {
            addCards(listOf(inactiveCard(inactive, days)), columns = 1)
            if (inactiveExpanded) addCards(inactive.map { tabCard(it, compact = true) }, columns = 1)
        }
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val compact = listMode || (style.isV12 && searchMode)
        val columns = if (compact) 1 else if (landscape || (style.isV12 && resources.configuration.screenWidthDp >= 600)) 3 else 2
        val blocks = if (!groupsEnabled || selecting || query.isNotBlank() || (style.isV12 && searchMode)) {
            active.map { setOf(it.id) to listOf(tabCard(it, compact = compact)) }
        } else {
            cardsWithGroups(active, visibleTabGroups(tabs.snapshot.groups, active, all))
        }
        // Selecting and finding work on this window's own tabs only.
        val others = if (oneList && !selecting && !searchMode) host.sharedTiles else emptyList()
        val items = if (others.isEmpty()) blocks.flatMap { it.second } else {
            val titles = host.sharedTitles
            placeBetween(host.sharedOrder(), blocks.map { (ids, views) -> ids.mapTo(mutableSetOf(), host::reference) to views },
                others.associate { it.key.ref to listOf(sharedCard(it, titles[it.key], compact)) }).flatten()
        }
        val showAddTile = style.isV12 && (privateLayout || wideCards) && !selecting && !searchMode && !listMode &&
            all.size < MAX_TABS
        if (inlineSearch) sectionHeading(context.getString(R.string.b47f_matching_tabs, active.size))
        addCards(if (showAddTile) items + addTabTile() else items, columns)
        if (!groupsEnabled && !selecting && query.isBlank() && !inlineSearch) {
            // The report action explicitly creates these collections even when ordinary groups are hidden.
            addCards(tabs.snapshot.groups.filter { host.citedPages(it.id).isNotEmpty() }
                .map { groupCard(it, emptyList()) }, columns)
        }
        if (visible.isEmpty() && items.isEmpty() && !showAddTile && recent.isEmpty()) {
            val label = if (query.isBlank()) R.string.switcher_empty else R.string.switcher_no_matches
            content.addView(style.text(context.getString(label), color = style.secondary).apply {
                gravity = Gravity.CENTER
                setPadding(style.dp(8), style.dp(32), style.dp(8), style.dp(32))
                accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (recent.isNotEmpty()) addInlineRecentlyClosed(recent)
        if (oneList && !selecting && !searchMode && (privateMode || others.isNotEmpty())) {
            content.addView(style.text(context.getString(R.string.b46_private_activity_note), 13f, style.secondary).apply {
                gravity = Gravity.CENTER
                setPadding(style.dp(8), style.dp(8), style.dp(8), style.dp(8))
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (oldScroll != 0) post { if (visibility == VISIBLE) scroll.scrollTo(0, oldScroll) }
    }

    private fun sharedCard(tile: SharedTile, title: String?, compact: Boolean): View =
        SharedTabCard(context, style, tile, title, compact, previewHeight, { host.openShared(tile.key) }) {
            host.closeShared(tile.key)
        }.also(sharedCards::add)

    /** Changes the live labels at once, also while a finger or a menu holds the list's own redraw. */
    fun showOtherTitles(titles: Map<SharedTabKey, String>) {
        pages?.showTitles(titles)
        sharedCards.forEach { it.showTitle(titles[it.key]) }
    }

    fun updatePreview(id: String, frame: Bitmap?) {
        // A null frame explicitly invalidates the preview; a transient black frame must not erase a painted one.
        if (style.isV12 && frame != null && frame.isUncomposed()) return
        previews[id]?.forEach { setPreviewImage(it, frame) }
    }

    fun updateFavicon(id: String, bitmap: Bitmap?) {
        val tab = tabs.snapshot.tabs.firstOrNull { it.id == id } ?: return
        val data = host.presentation(tab)
        favicons[id]?.forEach { setFavicon(it, data, bitmap) }
    }

    private fun matchesQuery(tab: ManualTab): Boolean {
        val data = host.presentation(tab)
        return data.title.contains(query, ignoreCase = true) || data.host?.contains(query, ignoreCase = true) == true
    }

    private fun styleHeader() {
        setBackgroundColor(style.page)
        header.removeAllViews()
        val edge = if (style.isV12) 0 else style.dp(4)
        header.setPadding(edge, 0, edge, 0)
        val inset = style.dp(if (wideCards) 32 else if (style.isV12 && privateLayout) 16 else 12)
        content.setPadding(inset, style.dp(8), inset, style.dp(12))
        selectionCount = null
        selectionMenu = null
        searchField = null
        canAdd = null
        doneButton = null
        if (selecting) {
            selectionHeader()
            return
        }
        val config = resources.configuration
        val stackControls = !searchMode && (config.screenWidthDp < 294 ||
            config.fontScale > 1.3f && config.screenWidthDp < 440)
        val controls = headerRow()
        if (style.isV12 && !searchMode) {
            v12DetailBar(controls)
            header.addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            header.addView(v12Hairline(context, V12Tokens.palette(context)))
            if (wideCards) {
                header.addView(wideProfileHeading(), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    setMargins(inset, style.dp(20), inset, style.dp(8))
                })
            } else if (privateLayout) {
                header.addView(style.text(context.getString(R.string.b46_private_activity_note), 14f, style.secondary),
                    LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        setMargins(style.dp(16), style.dp(16), style.dp(16), style.dp(16))
                    })
            }
            // v9-b03: compact in Personal; native-private-tabs: full-width bordered pair.
            header.addView(profilePicker(),
                LayoutParams(if (privateLayout || wideCards) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT).apply {
                    setMargins(if (wideCards) inset else style.dp(16), style.dp(8),
                        if (wideCards) inset else style.dp(16), style.dp(4))
                })
            return
        }
        if (style.isV12 && searchMode) {
            // B43 (v9-b04): the detail bar "Search tabs" over "Browser" with New tab, and the field on its own row.
            controls.addView(icon(BACK, R.string.switcher_close_search) { showSearch(false) }, touch())
            controls.addView(v12TitleBlock(context.getString(R.string.b43_tab_switcher_search_title)), weighted())
            controls.addView(icon(ADD, R.string.new_tab, R.id.tab_switcher_add) { host.newTab() }.also { canAdd = it }, touch())
            header.addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            header.addView(v12Hairline(context, V12Tokens.palette(context)))
            val field = headerRow()
            searchHeader(field, back = false)
            header.addView(field, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        if (searchMode) searchHeader(controls) else {
            val profiles = profilePicker()
            if (stackControls) {
                header.addView(headerRow().apply { addView(profiles, weighted()) })
                // A plain WRAP_CONTENT View takes the entire available height when measured AT_MOST.
                controls.addView(View(context), LayoutParams(0, 0, 1f))
            } else controls.addView(profiles, weighted())
            controls.addView(icon(SEARCH, R.string.switcher_search, R.id.tab_switcher_search) { showSearch(true) }, touch())
        }
        controls.addView(icon(ADD, R.string.new_tab, R.id.tab_switcher_add) { host.newTab() }.also { canAdd = it }, touch())
        controls.addView(icon(MENU, R.string.switcher_actions, R.id.tab_switcher_overflow, ::switcherMenu), touch())
        header.addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /**
     * B43 (frame v9-b03-tab-switcher): the detail bar, Back, "Tabs" over "Browser", then Search, New tab and the
     * switcher's menu; the Personal and Private control sits under it.
     */
    private fun v12DetailBar(controls: LinearLayout) {
        controls.addView(icon(BACK, R.string.b43_tab_switcher_back) { onBack?.invoke() }, touch())
        controls.addView(v12TitleBlock(context.getString(if (privateLayout) R.string.private_tabs else R.string.b43_tab_switcher_title)), weighted())
        if (!privateLayout) {
            controls.addView(icon(SEARCH, R.string.switcher_search, R.id.tab_switcher_search) { showSearch(true) }, touch())
            controls.addView(icon(ADD, R.string.new_tab, R.id.tab_switcher_add) { host.newTab() }.also { canAdd = it }, touch())
        }
        controls.addView(icon(MENU, R.string.switcher_actions, R.id.tab_switcher_overflow, ::switcherMenu), touch())
    }

    private fun wideProfileHeading() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            if (!privateLayout) addView(style.text(context.getString(
                if (privateMode) R.string.private_tabs else R.string.personal_tabs), 38f).apply {
                typeface = Typeface.SERIF
            })
            addView(style.text(context.getString(if (privateMode) R.string.b46_private_activity_note
                else R.string.b46_personal_activity_note), 14f, style.secondary))
        }, weighted())
        addView(style.button(R.string.done_private_tabs) { onBack?.invoke() }.apply {
            id = R.id.b46_tab_switcher_done
            background = style.ripple(style.surface(style.card, radius = 8, line = style.border), radius = 8)
            setPaddingRelative(style.dp(16), 0, style.dp(16), 0)
            setCompoundDrawablesRelativeWithIntrinsicBounds(style.drawIcon(CHECK, style.ink, 18), null, null, null)
            compoundDrawablePadding = style.dp(8)
            isEnabled = tabs.snapshot.selected != null
            doneButton = this
        }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun v12TitleBlock(title: String) = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = title
            setTextColor(style.ink)
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            maxLines = 1
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
        addView(TextView(context).apply {
            text = context.getString(R.string.b43_tab_switcher_parent)
            setTextColor(style.secondary)
            textSize = 12f
            maxLines = 1
        })
    }

    private fun headerRow() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = style.dp(56)
        if (style.isV12) {
            setBackgroundColor(V12Tokens.palette(context).page)
            setPadding(style.dp(4), 0, style.dp(4), 0)
        }
    }

    private fun profilePicker() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = if (style.isV12 && (privateLayout || wideCards))
            style.surface(if (privateMode) style.accentSoft else style.sunk, radius = 12, line = style.border)
            else style.surface(style.sunk, radius = 24)
        if (style.isV12) setPadding(style.dp(4), style.dp(4), style.dp(4), style.dp(4))
        if (style.isV12 && !privateLayout && !wideCards) {
            addView(profileButton(false), LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(profileButton(true), LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        } else {
            addView(profileButton(false), weighted())
            addView(profileButton(true), weighted())
        }
    }

    private fun profileButton(isPrivate: Boolean): Button {
        val active = isPrivate == privateMode
        return style.button(
            if (isPrivate) R.string.switcher_private else R.string.switcher_personal,
            color = if (style.isV12) { if (active) style.ink else style.secondary }
                else if (isPrivate) style.purple else style.ink,
        ) {
            if (!active) host.switchProfile()
        }.apply {
            id = if (isPrivate) R.id.tab_switcher_private else R.id.tab_switcher_personal
            contentDescription = context.getString(if (isPrivate) R.string.private_tabs else R.string.personal_tabs)
            isSelected = active
            isEnabled = active || !isPrivate || host.privateAvailable
            background = style.ripple(
                when {
                    style.isV12 && active -> style.surface(style.card, radius = if (privateLayout || wideCards) 9 else 20)
                    active && isPrivate -> style.surface(style.purpleSoft, radius = 24)
                    active -> style.surface(style.card, radius = 24)
                    else -> null
                },
                radius = if (style.isV12 && (privateLayout || wideCards)) 9 else 24,
            )
            if (style.isV12) {
                stateListAnimator = null
                minimumHeight = style.dp(48)
                minHeight = style.dp(48)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            setPadding(style.dp(if (style.isV12 && !privateLayout) 14 else 3), style.dp(3),
                style.dp(if (style.isV12 && !privateLayout) 14 else 3), style.dp(3))
            if (style.isV12 && (privateLayout || wideCards)) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(
                    style.drawIcon(if (isPrivate) TabSwitcherIcon.EYE_OFF else TabSwitcherIcon.GLOBE,
                        if (active) style.ink else style.secondary, 16), null, null, null)
                compoundDrawablePadding = style.dp(6)
            }
        }
    }

    private fun searchHeader(controls: LinearLayout, back: Boolean = true) {
        if (back) controls.addView(icon(BACK, R.string.switcher_close_search) { showSearch(false) }, touch())
        searchField = EditText(context).apply {
            id = R.id.tab_switcher_search_input
            setSingleLine()
            setHint(R.string.switcher_search)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
            setTextColor(style.ink)
            setHintTextColor(style.secondary)
            textSize = if (style.isV12) 18f else 16f
            setText(query)
            setSelection(text.length)
            minimumHeight = style.dp(48)
            if (style.isV12) {
                background = null
                setPaddingRelative(style.dp(16), 0, style.dp(8), 0)
            }
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                    hideKeyboard()
                    true
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s.toString().trim()
                    clearQuery?.visibility = if (query.isEmpty()) GONE else VISIBLE
                    scroll.scrollTo(0, 0)
                    refresh()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }.also { controls.addView(it, weighted()) }
        clearQuery = icon(CLOSE, R.string.switcher_clear_search) { searchField?.text?.clear() }.also {
            it.visibility = if (query.isEmpty()) GONE else VISIBLE
            controls.addView(it, touch())
        }
    }

    private fun showSearch(enabled: Boolean) {
        if (searchMode == enabled) return
        if (!enabled) hideKeyboard()
        searchMode = enabled
        query = ""
        scroll.scrollTo(0, 0)
        styleHeader()
        refresh()
        searchField?.post {
            val editor = searchField ?: return@post
            if (visibility != VISIBLE) return@post
            editor.requestFocus()
            activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
        if (!enabled) findViewById<View>(R.id.tab_switcher_search)?.requestFocus()
    }

    private fun hideKeyboard() {
        val token = searchField?.windowToken ?: return
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
    }

    private fun selectionHeader() {
        header.addView(headerRow().apply {
            addView(icon(BACK, R.string.switcher_stop_selecting) { selectMode(false) }, touch())
            selectionCount = style.text("", 16f).also {
                it.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
                addView(it, weighted())
            }
            selectionMenu = icon(MENU, R.string.switcher_selected_actions, action = ::selectionActions).also {
                addView(it, touch())
            }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun selectMode(enabled: Boolean) {
        hideKeyboard()
        selecting = enabled
        selected.clear()
        styleHeader()
        refresh()
    }

    private fun updateSelectionTools() {
        selectionCount?.text = resources.getQuantityString(
            R.plurals.switcher_selection_count, selected.size, selected.size,
        )
        selectionMenu?.isEnabled = selected.isNotEmpty()
    }

    private fun switcherMenu(anchor: View) {
        val count = tabs.snapshot.tabs.size
        val choices = mutableListOf(
            Choice(R.string.switcher_select, enabled = count > 0) { selectMode(true) },
            Choice(when {
                !oneList -> R.string.switcher_close_all
                privateMode -> R.string.b60_close_all_private
                else -> R.string.b60_close_all_personal
            }, enabled = count > 0, action = host::closeAll),
            Choice(R.string.switcher_groups) { showGroups(anchor) },
        )
        if (style.isV12 && privateLayout) {
            choices.add(0, Choice(R.string.switcher_search) { showSearch(true) })
            choices.add(1, Choice(R.string.browser_new_private_tab, enabled = count < MAX_TABS) { host.newTab() })
        }
        if (!privateMode) choices += Choice(R.string.switcher_recent, action = ::showRecentlyClosed)
        choices += Choice(if (listMode) R.string.switcher_show_grid else R.string.switcher_show_list) {
            listMode = !listMode
            scroll.scrollTo(0, 0)
            refresh()
        }
        choices += Choice(R.string.switcher_settings, action = host::settings)
        presentMenu(anchor, context.getString(R.string.switcher_actions), choices)
    }

    private fun cardMenu(anchor: View, tab: ManualTab) {
        val choices = mutableListOf(
            Choice(if (tab.pinned) R.string.switcher_unpin else R.string.switcher_pin) {
                host.change { tabs.pin(tab.id, !tab.pinned) }
            },
        )
        if (preferences.tabGroupsEnabled) {
            choices += Choice(R.string.switcher_add_to_group) { chooseGroup(listOf(tab.id)) }
        }
        if (!privateMode && host.privateAvailable) {
            choices += Choice(R.string.switcher_move_private) { host.moveToPrivate(listOf(tab)) }
        }
        choices += Choice(R.string.switcher_close) { host.close(listOf(tab.id)) }
        presentMenu(anchor, host.presentation(tab).title, choices)
    }

    private fun selectionActions(anchor: View) {
        val items = tabs.snapshot.tabs.filter { it.id in selected }
        if (items.isEmpty()) return
        val ids = items.map(ManualTab::id)
        val choices = mutableListOf(
            Choice(R.string.switcher_close_selected) {
                selectMode(false)
                host.close(ids, if (ids.size == 1) R.string.switcher_tab_closed else R.string.switcher_tabs_closed)
            },
        )
        if (preferences.tabGroupsEnabled) {
            choices += Choice(R.string.switcher_group_selection) { chooseGroup(ids) { selectMode(false) } }
        }
        if (!privateMode) {
            choices += Choice(R.string.switcher_bookmark) { host.bookmark(items); selectMode(false) }
        }
        choices += Choice(R.string.switcher_share_links) { host.share(items); selectMode(false) }
        if (!privateMode && host.privateAvailable) {
            choices += Choice(R.string.switcher_move_private) { host.moveToPrivate(items); selectMode(false) }
        }
        if (!privateMode && host.sendToWebAvailable) {
            choices += Choice(R.string.switcher_send_web) { host.sendToWeb(items); selectMode(false) }
        }
        presentMenu(anchor, context.getString(R.string.switcher_selected_actions), choices)
    }

    private fun chooseGroup(ids: List<String>, onComplete: () -> Unit = {}) {
        chooseGroup(
            newGroup = { editGroupName(null, ids, onComplete) },
            existingGroup = { group ->
                host.change { tabs.addToGroup(ids, group.id) }
                onComplete()
            },
        )
    }

    fun chooseLinkGroup(current: () -> Boolean, openLink: (MenuTabGroup) -> Unit) {
        chooseGroup(
            newGroup = {
                if (current()) promptGroupName(null) { name ->
                    if (current()) openLink(MenuTabGroup.New(name))
                }
            },
            existingGroup = { group -> if (current()) openLink(MenuTabGroup.Existing(group.id)) },
        )
    }

    private fun chooseGroup(newGroup: () -> Unit, existingGroup: (TabGroup) -> Unit) {
        if (!preferences.tabGroupsEnabled) return
        val groups = tabs.snapshot.groups
        if (groups.isEmpty()) {
            newGroup()
            return
        }
        val buttons = listOf(context.getString(R.string.switcher_new_group) to newGroup) +
            groups.map { group -> group.name to { existingGroup(group) } }
        showChoices(context.getString(R.string.switcher_add_to_group), buttons)
    }

    private fun editGroupName(group: TabGroup?, ids: List<String> = emptyList(), onComplete: () -> Unit = {}) {
        promptGroupName(group) { name ->
            host.change {
                if (group == null) tabs.createGroup(name, TabGroupColour.BLUE, ids)
                else tabs.renameGroup(group.id, name)
            }
            onComplete()
        }
    }

    private fun promptGroupName(group: TabGroup?, confirmed: (String) -> Unit) {
        val input = EditText(context).apply {
            id = R.id.tab_switcher_group_name
            setHint(R.string.switcher_group_name)
            contentDescription = context.getString(R.string.switcher_group_name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
            filters = arrayOf(InputFilter.LengthFilter(80))
            setText(group?.name ?: context.getString(R.string.switcher_default_group))
            setSelectAllOnFocus(true)
            minimumHeight = style.dp(48)
        }
        val body = FrameLayout(context).apply {
            setPadding(style.dp(20), 0, style.dp(20), 0)
            addView(input, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val label = if (group == null) R.string.switcher_create_group else R.string.switcher_rename_group
        val edit = V12AlertBuilder(activity)
            .setTitle(if (group == null) R.string.switcher_new_group else R.string.switcher_rename_group)
            .setView(body)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(label, null)
            .create()
        showDialog(edit)
        val save = edit.getButton(AlertDialog.BUTTON_POSITIVE)
        save.isAllCaps = false
        save.minimumHeight = style.dp(48)
        save.setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isBlank()) {
                input.error = context.getString(R.string.switcher_group_name)
                return@setOnClickListener
            }
            edit.dismiss()
            confirmed(name)
        }
    }

    private fun showGroups(anchor: View) {
        if (!preferences.tabGroupsEnabled) {
            showDialog(V12AlertBuilder(activity).setTitle(R.string.switcher_groups)
                .setMessage(R.string.switcher_groups_off).setPositiveButton(android.R.string.ok, null).create())
            return
        }
        showChoices(
            context.getString(R.string.switcher_groups),
            listOf(context.getString(R.string.switcher_new_group) to { editGroupName(null) }) +
                tabs.snapshot.groups.map { it.name to { groupMenu(anchor, it) } },
        )
    }

    private fun groupMenu(anchor: View, group: TabGroup) {
        presentMenu(anchor, group.name, listOf(
            Choice(R.string.switcher_rename_group) { editGroupName(group) },
            Choice(R.string.switcher_change_colour) { showGroupColours(group) },
            Choice(R.string.switcher_ungroup) { host.change { tabs.ungroup(group.id) } },
            Choice(R.string.switcher_close_group) { host.closeGroup(group.id) },
        ))
    }

    fun showCitedPages(group: TabGroup) {
        val pages = host.citedPages(group.id)
        if (pages.isEmpty()) return
        dismissMenus()
        closeCitedPages()
        header.visibility = GONE
        scroll.visibility = GONE
        val title = headerRow().apply {
            addView(icon(BACK, R.string.research_back_to_tabs) { closeCitedPages() }, touch())
            addView(style.text(group.name, 18f).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            }, weighted())
        }
        val list = ListView(context).apply {
            id = R.id.research_cited_pages_list
            adapter = object : ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1, pages) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    (super.getView(position, convertView, parent) as TextView).apply { setTextColor(style.ink) }
            }
            setOnItemClickListener { _, _, index, _ -> host.openCitedPage(group.id, pages[index]) }
        }
        val picker = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(list, LayoutParams(MATCH_PARENT, 0, 1f))
        }
        citedPagePicker = picker
        addView(picker, LayoutParams(MATCH_PARENT, 0, 1f))
    }

    private fun closeCitedPages() {
        val picker = citedPagePicker ?: return
        citedPagePicker = null
        removeView(picker)
        header.visibility = VISIBLE
        scroll.visibility = VISIBLE
    }

    private fun showGroupColours(group: TabGroup) {
        val colours = TabGroupColour.entries
        val list = LinearLayout(context).apply { orientation = VERTICAL }
        val picker = V12AlertBuilder(activity).setTitle(R.string.switcher_change_colour)
            .setView(dialogScroll(list)).setNegativeButton(android.R.string.cancel, null).create()
        for (colour in colours) {
            list.addView(style.button(style.groupLabel(colour)) {
                picker.dismiss()
                host.change { tabs.changeGroupColour(group.id, colour) }
            }.apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                isSelected = colour == group.colour
                if (v12DialogsOn(activity)) v12PickerRow(this)
                val dot = style.surface(style.groupColour(colour), radius = 8).apply {
                    setBounds(0, 0, style.dp(16), style.dp(16))
                }
                compoundDrawablePadding = style.dp(12)
                val selectedMark = if (v12DialogsOn(activity) && isSelected)
                    V12IconDrawable(activity, V12Icon.CHECK, pickerPalette.accent, style.dp(20)).apply {
                        setBounds(0, 0, intrinsicWidth, intrinsicHeight)
                    } else null
                setCompoundDrawablesRelative(dot, null, selectedMark, null)
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        showDialog(picker)
    }

    fun showRecentlyClosed() {
        if (privateMode) return
        val closed = tabs.snapshot.recentlyClosed
        val rows = LinearLayout(context).apply { orientation = VERTICAL }
        val recent = V12AlertBuilder(activity).setTitle(R.string.switcher_recent)
            .setView(dialogScroll(rows)).setNegativeButton(android.R.string.cancel, null).create()
        if (closed.isEmpty()) {
            rows.addView(style.text(context.getString(R.string.switcher_no_closed_tabs)))
        }
        closed.forEach { entry ->
            val name = entry.groups.singleOrNull()?.name?.takeIf { entry.isGroup }
                ?: entry.tabs.firstOrNull()?.let(::recentTitle)
                ?: context.getString(R.string.switcher_tabs_closed)
            rows.addView(LinearLayout(context).apply {
                orientation = VERTICAL
                background = style.surface(style.card, line = style.border)
                setPadding(style.dp(10), style.dp(8), style.dp(10), 0)
                addView(style.text(name, 16f), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                if (entry.tabs.size > 1) {
                    addView(style.text(countLabel(entry.tabs.size), 13f, style.secondary))
                }
                addView(style.button(R.string.switcher_restore, color = style.accent) {
                    recent.dismiss()
                    host.restore(entry)
                }.apply {
                    contentDescription = context.getString(R.string.switcher_restore_label, name)
                }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 0f).apply { gravity = Gravity.END })
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = style.dp(8) })
        }
        showDialog(recent)
    }

    private fun recentTitle(tab: ManualTab): String =
        tab.title.ifBlank { tab.host ?: context.getString(R.string.new_tab) }

    private data class Choice(val label: Int, val enabled: Boolean = true, val action: () -> Unit)

    private fun presentMenu(anchor: View, title: CharSequence, choices: List<Choice>) {
        dismissMenus()
        if (privateMode || resources.configuration.fontScale > 1.3f || !anchor.isAttachedToWindow) {
            showChoices(title, choices.map { choice ->
                context.getString(choice.label) to choice.action.takeIf { choice.enabled }
            })
            return
        }
        val menuPopup = PopupMenu(v12PopupContext(activity), anchor, Gravity.END)
        popup = menuPopup
        for (choice in choices) {
            menuPopup.menu.add(choice.label).setEnabled(choice.enabled).setOnMenuItemClickListener {
                menuPopup.dismiss()
                choice.action()
                true
            }
        }
        menuPopup.setOnDismissListener {
            if (popup === menuPopup) popup = null
            if (dirty) post(redrawWhenIdle)
        }
        menuPopup.show()
    }

    private fun showChoices(title: CharSequence, choices: List<Pair<String, (() -> Unit)?>>) {
        val rows = LinearLayout(context).apply { orientation = VERTICAL }
        if (style.isV12 && privateMode) {
            val sheet = v12SheetDialog(activity, V12Tokens.privatePalette(context), title,
                context.getString(android.R.string.cancel), rows, secure = true)
            for ((label, action) in choices) {
                rows.addView(style.button(android.R.string.ok) {
                    sheet.dismiss()
                    action?.invoke()
                }.apply {
                    text = label
                    if (title == context.getString(R.string.switcher_actions)) {
                        when (label) {
                            context.getString(R.string.switcher_search) -> id = R.id.tab_switcher_search
                            context.getString(R.string.browser_new_private_tab) -> id = R.id.tab_switcher_add
                        }
                    }
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    isEnabled = action != null
                    setPaddingRelative(style.dp(16), style.dp(4), style.dp(16), style.dp(4))
                }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            showDialog(sheet)
            return
        }
        val list = V12AlertBuilder(activity).setTitle(title)
            .setView(dialogScroll(rows)).setNegativeButton(android.R.string.cancel, null).create()
        for ((label, action) in choices) {
            rows.addView(style.button(android.R.string.ok) {
                list.dismiss()
                action?.invoke()
            }.apply {
                text = label
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                isEnabled = action != null
                if (v12DialogsOn(activity)) v12PickerRow(this)
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        showDialog(list)
    }

    private val pickerPalette get() = if (privateMode) V12Tokens.privatePalette(activity) else V12Tokens.palette(activity)

    private fun v12PickerRow(row: TextView) {
        val palette = pickerPalette
        row.apply {
            v12Text(if (isEnabled) palette.text else palette.tertiary, 15f)
            background = v12RowBackground(palette)
            stateListAnimator = null
            minHeight = style.dp(48)
            minimumHeight = style.dp(48)
            setPaddingRelative(style.dp(12), style.dp(8), style.dp(12), style.dp(8))
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }
    }

    private fun dialogScroll(body: View) = ScrollView(context).apply {
        setBackgroundColor(if (v12DialogsOn(activity)) pickerPalette.surface else style.page)
        setPadding(style.dp(16), style.dp(8), style.dp(16), style.dp(8))
        addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun showDialog(next: Dialog) {
        dismissMenus()
        dialog = next
        next.setOnDismissListener {
            if (dialog === next) dialog = null
            if (dirty) post(redrawWhenIdle)
        }
        if (privateMode) next.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        next.show()
        if (privateMode) next.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun dismissMenus() {
        val oldPopup = popup
        popup = null
        oldPopup?.dismiss()
        val oldDialog = dialog
        dialog = null
        oldDialog?.dismiss()
    }

    private fun addCards(cards: List<View>, columns: Int) {
        val gap = if (wideCards) 16 else if (style.isV12 && searchMode) 0 else if (style.isV12) 12 else 8
        cards.chunked(columns).forEach { cells ->
            content.addView(LinearLayout(context).apply {
                gravity = Gravity.TOP
                cells.forEachIndexed { index, card ->
                    addView(card, weighted().apply { if (index > 0) marginStart = style.dp(gap) })
                }
                repeat(columns - cells.size) {
                    addView(View(context), LayoutParams(0, 0, 1f).apply { marginStart = style.dp(gap) })
                }
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = style.dp(gap) })
        }
    }

    /** Each block is one tab, or a group's card with its open tabs, and names the tabs it stands for. */
    private fun cardsWithGroups(active: List<ManualTab>,
        visible: Map<TabGroup, List<ManualTab>>): List<Pair<Set<String>, List<View>>> = buildList {
        val groups = visible.keys.associateBy(TabGroup::id)
        val rendered = mutableSetOf<String>()
        for (tab in groupedTabOrder(active)) {
            val group = groups[tab.groupId]
            if (group == null) {
                add(setOf(tab.id) to listOf(tabCard(tab, compact = listMode)))
            } else if (rendered.add(group.id)) {
                val members = visible.getValue(group)
                add(members.mapTo(mutableSetOf(), ManualTab::id) to buildList {
                    add(groupCard(group, members))
                    if (!group.collapsed) members.filterNot(ManualTab::pinned).forEach {
                        add(tabCard(it, compact = listMode, groupColour = group.colour))
                    }
                })
            }
        }
        groups.values.filter { it.id !in rendered }.forEach { group ->
            add(emptySet<String>() to listOf(groupCard(group, visible.getValue(group))))
        }
    }

    private fun showingGroups(): Boolean = preferences.tabGroupsEnabled && !selecting && query.isBlank() &&
        !(style.isV12 && searchMode)

    private fun sectionHeading(label: Int) = sectionHeading(context.getString(label))

    private fun sectionHeading(label: CharSequence) {
        content.addView(style.text(label, color = style.secondary).apply {
            setTypeface(typeface, Typeface.BOLD)
            if (style.isV12 && searchMode) {
                textSize = 12f
                isAllCaps = true
                letterSpacing = 0.04f
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            setPadding(0, style.dp(4), 0, style.dp(6))
        })
    }

    private fun addInlineRecentlyClosed(entries: List<ClosedTabs>) {
        content.addView(v12Hairline(context, pickerPalette))
        sectionHeading(R.string.switcher_recent)
        content.addView(LinearLayout(context).apply {
            id = R.id.b47f_recently_closed
            orientation = VERTICAL
            for (entry in entries) {
                val first = entry.tabs.firstOrNull()
                val name = entry.groups.singleOrNull()?.name?.takeIf { entry.isGroup }
                    ?: first?.let(::recentTitle)
                    ?: context.getString(R.string.switcher_tabs_closed)
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = style.dp(60)
                    val icon = FrameLayout(context).apply {
                        setFavicon(this, Presentation(name, first?.host), null)
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    }
                    addView(icon, LayoutParams(style.dp(28), style.dp(28)).apply { marginEnd = style.dp(12) })
                    addView(LinearLayout(context).apply {
                        orientation = VERTICAL
                        addView(style.text(name, 15f).apply {
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        val detail = if (entry.tabs.size > 1) countLabel(entry.tabs.size) else first?.host
                        if (detail != null) addView(style.text(detail, 12f, style.secondary).apply {
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        })
                    }, weighted())
                    addView(style.button(R.string.switcher_restore, color = style.accent) {
                        host.restore(entry)
                    }.apply {
                        id = R.id.b47f_restore_tab
                        tag = entry.id
                        contentDescription = context.getString(R.string.switcher_restore_label, name)
                    }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private val wideCards: Boolean
        get() = style.isV12 && resources.configuration.screenWidthDp >= 600
    private val privateWideCards: Boolean get() = wideCards && privateLayout
    private val previewHeight: Int get() = style.dp(if (wideCards) 176 else if (style.isV12 && privateLayout) 124 else 112)

    private fun addTabTile(): View = style.button(if (privateMode) R.string.browser_new_private_tab else R.string.new_tab, style.accent) {
        if (tabs.snapshot.tabs.size < MAX_TABS) host.newTab()
    }.apply {
        id = if (privateMode) R.id.b46_private_new_tab_tile else R.id.b46_personal_new_tab_tile
        val plus = style.drawIcon(ADD, style.accent, 24)
        setCompoundDrawablesWithIntrinsicBounds(null, plus, null, null)
        compoundDrawablePadding = style.dp(8)
        gravity = Gravity.CENTER
        // Match the empty preview slot, rather than add a second filled action card.
        background = style.ripple(GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = style.dp(16).toFloat()
            setStroke(style.dp(1), style.border, style.dp(4).toFloat(), style.dp(3).toFloat())
        }, radius = 16)
        minimumHeight = style.dp(if (wideCards) 120 else 184)
        minHeight = minimumHeight
        stateListAnimator = null
    }

    private fun inactiveCard(tabs: List<ManualTab>, days: Int): View {
        val title = context.getString(R.string.switcher_inactive_count, tabs.size)
        val subtitle = resources.getQuantityString(
            if (style.isV12) R.plurals.b47f_inactive_since else R.plurals.switcher_inactive_since, days, days,
        )
        val control = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = style.dp(48)
            background = style.ripple()
            contentDescription = "$title, $subtitle"
            setOnClickListener { inactiveExpanded = !inactiveExpanded; refresh() }
            style.run {
                switcherState(context.getString(if (inactiveExpanded) R.string.switcher_expanded else R.string.switcher_collapsed))
            }
            addView(decorativeIcon(CLOCK, style.secondary), LayoutParams(style.dp(22), style.dp(22)))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(style.dp(8), 0, style.dp(8), 0)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(style.text(title).apply { setTypeface(typeface, Typeface.BOLD) })
                addView(style.text(subtitle, 12f, style.secondary))
            }, weighted())
            addView(decorativeIcon(if (inactiveExpanded) COLLAPSE else EXPAND), LayoutParams(style.dp(20), style.dp(20)))
        }
        val close = style.button(if (style.isV12) R.string.b47f_close_all else R.string.switcher_close_inactive,
            color = if (style.isV12) style.accent else style.danger) {
            host.close(tabs.map(ManualTab::id), R.string.switcher_tabs_closed)
        }.apply {
            if (style.isV12) contentDescription = context.getString(R.string.switcher_close_inactive)
        }
        val stacked = resources.configuration.fontScale > 1.3f && resources.configuration.screenWidthDp < 520
        return LinearLayout(context).apply {
            background = style.surface(style.card, line = style.border)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(style.dp(10), style.dp(2), style.dp(4), style.dp(2))
            orientation = if (stacked) VERTICAL else HORIZONTAL
            addView(control, if (stacked) LayoutParams(MATCH_PARENT, WRAP_CONTENT) else weighted())
            addView(close, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
        }
    }

    private fun groupCard(group: TabGroup, members: List<ManualTab>): View {
        val colour = style.groupColour(group.colour)
        val citedCount = host.citedPages(group.id).size
        val count = if (citedCount == 0) countLabel(members.size) else resources.getQuantityString(
            R.plurals.research_cited_pages_count, citedCount, citedCount,
        )
        val firstUnpinned = members.firstOrNull { !it.pinned }
        val expandLabel = context.getString(
            if (group.collapsed) R.string.switcher_expand_group else R.string.switcher_collapse_group, group.name,
        )
        val toggle = { host.change { tabs.setGroupCollapsed(group.id, !group.collapsed) } }
        val stack = FrameLayout(context).apply {
            background = style.surface(if (style.isV12) style.card else style.sunk, radius = 10)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            for ((index, tab) in members.take(3).asReversed().withIndex()) {
                addView(FrameLayout(context).apply {
                    background = style.surface(style.card, radius = 8, line = if (style.isV12) style.border else colour)
                    clipToOutline = true
                    addView(preview(tab), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                }, FrameLayout.LayoutParams(style.dp(if (style.isV12) 80 else 60), style.dp(if (style.isV12) 92 else 50), Gravity.CENTER).apply {
                    marginStart = style.dp(index * 13)
                    marginEnd = style.dp((2 - index) * 13)
                    topMargin = style.dp((2 - index) * 7)
                })
            }
            if (members.isEmpty()) addView(decorativeIcon(DOCUMENT, colour), FrameLayout.LayoutParams(
                style.dp(24), style.dp(24), Gravity.CENTER,
            ))
            if (!listMode && firstUnpinned != null) {
                // The same action is exposed on the adjacent, labelled expand control.
                setOnClickListener { toggle() }
                isFocusable = false
            }
        }
        val name = LinearLayout(context).apply {
            id = R.id.tab_switcher_group
            tag = group.id
            orientation = VERTICAL
            minimumHeight = style.dp(48)
            gravity = Gravity.CENTER_VERTICAL
            background = style.ripple()
            setPadding(style.dp(8), style.dp(4), style.dp(2), style.dp(4))
            contentDescription = listOfNotNull(
                context.getString(R.string.switcher_group_actions, group.name),
                count,
                group.badge?.takeIf { it.isNotBlank() }?.let(::badgeLabel),
            ).joinToString(", ")
            style.run {
                switcherState(context.getString(if (group.collapsed) R.string.switcher_collapsed else R.string.switcher_expanded))
            }
            setOnClickListener { groupMenu(it, group) }
            addView(style.text(group.name).apply {
                if (style.isV12) {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                setTypeface(typeface, Typeface.BOLD)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(style.text(count, 12f, style.secondary).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        val expand = style.iconButton(if (group.collapsed) EXPAND else COLLAPSE, expandLabel, style.ink) { toggle() }
        return LinearLayout(context).apply {
            orientation = VERTICAL
            background = style.surface(style.card, line = if (style.isV12) style.border else colour,
                lineWidth = if (style.isV12) 1 else 2)
            setPadding(style.dp(2), style.dp(2), style.dp(2), style.dp(2))
            if (!listMode) addView(stack, LayoutParams(MATCH_PARENT, style.dp(if (style.isV12) 126 else 94)))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                if (listMode || style.isV12) {
                    addView(if (style.isV12) View(context).apply {
                        background = style.surface(colour, radius = 8)
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    } else decorativeIcon(DOCUMENT, colour), LayoutParams(style.dp(if (style.isV12) 10 else 20),
                        style.dp(if (style.isV12) 10 else 20)).apply { marginStart = style.dp(8) })
                }
                addView(name, weighted())
                if (group.badge?.isNotBlank() == true) {
                    addView(style.text(badgeLabel(group.badge).take(1), 13f, style.ink).apply {
                        id = R.id.tab_switcher_group_badge
                        gravity = Gravity.CENTER
                        minimumWidth = style.dp(20)
                        minimumHeight = style.dp(20)
                        background = style.surface(style.accentSoft, radius = 9)
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }
                if (firstUnpinned != null) addView(expand, touch())
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (citedCount > 0) {
                addView(style.button(R.string.research_cited_pages) { showCitedPages(group) }.apply {
                    id = R.id.research_cited_pages_button
                }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            scroll.cards.add(TabSwitcherGestures.Card(this, "group:${group.id}", firstUnpinned?.id, group.id))
        }
    }

    private fun tabCard(tab: ManualTab, compact: Boolean, groupColour: TabGroupColour? = null): View {
        val data = host.presentation(tab)
        val current = tab.id == tabs.snapshot.selected
        val checked = tab.id in selected
        val outline = when {
            current || checked -> style.accent
            groupColour != null -> style.groupColour(groupColour)
            else -> style.border
        }
        val blank = style.isV12 && data.host == null && data.title == context.getString(R.string.new_tab)
        val shownTitle = when {
            blank && privateMode -> context.getString(R.string.b43_private_new_tab_title)
            blank && wideCards -> context.getString(R.string.b47f_blank_tab)
            else -> data.title
        }
        val title = style.text(shownTitle, if (style.isV12 && searchMode) 15f else 14f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = if (compact) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val subtitle = (data.host ?: if (style.isV12 && privateMode)
            context.getString(R.string.b46_private_browsing) else if (style.isV12 && data.title == context.getString(R.string.new_tab))
            context.getString(R.string.b47f_blank_tab_site) else null)?.let { host ->
            style.text(host, 12f, style.secondary).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        }
        val metadata = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = style.dp(if (compact && !(style.isV12 && searchMode)) 48 else 60)
            // The bottom-end close/selection target must not overlap the tile's title.
            val reserveClose = compact || (style.isV12 && (!privateLayout || (selecting && !privateWideCards)))
            if (style.isV12) setPaddingRelative(style.dp(8), style.dp(5), style.dp(if (reserveClose) 48 else 8), style.dp(5))
            else setPadding(style.dp(8), style.dp(5), style.dp(if (compact) 48 else 8), style.dp(5))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val iconSize = style.dp(if (style.isV12 && searchMode) 28 else 22)
            addView(favicon(tab.id, data), LayoutParams(iconSize, iconSize).apply {
                marginEnd = style.dp(if (style.isV12 && searchMode) 12 else 7)
            })
            if (compact && !style.isV12 && resources.configuration.fontScale <= 1.3f) {
                addView(title, weighted())
                if (subtitle != null) addView(subtitle, weighted().apply { marginStart = style.dp(6) })
            } else {
                addView(LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    if (subtitle != null) addView(subtitle, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }, weighted())
            }
            if (tab.pinned) addView(decorativeIcon(PIN, style.accent), LayoutParams(style.dp(18), style.dp(18)))
            if (data.badge != null) addView(badgeIcon(data.badge), LayoutParams(style.dp(20), style.dp(20)))
        }
        val action = {
            if (selecting) toggleSelection(tab.id)
            else host.open(tab.id)
        }
        val body = object : LinearLayout(context) {
            override fun performLongClick(): Boolean {
                if (selecting || !isShown) return false
                cardMenu(this, tab)
                return true
            }
        }.apply {
            id = R.id.tab_switcher_tab
            tag = tab.id
            orientation = VERTICAL
            minimumHeight = style.dp(48)
            if (!compact && !privateWideCards) addView(preview(tab), LayoutParams(MATCH_PARENT, previewHeight))
            addView(metadata, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (!compact && privateWideCards) addView(preview(tab), LayoutParams(MATCH_PARENT, style.dp(60)))
            background = style.ripple()
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            isSelected = current
            contentDescription = listOfNotNull(
                data.title, data.host?.takeUnless { it == data.title },
                context.getString(R.string.switcher_pinned).takeIf { tab.pinned },
                data.badge?.let { it.contentDescription.ifBlank { context.getString(R.string.switcher_cover_badge) } },
            ).joinToString(", ")
            if (!selecting && current) {
                style.run { switcherState(context.getString(R.string.switcher_current)) }
            }
            setOnClickListener { action() }
            setAccessibilityDelegate(TabAccessibility(tab, checked))
        }
        val trailing = if (selecting) CheckBox(context).apply {
            setButtonTintList(android.content.res.ColorStateList.valueOf(style.accent))
            contentDescription = data.title
            isChecked = checked
            minimumHeight = style.dp(48)
            minimumWidth = style.dp(48)
            gravity = Gravity.CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { action() }
        } else style.iconButton(CLOSE, context.getString(R.string.close_tab, data.title)) {
            host.close(listOf(tab.id))
        }.apply {
            id = R.id.tab_switcher_close_tab
            tag = tab.id
        }
        return FrameLayout(context).apply {
            tag = tab.id
            background = if (style.isV12 && searchMode && !selecting) null else
                style.surface(style.card, line = outline, lineWidth = if (current || checked) 2 else 1)
            clipToOutline = !(style.isV12 && searchMode && !selecting)
            minimumHeight = style.dp(48)
            addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(trailing, FrameLayout.LayoutParams(style.dp(48), style.dp(48), Gravity.END or
                if (compact) Gravity.CENTER_VERTICAL else if (style.isV12 && (!privateLayout || selecting || privateWideCards)) Gravity.BOTTOM else Gravity.TOP).apply {
                if (style.isV12 && privateLayout && !compact && !selecting && !privateWideCards) {
                    marginEnd = style.dp(8)
                    topMargin = style.dp(8)
                }
            })
            if (!compact) {
                // B46: frame v9-b03 draws the close as a bare x in the title row, not a lifted square over the preview.
                trailing.background = if (style.isV12 && privateLayout && !selecting && !privateWideCards)
                    style.ripple(style.surface(style.card, radius = 12, line = style.border))
                    else if (style.isV12) style.ripple(null, radius = 24)
                    else style.ripple(style.surface(style.card, radius = 12))
            }
            scroll.cards.add(TabSwitcherGestures.Card(this, tab.id, tab.id, trailingControl = trailing, menuAnchor = body))
        }
    }

    private fun toggleSelection(id: String) {
        if (!selected.add(id)) selected.remove(id)
        refresh()
    }

    private inner class TabAccessibility(private val tab: ManualTab, private val checked: Boolean) : AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(view: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(view, info)
            info.className = if (selecting) CheckBox::class.java.name else Button::class.java.name
            if (selecting) {
                info.isCheckable = true
                info.isChecked = checked
                return
            }
            info.isLongClickable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(R.string.switcher_tab_actions),
            ))
            if (neighbour(tab, -1) != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                R.id.tab_switcher_move_earlier, context.getString(R.string.switcher_can_move_earlier),
            ))
            if (neighbour(tab, 1) != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                R.id.tab_switcher_move_later, context.getString(R.string.switcher_can_move_later),
            ))
        }

        override fun performAccessibilityAction(view: View, action: Int, arguments: Bundle?): Boolean {
            if (selecting) return super.performAccessibilityAction(view, action, arguments)
            when (action) {
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> return view.performLongClick()
                R.id.tab_switcher_move_earlier, R.id.tab_switcher_move_later -> {
                    val offset = if (action == R.id.tab_switcher_move_earlier) -1 else 1
                    val target = neighbour(tab, offset) ?: return false
                    host.change {
                        tabs.reorder(tab.id, target.id, grouped = showingGroups(), groupMembers = groupedTabIds)
                    }
                }
                else -> return super.performAccessibilityAction(view, action, arguments)
            }
            return true
        }

        private fun neighbour(tab: ManualTab, offset: Int): ManualTab? {
            val byId = tabs.snapshot.tabs.associateBy(ManualTab::id)
            val peers = scroll.cards.mapNotNull { byId[it.tabId] }.distinctBy(ManualTab::id)
                .filter { it.pinned == tab.pinned }
            return peers.getOrNull(peers.indexOfFirst { it.id == tab.id } + offset)
        }
    }

    private fun preview(tab: ManualTab): ImageView = ImageView(context).apply {
        background = style.surface(style.sunk, radius = 0)
        if (style.isV12) {
            id = R.id.b47f_tab_preview
            tag = host.presentation(tab).let { it.host == null && it.title == context.getString(R.string.new_tab) }
        }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setPreviewImage(this, host.presentation(tab).preview)
        previews.getOrPut(tab.id, ::mutableListOf).add(this)
    }

    private fun setPreviewImage(view: ImageView, frame: Bitmap?) {
        if (frame != null && (!style.isV12 || !frame.isUncomposed())) {
            view.scaleType = ImageView.ScaleType.CENTER_CROP
            if (privateWideCards) view.setBackgroundColor(style.sunk)
            view.setImageBitmap(frame)
        } else {
            view.scaleType = if (style.isV12 && !privateMode && view.tag != true)
                ImageView.ScaleType.FIT_XY else ImageView.ScaleType.CENTER
            if (privateWideCards) view.setBackgroundColor(style.card)
            view.setImageDrawable(when {
                style.isV12 && privateMode -> null
                style.isV12 && view.tag == true -> style.drawIcon(ADD, style.accent, 24)
                style.isV12 -> B47TabPreviewDrawable(style.sunk, style.border)
                else -> style.drawIcon(DOCUMENT, style.secondary, 30)
            })
        }
    }

    private fun favicon(tabId: String, data: Presentation): FrameLayout = FrameLayout(context).apply {
        id = R.id.tab_switcher_favicon
        tag = tabId
        setFavicon(this, data, data.favicon)
        favicons.getOrPut(tabId, ::mutableListOf).add(this)
    }

    private fun setFavicon(view: FrameLayout, data: Presentation, bitmap: Bitmap?) {
        view.removeAllViews()
        if (bitmap != null) {
            view.addView(ImageView(context).apply { setImageBitmap(bitmap) }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            return
        }
        val letter = data.host?.firstOrNull()?.uppercase()
        if (letter == null) {
            view.addView(decorativeIcon(if (style.isV12 && privateMode) EYE_OFF else DOCUMENT,
                if (style.isV12 && privateMode) style.accent else style.secondary), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            view.addView(style.text(letter, 11f, style.ink).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f)
                setTypeface(typeface, Typeface.BOLD)
                background = style.surface(style.accentSoft, radius = 6)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    private fun badgeIcon(badge: TabBadge): ImageView = ImageView(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val icon = badge.icon?.let { it.constantState?.newDrawable(resources) ?: it }
        setImageDrawable(icon ?: style.drawIcon(WINDOW, style.accent))
    }

    private fun badgeLabel(badge: String): String =
        if (badge.equals("claude", ignoreCase = true)) context.getString(R.string.switcher_claude_badge) else badge

    private fun decorativeIcon(icon: TabSwitcherIcon, color: Int = style.ink) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        setImageDrawable(style.drawIcon(icon, color, 18))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun icon(
        image: TabSwitcherIcon,
        label: Int,
        viewId: Int = NO_ID,
        action: (View) -> Unit,
    ) = style.iconButton(image, context.getString(label), style.ink, action).apply { id = viewId }

    private fun weighted() = LayoutParams(0, WRAP_CONTENT, 1f)
    private fun touch() = LayoutParams(style.dp(48), style.dp(48))
    private fun countLabel(count: Int) = resources.getQuantityString(R.plurals.tab_count, count, count)
}
