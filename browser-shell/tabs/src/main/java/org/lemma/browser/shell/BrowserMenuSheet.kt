// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12SheetHead
import org.lemma.browser.shell.chrome.V12Size
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Chip
import org.lemma.browser.shell.chrome.v12GroupHeading
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12IconButton
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12SheetBody
import org.lemma.browser.shell.chrome.v12SheetWidth
import org.lemma.browser.shell.chrome.v12SheetWindow
import org.lemma.browser.shell.chrome.v12SlotBackground
import org.lemma.browser.shell.chrome.v12Switch
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

internal data class MenuHeader(val title: Int, val detail: String? = null, val url: String? = null)

internal class BrowserMenuSheet(
    private val activity: Activity,
    secure: Boolean,
    header: MenuHeader,
    /** B43: the v12 sheet (frames v9-b05 menu, v9-b06 link, v9-b07 image); the same actions, ids and TalkBack names. */
    private val v12: Boolean = BrowserChromePreferences(activity).v12Look,
) {
    var onDismiss: (() -> Unit)? = null

    /** B44 (#88): copies the page address for the wide Menu's Copy link tile; null when the page has none. */
    var copyLink: (() -> Unit)? = null
    // The owner supplies the same page-stamped search action used by the provider chooser.
    var imageSearch: Pair<MenuImageSearchProvider, (MenuImageSearchProvider) -> Unit>? = null
    val bookmarkState = MenuBookmarkState()
    private var expanded = false
    private var bookmark: ImageButton? = null
    private val dialog = Dialog(activity)
    // B46A: only the private browser menu takes the private surface; its actions and layout stay as before.
    private val palette: V12Palette = if (v12 && secure && header.title == R.string.browser_menu_title)
        V12Tokens.privatePalette(activity) else V12Tokens.palette(activity)
    private val wide = V12Sheet.wide(activity)
    private val contextOptions = v12 && header.title in setOf(R.string.browser_link_menu, R.string.browser_image_menu)
    /** B44 (#88): the wide page Menu of the frame native-browser-menu-ipad; set before [setActions]. */
    private val pageOverflow = v12 && header.title == R.string.browser_menu_title
    private val tablet = pageOverflow && wide
    private val controls = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        if (v12) setPadding(0, 0, 0, menuDp(activity, 12))
        else setPadding(menuDp(activity, 12), 0, menuDp(activity, 12), menuDp(activity, 12))
    }
    private val scroll = object : ScrollView(activity) {
        private var down = 0f
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> down = event.rawY
                MotionEvent.ACTION_MOVE -> if (!expanded && down - event.rawY > slop) setExpanded(true)
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        id = R.id.browser_menu_sheet
        isFillViewport = true
        addView(controls, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val expand = menuButton(activity, activity.getString(R.string.browser_menu_expand)) { setExpanded(!expanded) }
    private val v12Expand: ImageButton? = if (!v12) null else {
        v12IconButton(activity, palette, V12Icon.CHEVRON_DOWN, activity.getString(R.string.browser_menu_expand)) { setExpanded(!expanded) }
            .apply { rotation = 180f }
    }
    private val body = if (v12) LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        v12SheetBody(palette, wide)
        addView(V12SheetHead(activity, palette, activity.getString(v12MenuTitle(header.title, secure)),
            activity.getString(R.string.browser_menu_close), grabber = !wide, onClose = { dismiss() }).apply {
            v12Expand?.let(::addAction)
        })
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    } else LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = menuBackground(activity, R.color.browser_menu_surface, 24)
        clipToOutline = true
        addView(View(activity).apply {
            background = menuBackground(activity, R.color.browser_menu_handle, 8)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(menuDp(activity, 32), menuDp(activity, 4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = menuDp(activity, 8)
        })
        addView(LinearLayout(activity).apply {
            addView(expand, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(menuButton(activity, activity.getString(R.string.browser_menu_close), ::dismiss),
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(body)
        dialog.setOnDismissListener { onDismiss?.invoke() }
        dialog.setCanceledOnTouchOutside(true)
        if (v12) dialog.v12SheetWindow(activity, wide, secure) else dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.35f)
            if (secure) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val title = activity.getString(header.title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) body.accessibilityPaneTitle = title
        if (v12) addV12Subject(header) else addHeading(title, size = 22)
        if (!v12) header.detail?.takeIf(String::isNotBlank)?.let { addInformation(menuDisplayText(it)) }
        if (!v12) header.url?.let { address ->
            addInformation(menuDisplayText(address))
            webAddress(address)?.host?.let { addInformation(menuDisplayText(it)) }
        }
    }

    fun show(): Boolean = try {
        dialog.show()
        sizeToWindow()
        true
    } catch (_: WindowManager.BadTokenException) {
        false
    }

    fun dismiss() = dialog.dismiss()

    fun setBookmarked(saved: Boolean) {
        bookmarkState.loaded(saved)
        bookmark?.apply {
            isEnabled = true
            alpha = 1f
            isSelected = saved
            if (v12) setImageDrawable(v12IconTile(V12Icon.STAR, activity.getString(if (saved) R.string.b43_menu_saved else R.string.b43_menu_bookmark),
                if (saved) palette.accent else palette.text, if (saved) palette.accent else palette.muted))
            else setImageResource(if (saved) R.drawable.browser_menu_bookmarked else R.drawable.browser_menu_bookmark)
            val state = resources.getString(if (saved) R.string.browser_bookmark_on else R.string.browser_bookmark_off)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                stateDescription = state
            } else {
                contentDescription = resources.getString(R.string.browser_bookmark_state, resources.getString(R.string.browser_bookmark_label), state)
            }
        }
    }

    fun setActions(
        actions: List<MenuAction>,
        switchStates: Map<String, Boolean>,
        canGoForward: Boolean,
        clicked: (MenuAction) -> Unit,
    ) {
        if (pageOverflow) {
            val offered = V12BrowserOverflow.actions(actions)
            if (offered.isEmpty()) addInformation(activity.getString(R.string.browser_menu_empty))
            val (icons, rows) = offered.partition { it.id in V12BrowserOverflow.icons }
            if (icons.isNotEmpty()) addV12IconRow(icons, canGoForward, clicked)
            rows.forEach { action ->
                val checked = switchStates[action.id]
                if (checked != null) addSwitch(action, checked, clicked)
                else addV12Row(action.label, v12MenuIcon(action.id), claude = false) { clicked(action) }
            }
            return
        }
        if (actions.isEmpty()) addInformation(activity.getString(R.string.browser_menu_empty))
        addGroupedActions(actions, switchStates, canGoForward, clicked)
        // Context sheets are shown before their actions arrive; measure again with the rows present.
        if (contextOptions && dialog.isShowing) sizeToWindow()
    }

    private fun addGroupedActions(
        actions: List<MenuAction>,
        switchStates: Map<String, Boolean>,
        canGoForward: Boolean,
        clicked: (MenuAction) -> Unit,
    ) {
        actions.groupBy(MenuAction::group).forEach { (group, rows) ->
            if (group == MenuGroup.ICONS && !tablet) {
                val (icons, extra) = rows.partition { icon(it.id) != null }
                if (icons.isNotEmpty()) addIconRow(icons, canGoForward, clicked)
                extra.forEach { action -> addButton(action.label) { clicked(action) } }
            } else if (v12) {
                groupTitle(group)?.let { controls.addView(v12GroupHeading(activity, palette, activity.getString(it))) }
                rows.forEach { action ->
                    val checked = switchStates[action.id]
                    if (checked != null) addSwitch(action, checked, clicked)
                    else if (contextOptions && action.id == MenuIds.SearchImage && imageSearch != null) {
                        addImageProviders(imageSearch!!)
                    } else addV12Row(action.label, v12MenuIcon(action.id), claude = group == MenuGroup.WITH_CLAUDE ||
                        action.id in v12ClaudeMenuIds) { clicked(action) }
                }
            } else {
                groupTitle(group)?.let { addHeading(activity.getString(it), size = 14) }
                rows.forEach { action ->
                    val checked = switchStates[action.id]
                    if (checked != null) addSwitch(action, checked, clicked)
                    else addButton(action.label) { clicked(action) }
                }
            }
        }
    }

    /**
     * B44 (#88): the frame's card. Four 64 tiles (each a 48 dp or larger target), then the chevron rows; whatever else
     * the registry offers follows in its groups so no action is lost on a tablet.
     */
    private fun addTabletActions(actions: List<MenuAction>, switchStates: Map<String, Boolean>, clicked: (MenuAction) -> Unit) {
        val layout = V12TabletMenu.layout(actions, copyLink != null)
        val byId = actions.associateBy(MenuAction::id)
        v12Expand?.visibility = View.GONE
        if (layout.tiles.isNotEmpty()) {
            val tiles = LinearLayout(activity).apply {
                setPadding(activity.v12Px(12), activity.v12Px(8), activity.v12Px(12), activity.v12Px(4))
            }
            layout.tiles.forEach { id ->
                val action = byId[id]
                val label = when (id) {
                    MenuIds.Bookmark -> activity.getString(R.string.b44_menu_save_page)
                    V12TabletMenu.COPY_LINK -> activity.getString(R.string.b44_menu_copy_link)
                    else -> action?.label.orEmpty()
                }
                val tile = ImageButton(activity).apply {
                    contentDescription = if (id == V12TabletMenu.COPY_LINK) label else action?.label
                    background = RippleDrawable(ColorStateList.valueOf(palette.hairline),
                        GradientDrawable().apply { setColor(palette.sunken); cornerRadius = activity.v12Px(12).toFloat() }, null)
                    scaleType = android.widget.ImageView.ScaleType.CENTER
                    setImageDrawable(v12IconTile(V12TabletMenu.TILE_ICONS.getValue(id), label, palette.accent, palette.text))
                    minimumWidth = activity.v12Px(V12Sheet.SLOT)
                    minimumHeight = activity.v12Px(V12Sheet.SLOT)
                    isFocusable = true
                    setOnClickListener {
                        if (id == V12TabletMenu.COPY_LINK) { dismiss(); copyLink?.invoke() } else action?.let(clicked)
                    }
                }
                if (id == MenuIds.Bookmark) {
                    bookmark = tile
                    tile.isEnabled = false
                    tile.alpha = 0.5f
                    val pending = activity.getString(R.string.browser_bookmark_loading)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = pending
                    else tile.contentDescription = activity.getString(R.string.browser_bookmark_state, action?.label.orEmpty(), pending)
                }
                tiles.addView(tile, LinearLayout.LayoutParams(0, activity.v12Px(64), 1f).apply {
                    marginStart = activity.v12Px(4); marginEnd = activity.v12Px(4)
                })
            }
            controls.addView(tiles, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        layout.rows.forEach { id ->
            val action = byId.getValue(id)
            val row = V12Row(activity, palette, V12TabletMenu.rowIcon(id), action.label, iconColor = palette.accent).apply {
                contentDescription = action.label
                titleView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isFocusable = true
                setOnClickListener { clicked(action) }
                addTrailing(android.widget.ImageView(activity).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setImageDrawable(V12IconDrawable(activity, V12Icon.CHEVRON_RIGHT, palette.muted, activity.v12Px(V12Sheet.ROW_ICON)))
                })
            }
            controls.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            controls.addView(v12Hairline(activity, palette))
        }
        if (layout.rest.isNotEmpty()) addGroupedActions(layout.rest, switchStates, canGoForward = true, clicked)
        expanded = true
    }

    fun addButton(label: String, click: () -> Unit) {
        if (v12) return addV12Row(label, null, claude = false, click)
        controls.addView(menuButton(activity, label, click),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun addInformation(label: String) {
        if (v12) {
            controls.addView(TextView(activity).apply {
                text = label
                v12Text(palette.muted, 14f)
                setPaddingRelative(activity.v12Px(V12Sheet.INSET), activity.v12Px(8), activity.v12Px(V12Sheet.INSET), activity.v12Px(8))
            })
            return
        }
        controls.addView(menuText(activity, label, 15).apply {
            setTextColor(context.getColor(R.color.browser_menu_secondary))
            setPadding(menuDp(context, 12), menuDp(context, 4), menuDp(context, 12), menuDp(context, 6))
        })
    }

    private fun addHeading(label: String, size: Int) {
        controls.addView(menuText(activity, label, size).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(menuDp(context, 12), menuDp(context, 12), menuDp(context, 12), menuDp(context, 4))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        })
    }

    private fun addIconRow(rows: List<MenuAction>, canGoForward: Boolean, clicked: (MenuAction) -> Unit) {
        if (v12) return addV12IconRow(rows, canGoForward, clicked)
        val icons = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumWidth = rows.size * menuDp(activity, 48)
            setPadding(0, menuDp(activity, 6), 0, menuDp(activity, 6))
            background = menuBackground(activity, R.color.browser_menu_icon_background, 16)
        }
        for (action in rows) {
            val button = ImageButton(activity).apply {
                contentDescription = action.label
                background = menuRipple(activity)
                imageTintList = ColorStateList.valueOf(context.getColor(R.color.browser_menu_accent))
                minimumWidth = menuDp(context, 48)
                minimumHeight = menuDp(context, 48)
                icon(action.id)?.let(::setImageResource)
                isFocusable = true
                setOnClickListener { clicked(action) }
                if (action.id == MenuIds.Forward) {
                    isEnabled = canGoForward
                    if (!canGoForward) alpha = 0.5f
                }
            }
            if (action.id == MenuIds.Bookmark) {
                bookmark = button
                button.isEnabled = false
                button.alpha = 0.5f
                val pending = activity.getString(R.string.browser_bookmark_loading)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) button.stateDescription = pending
                else button.contentDescription = activity.getString(R.string.browser_bookmark_state, action.label, pending)
            }
            icons.addView(button, LinearLayout.LayoutParams(0, menuDp(activity, 52), 1f))
        }
        controls.addView(HorizontalScrollView(activity).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            addView(icons, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun icon(id: String): Int? = when (id) {
        MenuIds.Forward -> R.drawable.browser_menu_forward
        MenuIds.Bookmark -> R.drawable.browser_menu_bookmark
        MenuIds.DownloadPage -> R.drawable.browser_menu_download
        MenuIds.SiteInformation -> R.drawable.browser_menu_information
        MenuIds.Reload -> R.drawable.browser_menu_reload
        else -> null
    }

    @Suppress("UseSwitchCompatOrMaterialCode")
    private fun addSwitch(action: MenuAction, checked: Boolean, clicked: (MenuAction) -> Unit) {
        if (v12) {
            controls.addView(Switch(activity).apply {
                text = action.label
                contentDescription = action.label
                v12Text(palette.text, V12Sheet.ROW_TITLE_SP)
                v12Switch(palette)
                isFocusable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                background = v12RowBackground(palette)
                minHeight = activity.v12Px(V12Sheet.ROW)
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = activity.v12Px(V12Sheet.ROW_ICON_GAP)
                v12MenuIcon(action.id)?.let { icon ->
                    val glyph = V12IconDrawable(activity, icon, palette.text, activity.v12Px(V12Sheet.ROW_ICON))
                    glyph.setBounds(0, 0, glyph.intrinsicWidth, glyph.intrinsicHeight)
                    setCompoundDrawablesRelative(glyph, null, null, null)
                }
                setPaddingRelative(activity.v12Px(V12Sheet.INSET), activity.v12Px(4), activity.v12Px(V12Sheet.INSET), activity.v12Px(4))
                isChecked = checked
                setOnClickListener { clicked(action) }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        controls.addView(Switch(activity).apply {
            text = action.label
            contentDescription = action.label
            textSize = 16f
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setTextColor(context.getColor(R.color.browser_menu_text))
            background = menuRipple(context)
            minHeight = menuDp(context, 48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(menuDp(context, 12), menuDp(context, 8), menuDp(context, 12), menuDp(context, 8))
            isChecked = checked
            setOnClickListener { clicked(action) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun groupTitle(group: MenuGroup): Int? = when (group) {
        MenuGroup.TABS -> R.string.tabs
        MenuGroup.YOUR_BROWSING -> R.string.browser_menu_browsing
        MenuGroup.THIS_PAGE -> R.string.browser_menu_this_page
        MenuGroup.WITH_CLAUDE -> R.string.browser_menu_with_claude
        MenuGroup.LEMMA -> R.string.browser_menu_lemma
        MenuGroup.QUICK_DELETE -> R.string.browser_menu_quick_delete
        else -> null
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        expand.setText(if (value) R.string.browser_menu_collapse else R.string.browser_menu_expand)
        v12Expand?.apply {
            contentDescription = activity.getString(if (value) R.string.browser_menu_collapse else R.string.browser_menu_expand)
            rotation = if (value) 0f else 180f
        }
        sizeToWindow()
    }

    private fun addImageProviders(search: Pair<MenuImageSearchProvider, (MenuImageSearchProvider) -> Unit>) {
        val (preferred, select) = search
        val providers = MenuImageSearchProvider.ordered(preferred)
        val primary = activity.getString(R.string.b46_image_search_with, preferred.label)
        controls.addView(V12Row(activity, palette, V12Icon.CAMERA, primary).apply {
            contentDescription = primary
            titleView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isFocusable = true
            setOnClickListener { select(preferred) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        controls.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(activity).apply {
                setPaddingRelative(activity.v12Px(V12Sheet.INSET + V12Sheet.ROW_ICON + V12Sheet.ROW_ICON_GAP), 0,
                    activity.v12Px(V12Sheet.INSET), 0)
                providers.drop(1).forEach { provider ->
                    addView(Button(activity).apply {
                        text = provider.label
                        v12Chip(palette, on = false)
                        minimumHeight = activity.v12Px(48)
                        minHeight = activity.v12Px(48)
                        minimumWidth = activity.v12Px(48)
                        minWidth = activity.v12Px(48)
                        setOnClickListener { select(provider) }
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = activity.v12Px(8) })
                }
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** B43: a v12 row (22 icon, 15 text); the Claude rows draw their icon in the info ink as in the frames. */
    private fun addV12Row(label: String, icon: V12Icon?, claude: Boolean, click: () -> Unit) {
        controls.addView(V12Row(activity, palette, icon, label, iconColor = if (claude) palette.info else palette.text).apply {
            contentDescription = label
            titleView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isFocusable = true
            setOnClickListener { click() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /**
     * B43: what a link, image or media menu is about, as the frames' card under the head (v9-b06, v9-b07): a 40 tile
     * with the kind's icon, the title (link text, alt text, or the file's name), then the address (an image: its host).
     */
    private fun addV12Subject(header: MenuHeader) {
        val subject = v12MenuSubject(header) ?: return
        val icon = when (header.title) {
            R.string.browser_image_menu -> V12Icon.IMAGE
            R.string.browser_video_menu -> V12Icon.PREVIEW
            R.string.browser_audio_menu -> V12Icon.LISTEN
            else -> V12Icon.LINK
        }
        controls.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.v12Px(V12Sheet.LIST_ROW)
            setPaddingRelative(activity.v12Px(V12Sheet.INSET), activity.v12Px(8), activity.v12Px(V12Sheet.INSET), activity.v12Px(8))
            addView(android.widget.ImageView(activity).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = android.widget.ImageView.ScaleType.CENTER
                background = GradientDrawable().apply {
                    setColor(palette.sunken)
                    cornerRadius = activity.v12Px(10).toFloat()
                }
                setImageDrawable(V12IconDrawable(activity, icon, palette.text, activity.v12Px(V12Sheet.ROW_ICON)))
            }, LinearLayout.LayoutParams(activity.v12Px(40), activity.v12Px(40)).apply { marginEnd = activity.v12Px(12) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(activity).apply {
                    text = subject.first
                    v12Text(palette.text, V12Sheet.ROW_TITLE_SP, 600)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                subject.second?.let {
                    addView(TextView(activity).apply {
                        text = it
                        v12Text(palette.muted, V12Sheet.ROW_DETAIL_SP)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                        textDirection = View.TEXT_DIRECTION_LTR
                    })
                }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        controls.addView(v12Hairline(activity, palette))
    }

    /** B43: the frame's icon row: 22 icons with their 12 labels under them, five across. */
    private fun addV12IconRow(rows: List<MenuAction>, canGoForward: Boolean, clicked: (MenuAction) -> Unit) {
        val icons = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.v12Px(8), activity.v12Px(4), activity.v12Px(8), activity.v12Px(4))
        }
        for (action in rows) {
            val enabled = action.id != MenuIds.Forward || canGoForward
            val button = ImageButton(activity).apply {
                contentDescription = action.label
                background = v12SlotBackground(palette)
                scaleType = android.widget.ImageView.ScaleType.CENTER
                setImageDrawable(v12IconTile(v12MenuIcon(action.id) ?: V12Icon.MORE, v12IconLabel(action),
                    if (enabled) palette.text else palette.tertiary, if (enabled) palette.muted else palette.tertiary))
                minimumWidth = activity.v12Px(V12Sheet.SLOT)
                minimumHeight = activity.v12Px(64)
                isFocusable = true
                isEnabled = enabled
                setOnClickListener { clicked(action) }
            }
            if (action.id == MenuIds.Bookmark) {
                bookmark = button
                button.isEnabled = false
                button.alpha = 0.5f
                val pending = activity.getString(R.string.browser_bookmark_loading)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) button.stateDescription = pending
                else button.contentDescription = activity.getString(R.string.browser_bookmark_state, action.label, pending)
            }
            icons.addView(button, LinearLayout.LayoutParams(0, activity.v12Px(64), 1f))
        }
        controls.addView(icons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        controls.addView(View(activity).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(palette.hairline)
        }, LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, activity.v12Px(1))))
    }

    private fun v12IconLabel(action: MenuAction): String = when (action.id) {
        MenuIds.Bookmark -> activity.getString(R.string.b43_menu_bookmark)
        MenuIds.DownloadPage -> activity.getString(R.string.b43_menu_download)
        MenuIds.SiteInformation -> activity.getString(R.string.b43_menu_site_info)
        else -> action.label
    }

    private fun v12IconTile(icon: V12Icon, label: String, color: Int, labelColor: Int = palette.muted) =
        V12IconDrawable(activity, icon, color, activity.v12Px(V12Size.ICON), label = label, labelColor = labelColor)

    private fun sizeToWindow() {
        val bounds = activity.window.decorView.height
        val screen = menuDp(activity, activity.resources.configuration.screenHeightDp)
        val visible = android.graphics.Rect().also(activity.window.decorView::getWindowVisibleDisplayFrame)
        // A floating dialog must fit the visible window, not the activity's edge-to-edge decor.
        // Otherwise its ScrollView measures behind system insets and its last rows cannot be reached.
        val available = listOf(bounds, screen, visible.height()).filter { it > 0 }.minOrNull() ?: screen
        if (contextOptions) {
            // Link/image sheets open at their content height rather than hiding actions behind a half-height scroll.
            // Measure the actual rows (including large text, wrapped labels and optional actions) at the panel width.
            val width = v12SheetWidth(activity, wide, V12Sheet.MENU_WIDTH)
            val measureWidth = if (wide) width else visible.width().takeIf { it > 0 }
                ?: activity.resources.displayMetrics.widthPixels
            controls.measure(View.MeasureSpec.makeMeasureSpec(measureWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val maximum = if (wide) available - 2 * activity.v12Px(V12Sheet.PANEL_MARGIN)
                else available - activity.v12Px(16)
            val desired = controls.measuredHeight + activity.v12Px(V12Sheet.HEAD + 1)
            dialog.window?.setLayout(width, v12ContextMenuHeight(desired, maximum, expanded))
            return
        }
        if (v12 && wide) {
            // The frames' dialog: 388 wide, 16 above the bottom edge, never taller than the window inside its margins.
            val inside = (available - 2 * activity.v12Px(V12Sheet.PANEL_MARGIN)).coerceAtLeast(1)
            if (tablet) {
                dialog.window?.setLayout(v12SheetWidth(activity, wide = true, panel = V12Sheet.MENU_WIDTH),
                    activity.v12Px(TABLET_MENU_HEIGHT).coerceIn(1, inside))
                return
            }
            dialog.window?.setLayout(v12SheetWidth(activity, wide = true, panel = V12Sheet.MENU_WIDTH),
                (if (expanded) inside else available / 2).coerceIn(1, inside))
            return
        }
        dialog.window?.setLayout(MATCH_PARENT, (if (expanded) available else available / 2).coerceAtLeast(1))
    }
}

/** B46: keep all available context actions visible, with scrolling when the content exceeds the window. */
internal fun v12ContextMenuHeight(content: Int, maximum: Int, expanded: Boolean): Int {
    val limit = maximum.coerceAtLeast(1)
    return if (expanded) limit else content.coerceIn(1, limit)
}

/** B44: the frame's Menu card on a tablet is 544 dp tall (native-browser-menu-ipad), or the window inside its margins. */
private const val TABLET_MENU_HEIGHT = 544

/**
 * B43: the v12 sheet titles of the frames ("Link options", "Image options", "Private browser menu"); the page menu of
 * a personal tab keeps "Browser menu".
 */
internal fun v12MenuTitle(title: Int, private: Boolean = false): Int = when (title) {
    R.string.browser_link_menu -> R.string.b43_link_options
    R.string.browser_image_menu -> R.string.b43_image_options
    R.string.browser_video_menu -> R.string.b43_video_options
    R.string.browser_audio_menu -> R.string.b43_audio_options
    R.string.browser_menu_title -> if (private) R.string.b43_private_menu_title else title
    else -> title
}

/**
 * B43: the subject card's two lines: a link's text and its address (v9-b06); an image's alt text or file name and its
 * host (v9-b07); a medium's description or host and its address. Null when the menu is about the page itself.
 */
internal fun v12MenuSubject(header: MenuHeader, display: (String) -> String = ::menuDisplayText): Pair<String, String?>? {
    val detail = header.detail?.takeIf(String::isNotBlank)?.let(display)
    val url = header.url?.takeIf(String::isNotBlank) ?: return detail?.let { it to null }
    val parsed = webAddress(url)
    val host = parsed?.host?.takeIf(String::isNotBlank)?.let(display)
    return if (header.title == R.string.browser_image_menu) {
        val file = parsed?.path?.substringAfterLast('/')?.takeIf(String::isNotBlank)?.let(display)
        val title = detail ?: file ?: host ?: display(url)
        title to host?.takeIf { it != title }
    } else {
        val address = display(url)
        val title = detail ?: host ?: address
        title to address.takeIf { it != title }
    }
}

/** B43: the Claude rows whose icon takes the info ink (frames v9-b05 to v9-b07). */
internal val v12ClaudeMenuIds = setOf(MenuIds.AskAboutPage, MenuIds.AskAboutLink, MenuIds.AskAboutImage, MenuIds.AskAboutMoment,
    MenuIds.DrawToAsk, MenuIds.ResearchThis, MenuIds.WatchWithClaude, MenuIds.LetClaudeDrive, MenuIds.WhatClaudeSaw, MenuIds.SelectionAsk,
    MenuIds.FindImageSource)

/** B43: each menu row's 22 icon, as the frames draw it (v12 set plus the sheet content icons). */
internal fun v12MenuIcon(id: String): V12Icon? = when (id) {
    MenuIds.Forward -> V12Icon.ARROW_RIGHT
    MenuIds.Bookmark, MenuIds.Bookmarks -> V12Icon.STAR
    MenuIds.DownloadPage, MenuIds.Downloads, MenuIds.DownloadLink, MenuIds.DownloadImage, MenuIds.Print,
    MenuIds.PageSaveOptions, MenuIds.MediaSaveOptions, MenuIds.MediaSaveMoment -> V12Icon.DOWNLOAD
    MenuIds.SiteInformation -> V12Icon.SITE
    MenuIds.Reload, MenuIds.MediaLoop -> V12Icon.RELOAD
    MenuIds.NewTab, MenuIds.OpenLinkNewTab, MenuIds.OpenImageNewTab, MenuIds.AddToHomeScreen, MenuIds.MakeCard -> V12Icon.PLUS
    MenuIds.NewPrivateTab, MenuIds.OpenLinkPrivateTab -> V12Icon.PRIVATE
    MenuIds.OpenPageInMiniBrowser, MenuIds.OpenLinkInMiniBrowser, MenuIds.PagePictureInPicture, MenuIds.MediaPictureInPicture -> V12Icon.MINI
    MenuIds.History -> V12Icon.HISTORY
    MenuIds.ReadingList, MenuIds.AddToReadingList -> V12Icon.READING
    MenuIds.RecentTabs -> V12Icon.LAYERS
    MenuIds.SharePage, MenuIds.ShareLink, MenuIds.ShareImage, MenuIds.SelectionShare -> V12Icon.SHARE
    MenuIds.FindInPage, MenuIds.ResearchThis, MenuIds.SelectionSearch -> V12Icon.SEARCH
    MenuIds.PageTranslate, MenuIds.SelectionTranslate -> V12Icon.TRANSLATE
    MenuIds.PageListen -> V12Icon.LISTEN
    MenuIds.ReaderView, MenuIds.SelectionDefine -> V12Icon.READER
    MenuIds.Zoom -> V12Icon.ZOOM
    MenuIds.DesktopSite -> V12Icon.DESKTOP
    MenuIds.OpenInApp, MenuIds.BackToWorkspace -> V12Icon.EXTERNAL
    MenuIds.AskAboutPage, MenuIds.AskAboutLink, MenuIds.AskAboutImage, MenuIds.AskAboutMoment, MenuIds.SelectionAsk -> V12Icon.ASK
    MenuIds.DrawToAsk, MenuIds.Highlight -> V12Icon.EDIT
    MenuIds.WatchWithClaude, MenuIds.WhatClaudeSaw, MenuIds.PreviewLink -> V12Icon.PREVIEW
    MenuIds.LetClaudeDrive -> V12Icon.ARROW_RIGHT
    MenuIds.PinnedAnswers -> V12Icon.BOOKMARK
    MenuIds.BrowsingMemories, MenuIds.SelectionExplain -> V12Icon.HINT
    MenuIds.DriveTasks, MenuIds.Settings, MenuIds.SelectionSelectAll -> V12Icon.LIST
    MenuIds.QuickDelete -> V12Icon.TRASH
    MenuIds.OpenLinkInGroup -> V12Icon.GROUP
    MenuIds.CopyLink, MenuIds.CopyLinkText, MenuIds.CopyImage, MenuIds.MediaCopyAddress, MenuIds.SelectionCopy -> V12Icon.COPY
    MenuIds.SearchImage -> V12Icon.CAMERA
    MenuIds.FindImageSource -> V12Icon.SCAN
    MenuIds.SaveToLemma -> V12Icon.INBOX
    MenuIds.MediaShowControls -> V12Icon.SETTINGS
    else -> null
}

internal fun menuButton(context: Context, label: String, click: () -> Unit): Button = Button(context).apply {
    text = label
    isAllCaps = false
    textSize = 16f
    setTextColor(context.getColor(R.color.browser_menu_text))
    minHeight = menuDp(context, 48)
    minWidth = menuDp(context, 48)
    gravity = Gravity.CENTER_VERTICAL or Gravity.START
    setPadding(menuDp(context, 12), menuDp(context, 8), menuDp(context, 12), menuDp(context, 8))
    background = menuRipple(context)
    setOnClickListener { click() }
}

internal fun menuText(context: Context, label: String, size: Int): TextView = TextView(context).apply {
    text = label
    textSize = size.toFloat()
    setTextColor(context.getColor(R.color.browser_menu_text))
}

internal fun menuDp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

internal fun menuBackground(context: Context, color: Int, radius: Int, border: Boolean = false) =
    GradientDrawable().apply {
        setColor(context.getColor(color))
        cornerRadius = menuDp(context, radius).toFloat()
        if (border) setStroke(menuDp(context, 1), context.getColor(R.color.browser_menu_border))
    }

private fun menuRipple(context: Context) = RippleDrawable(
    ColorStateList.valueOf(context.getColor(R.color.browser_menu_ripple)), null,
    GradientDrawable().apply {
        setColor(Color.WHITE)
        cornerRadius = menuDp(context, 12).toFloat()
    },
)
