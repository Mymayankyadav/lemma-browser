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

internal data class MenuHeader(val title: Int, val detail: String? = null, val url: String? = null)

internal class BrowserMenuSheet(
    private val activity: Activity,
    secure: Boolean,
    header: MenuHeader,
) {
    var onDismiss: (() -> Unit)? = null
    val bookmarkState = MenuBookmarkState()
    private var expanded = false
    private var bookmark: ImageButton? = null
    private val dialog = Dialog(activity)
    private val controls = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(menuDp(activity, 12), 0, menuDp(activity, 12), menuDp(activity, 12))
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
    private val body = LinearLayout(activity).apply {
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
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.35f)
            if (secure) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val title = activity.getString(header.title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) body.accessibilityPaneTitle = title
        addHeading(title, size = 22)
        header.detail?.takeIf(String::isNotBlank)?.let { addInformation(menuDisplayText(it)) }
        header.url?.let { address ->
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
            setImageResource(if (saved) R.drawable.browser_menu_bookmarked else R.drawable.browser_menu_bookmark)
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
        if (actions.isEmpty()) addInformation(activity.getString(R.string.browser_menu_empty))
        actions.groupBy(MenuAction::group).forEach { (group, rows) ->
            if (group == MenuGroup.ICONS) {
                val (icons, extra) = rows.partition { icon(it.id) != null }
                if (icons.isNotEmpty()) addIconRow(icons, canGoForward, clicked)
                extra.forEach { action -> addButton(action.label) { clicked(action) } }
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

    fun addButton(label: String, click: () -> Unit) {
        controls.addView(menuButton(activity, label, click),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun addInformation(label: String) {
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
        sizeToWindow()
    }

    private fun sizeToWindow() {
        val bounds = activity.window.decorView.height
        val screen = menuDp(activity, activity.resources.configuration.screenHeightDp)
        val visible = android.graphics.Rect().also(activity.window.decorView::getWindowVisibleDisplayFrame)
        // A floating dialog must fit the visible window, not the activity's edge-to-edge decor.
        // Otherwise its ScrollView measures behind system insets and its last rows cannot be reached.
        val available = listOf(bounds, screen, visible.height()).filter { it > 0 }.minOrNull() ?: screen
        dialog.window?.setLayout(MATCH_PARENT, (if (expanded) available else available / 2).coerceAtLeast(1))
    }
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
