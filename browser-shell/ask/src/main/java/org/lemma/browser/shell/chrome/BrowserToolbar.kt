// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageButton
import android.widget.HorizontalScrollView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as CoreR
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ask.companionEntry
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.marks.MarksRail
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.ToolbarShortcut
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.settings.ToolbarShortcut as LineShortcut
import org.lemma.browser.shell.profiles.ProfileSwitchHost
import java.net.URI
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun View.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

internal data class ChromeColors(val surface: Int, val pill: Int, val ink: Int, val secondary: Int, val accent: Int) {
    constructor(context: Context, privateMode: Boolean = false) : this(
        surface = if (context.nightMode) 0xFF242021.toInt() else 0xFFFCF7F3.toInt(),
        pill = if (context.nightMode) 0xFF393236.toInt() else 0xFFF2E8E5.toInt(),
        ink = if (context.nightMode) 0xFFF7EEEB.toInt() else 0xFF30262A.toInt(),
        secondary = if (context.nightMode) 0xFFCFC0C6.toInt() else 0xFF695A62.toInt(),
        accent = when {
            privateMode -> if (context.nightMode) 0xFFD2B2F6.toInt() else 0xFF70499E.toInt()
            context.nightMode -> 0xFFEFABBA.toInt()
            else -> 0xFF9F465F.toInt()
        },
    )
}

private val Context.nightMode: Boolean
    get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

internal fun browserDisplayAddress(address: String): Pair<String, String>? {
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    if (uri.userInfo != null) return null
    val host = uri.rawAuthority ?: uri.scheme?.takeIf { it == "file" } ?: return null
    val path = buildString {
        append(uri.rawPath.orEmpty())
        uri.rawQuery?.let { append('?').append(it) }
        uri.rawFragment?.let { append('#').append(it) }
    }
    return host to path
}

internal data class ToolbarState @JvmOverloads constructor(
    val address: String?,
    val searchTerms: String?,
    val siteStatus: Int,
    val backHistory: Boolean,
    val forward: Boolean,
    val tabCount: Int,
    val popup: Boolean,
    val trayOpen: Boolean,
    val capacity: Boolean,
    val canBookmark: Boolean,
    val canShare: Boolean,
    val canReload: Boolean,
    val loading: Boolean,
    val progress: Int,
    /** B42: the page title for the v12 focus bar. */
    val title: String? = null,
    /** B43: the page is an error page (its title is the failure's). */
    val failed: Boolean = false,
    val offline: Boolean = false,
    val group: LineGroupBar.Group? = null,
    val firstPage: Boolean = false,
    val newPage: Boolean = false,
    val canSplit: Boolean = false,
    val splitActive: Boolean = false,
    val secondary: Boolean = false,
)

internal fun lineStatusSign(state: ToolbarState): Int? = when {
    state.loading -> null
    state.offline -> CoreR.drawable.line_icon_wifioff
    state.failed || state.address == null -> null
    state.siteStatus == R.string.browser_connection_secure -> CoreR.drawable.line_icon_lock
    state.siteStatus == R.string.browser_connection_insecure -> CoreR.drawable.line_icon_warn
    state.siteStatus == R.string.browser_site_file -> CoreR.drawable.line_icon_file
    else -> CoreR.drawable.line_icon_info
}

internal enum class LineAddressChoice(val shortcut: LineShortcut, val label: Int, val icon: Int) {
    SHARE(LineShortcut.SHARE, R.string.line_address_share, CoreR.drawable.line_icon_share),
    LISTEN(LineShortcut.LISTEN, R.string.line_address_listen, CoreR.drawable.line_icon_ear),
    STAR(LineShortcut.BOOKMARK, R.string.line_address_star, CoreR.drawable.line_icon_star),
    DRAW(LineShortcut.DRAW_TO_ASK, R.string.line_address_draw, CoreR.drawable.line_icon_pencil),
}

/** A missing or unavailable override leaves the regular profile button in place. */
internal fun lineAddressChoice(
    shortcut: LineShortcut,
    page: ToolbarState,
    privateMode: Boolean,
    canListen: () -> Boolean,
    canDraw: () -> Boolean,
): LineAddressChoice? {
    if (privateMode || page.firstPage || page.newPage || page.failed || page.address.isNullOrBlank()) return null
    val choice = LineAddressChoice.entries.firstOrNull { it.shortcut == shortcut } ?: return null
    return choice.takeIf {
        when (it) {
            LineAddressChoice.SHARE -> page.canShare
            LineAddressChoice.LISTEN -> canListen()
            LineAddressChoice.STAR -> page.canBookmark
            LineAddressChoice.DRAW -> canDraw()
        }
    }
}

internal class BrowserToolbar(
    private val context: Context,
    private val privateMode: Boolean,
    private val actions: Actions,
) {
    data class Actions @JvmOverloads constructor(
        val edit: () -> Unit,
        val siteInfo: () -> Unit,
        val reloadStop: () -> Unit,
        val back: () -> Unit,
        val forward: () -> Unit,
        val history: (Boolean) -> Boolean,
        val newTab: () -> Unit,
        val share: () -> Unit,
        val bookmark: () -> Unit,
        val ask: () -> Unit,
        val tabs: () -> Unit,
        val menu: (View) -> Unit,
        val swipeTab: (Int) -> Unit,
        val openTray: () -> Unit,
        /** B42: the v12 focus bar's Close leaves the browser. */
        val close: () -> Unit = {},
        val destination: ((String) -> Unit)? = null,
        val newPrivate: (() -> Unit)? = null,
        val readAloud: (() -> Unit)? = null,
        val canReadAloud: () -> Boolean = { false },
        val drawToAsk: (() -> Unit)? = null,
        val canDrawToAsk: () -> Boolean = { false },
        val split: (() -> Unit)? = null,
    )

    private val colors = ChromeColors(context, privateMode)
    val top = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(colors.surface)
    }
    val bottom = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(colors.surface)
    }
    private var collapsed = false
    private var v12CollapseAnimator: ValueAnimator? = null
    private var pageChrome: FrameLayout? = null
    private var clearChip: Button? = null
    private var shortcut = ToolbarShortcut.FORWARD
    private var layoutKey: Triple<AddressBarPosition, Boolean, Boolean>? = null
    private var state: ToolbarState? = null
    /** B42: true while the v12 chrome is drawn ([org.lemma.browser.shell.omnibox.BrowserChromePreferences.v12Look]). */
    private var line = false
    private var lineControls: LineBar? = null
    private var lineTablet: LineTabletBar? = null
    private var lineNote: LineNote? = null
    private var lineWait: TextView? = null
    private var lineGroup: LineGroupBar? = null
    private var destinations: LineDestinations? = null
    private var lineShortcut = LineShortcut.PERSONAL_OR_PRIVATE
    private var linePresentation: Triple<ToolbarState, Assistant?, LineAddressChoice?>? = null
    var topAvailable = true
        set(value) {
            if (field == value) return
            field = value
            if (line) updateCollapse(collapsed, false)
        }
    val focusTarget get() = lineTablet?.findViewById<View>(R.id.browser_omnibox)
        ?: lineControls?.findViewById<View>(R.id.browser_omnibox) ?: address
    var covered = false
        set(value) {
            if (field == value) return
            field = value
            if (line) updateCollapse(collapsed, false)
        }

    fun note(words: CharSequence, button: CharSequence?, onButton: (() -> Unit)?) {
        lineNote?.show(words, button, onButton)
    }

    fun waiting(waiting: Boolean) {
        lineWait?.visibility = if (waiting) View.VISIBLE else View.GONE
    }

    private var v12 = false
    private var v12Wide = false
    private var palette = if (privateMode) V12Tokens.privatePalette(context) else V12Tokens.palette(context)
    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private val site = Button(context).apply {
        id = R.id.browser_site_chip
        background = ripple(colors.secondary)
        minWidth = dp(48)
        minimumWidth = dp(48)
        minHeight = dp(48)
        minimumHeight = dp(48)
        setTextColor(colors.ink)
        gravity = Gravity.CENTER
        maxLines = 1
        textSize = 12f
        isAllCaps = false
        isFocusable = true
        setOnClickListener { actions.siteInfo() }
    }
    val address = TextView(context).apply {
        id = R.id.browser_omnibox
        minimumWidth = dp(48)
        gravity = Gravity.CENTER_VERTICAL
        ellipsize = TextUtils.TruncateAt.END
        maxLines = 1
        textSize = 16f
        setTextColor(colors.ink)
        setPadding(0, 0, dp(4), 0)
        background = ripple(colors.secondary)
        isFocusable = true
        setOnClickListener { actions.edit() }
    }
    private val reload = iconButton(R.id.browser_reload_stop) { actions.reloadStop() }
    private val back = iconButton(R.id.browser_back) { actions.back() }.apply {
        setOnLongClickListener { actions.history(true) }
    }
    private val forward = iconButton(R.id.browser_forward) {
        when (availableShortcut()) {
            ToolbarShortcut.FORWARD -> actions.forward()
            ToolbarShortcut.NEW_TAB -> actions.newTab()
            ToolbarShortcut.SHARE -> actions.share()
            ToolbarShortcut.BOOKMARK -> actions.bookmark()
            ToolbarShortcut.DRAW_TO_ASK -> ask.performLongClick()
        }
    }.apply {
        setOnLongClickListener { availableShortcut() == ToolbarShortcut.FORWARD && actions.history(false) }
    }
    private val bookmark = iconButton(R.id.browser_bookmark) { actions.bookmark() }
    private var privateCompanionAvailable = false
    private val ask = iconButton(R.id.browser_ask) { button ->
        if (privateMode && privateCompanionAvailable) actions.ask()
        else if (v12) {
            if (!privateMode) button.companionEntry?.open?.invoke("")
        } else {
            val entry = button.companionEntry?.takeIf { !privateMode && it.canSend }
            if (entry != null) entry.open("") else actions.ask()
        }
    }.also { button ->
        if (!privateMode && context is Activity) CompanionBrowser.mountDefaultOnAttach(button, context)
    }
    private val tabs = iconButton(R.id.browser_tabs) { actions.tabs() }
    private val menu = iconButton(R.id.browser_menu) { actions.menu(it) }
    private val marksRail = if (privateMode) null else MarksRail(context) { chip, host ->
        clearChip = chip
        pageChrome = host
        placeClearChip()
    }.apply { id = R.id.b35_marks_rail }
    private val pill = ToolbarGestureRow(context, sideways = actions.swipeTab, upwards = actions.openTray).apply {
        id = R.id.browser_omnibox_pill
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(this@BrowserToolbar.colors.pill)
        }
        addView(site, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(address, LinearLayout.LayoutParams(0, dp(48), 1f))
        marksRail?.let(::addView)
    }
    private val actionRow = ToolbarGestureRow(context, upwards = actions.openTray, phoneActions = true).apply {
        id = R.id.browser_action_row
        gravity = Gravity.CENTER
    }
    private val actionScroll = HorizontalScrollView(context).apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        addView(actionRow, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
    }
    private val wideRow = ToolbarGestureRow(context, upwards = actions.openTray, beforeMeasure = ::fitProfileRow)
        .apply { gravity = Gravity.CENTER_VERTICAL }

    // The weighted address needs the space in this measure pass, including when Reader
    // appears or the host rebuilds the controls without changing the row's bounds.
    private fun fitProfileRow(width: Int) {
        val compact = v12 && profileSwitch != null && width <= dp(352)
        val visibility = if (compact) View.GONE else View.VISIBLE
        if (close.visibility != visibility) close.visibility = visibility
        if (tabs.visibility != visibility) tabs.visibility = visibility
    }

    private val progress = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val percent = state?.progress ?: 0
            val width = width * percent.coerceIn(0, 100) / 100f
            canvas.drawRect(0f, 0f, width, height.toFloat(), progressPaint)
        }
    }.apply {
        id = R.id.browser_load_progress
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.INVISIBLE
    }
    private val progressPaint = Paint().apply { color = colors.accent }

    // B42 · the v12 chrome: a focus bar (Close, the page title over its domain, Site information), the omnibox with a
    // status glyph, and on a phone the browser toolbar in the navigation band.
    private val close = iconButton(R.id.browser_v12_close) { actions.close() }
    private val title = TextView(context).apply {
        id = R.id.browser_v12_title
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD))
        setTextColor(palette.text)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val domain = TextView(context).apply {
        id = R.id.browser_v12_domain
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
        textSize = V12Size.DOMAIN_SP
        setTextColor(palette.muted)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val titles = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isFocusable = true
        addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(domain, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val focusBar = LinearLayout(context).apply {
        id = R.id.browser_v12_focus_bar
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(palette.page)
    }
    private val hairline = View(context).apply {
        setBackgroundColor(palette.hairline)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val siteStatus = ImageView(context).apply {
        id = R.id.browser_v12_site_status
        scaleType = ImageView.ScaleType.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val band = ToolbarGestureRow(context, upwards = actions.openTray).apply {
        id = R.id.browser_v12_band
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = dp(V12Size.BAND_RADIUS).toFloat()
            setColor(palette.surface)
            setStroke(maxOf(1, dp(1) / 2), palette.hairline)
        }
        elevation = dp(6).toFloat()
    }

    @JvmOverloads
    fun place(position: AddressBarPosition, shortcut: ToolbarShortcut, wide: Boolean, tabStrip: View, v12: Boolean = false, line: Boolean = false) {
        val layout = Triple(position, wide, v12)
        this.shortcut = shortcut
        lineShortcut = if (line && v12 && !privateMode) BrowserChromePreferences(context).lineToolbarShortcut
            else LineShortcut.PERSONAL_OR_PRIVATE
        val nextPalette = if (privateMode) V12Tokens.privatePalette(context) else V12Tokens.palette(context)
        if (layout != layoutKey || this.line != line || (v12 && palette != nextPalette)) {
            val retainedLine = lineControls.takeIf { this.line && line }
            if (this.v12 || v12) resetV12Collapse()
            layoutKey = layout
            palette = nextPalette
            listOf(tabStrip, progress, pill, reload, back, forward, bookmark, ask, tabs, menu).forEach(View::detach)
            listOf(close, titles, site, siteStatus, focusBar, hairline, band).forEach(View::detach)
            profileSwitch?.detach()
            top.removeAllViews()
            bottom.removeAllViews()
            actionRow.removeAllViews()
            wideRow.removeAllViews()
            focusBar.removeAllViews()
            band.removeAllViews()
            this.v12 = v12
            this.line = line && v12
            linePresentation = null
            lineControls = retainedLine
            lineTablet = null
            lineWait = null
            lineNote = null
            lineGroup = null
            v12Wide = v12 && wide
            applyLook()
            close.visibility = View.VISIBLE
            tabs.visibility = View.VISIBLE
            if (this.line) {
                placeLine(wide)
            } else if (v12) {
                placeV12(V12ChromeLayout.of(wide, position == AddressBarPosition.TOP, profileSwitch != null))
            } else if (wide) {
                top.addView(tabStrip, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                listOf(back, forward, reload).forEach { wideRow.addView(it, it.buttonParams()) }
                wideRow.addView(pill, LinearLayout.LayoutParams(0, pill.dp(48), 1f))
                wideRow.addView(bookmark, bookmark.buttonParams())
                profileSwitch?.let { wideRow.addView(it, it.buttonParams()) }
                listOf(ask, tabs, menu).forEach { wideRow.addView(it, it.buttonParams()) }
                top.addView(wideRow, LinearLayout.LayoutParams(MATCH_PARENT, wideRow.dp(56)))
                top.addView(progress, progressParams())
            } else {
                pill.addView(reload, reload.buttonParams())
                (listOf(back, forward, tabs) + listOfNotNull(profileSwitch) + listOf(ask, menu)).forEach {
                    actionRow.addView(it, LinearLayout.LayoutParams(it.dp(64), MATCH_PARENT))
                }
                val addressRow = if (position == AddressBarPosition.TOP) top else bottom
                if (position == AddressBarPosition.BOTTOM) addressRow.addView(progress, progressParams())
                addressRow.addView(pill, LinearLayout.LayoutParams(MATCH_PARENT, pill.dp(48)).apply {
                    marginStart = pill.dp(8)
                    marginEnd = pill.dp(8)
                    topMargin = pill.dp(2)
                    bottomMargin = pill.dp(2)
                })
                if (position == AddressBarPosition.TOP) addressRow.addView(progress, progressParams())
                bottom.addView(actionScroll, LinearLayout.LayoutParams(MATCH_PARENT, actionRow.dp(56)))
            }
            updateCollapse(collapsed, animate = false)
        }
        state?.let(::render)
    }

    /** B46D: the same single row on either edge, independent of screen width. */
    private fun placeV12(layout: V12ChromeLayout) {
        wideRow.setPadding(dp(4), 0, dp(4), 0)
        for (slot in layout.browserRow) {
            if (slot == V12Slot.OMNIBOX) {
                wideRow.addView(pill, LinearLayout.LayoutParams(0, dp(48), 1f))
            } else {
                controlFor(slot)?.let { control ->
                    control.detach()
                    wideRow.addView(control, if (control === askOverride) overrideParams() else control.buttonParams())
                }
            }
        }
        val host = if (layout.omniboxAtTop) top else bottom
        if (!layout.omniboxAtTop) host.addView(progress, progressParams())
        host.addView(wideRow, LinearLayout.LayoutParams(MATCH_PARENT, dp(V12Size.BROWSER_ROW)))
        if (layout.omniboxAtTop) host.addView(progress, progressParams())
    }

    private fun placeLine(wide: Boolean) {
        val ground = if (privateMode) LineFill.privateGround else LineFill.ground
        bottom.setBackgroundColor(ground.of(context))
        val group = LineGroupBar(context)
        lineGroup = group
        bottom.addView(group, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val wait = context.lineWords(context.getString(R.string.line_waiting_for_site),
            LineType(17f, 22f, 500), if (privateMode) LineWords.privateWords else LineWords.words).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        lineWait = wait
        bottom.addView(wait)
        val note = LineNote(context)
        lineNote = note
        bottom.addView(note, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (wide) {
            val tablet = LineTabletBar(context)
            lineTablet = tablet
            if (!privateMode && context is Activity) CompanionBrowser.mountDefaultOnAttach(tablet.assistantAnchor, context)
            top.addView(tablet, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val controls = lineControls ?: LineBar(context).also {
            if (!privateMode && context is Activity) CompanionBrowser.mountDefaultOnAttach(it.assistantAnchor, context)
        }
        controls.detach()
        lineControls = controls
        val holder = LineToolbarGestures(context, actions.swipeTab, actions.openTray) { bottom.lineHost()?.services }
        holder.addView(controls, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        bottom.addView(holder, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
            topMargin = dp(8)
            bottomMargin = dp(20)
        })
        destinations = actions.destination?.takeUnless { privateMode }?.let { navigate ->
            LineDestinations(context, navigate).also {
                it.visibility = View.GONE
                bottom.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
    }

    private fun addressChoice(page: ToolbarState) = lineAddressChoice(lineShortcut, page, privateMode,
        canListen = { actions.readAloud != null && actions.canReadAloud() },
        canDraw = { actions.drawToAsk != null && actions.canDrawToAsk() })

    private fun addressAction(
        page: ToolbarState,
        choice: LineAddressChoice?,
        leave: (() -> Unit) -> Unit = { it() },
    ): LineBar.AddressAction? {
        if (choice == null) return null
        return LineBar.AddressAction(context.getText(choice.label), choice.icon) {
            leave {
                // A chooser, navigation or reader dismissal may have invalidated this view.
                val current = state
                if (line && current != null && current.address == page.address && addressChoice(current) == choice) {
                    when (choice) {
                        LineAddressChoice.SHARE -> actions.share()
                        LineAddressChoice.LISTEN -> actions.readAloud?.invoke()
                        LineAddressChoice.STAR -> actions.bookmark()
                        LineAddressChoice.DRAW -> actions.drawToAsk?.invoke()
                    }
                }
            }
        }
    }

    private fun renderLine(state: ToolbarState) {
        val controls = lineControls ?: return
        val app = bottom.lineHost()?.assistant?.takeUnless { privateMode }
        val current = Triple(state.copy(progress = 0), app, addressChoice(state))
        if (linePresentation != current) {
            linePresentation = current
            val first = state.firstPage && !privateMode
            destinations?.visibility = if (first) View.VISIBLE else View.GONE
            (controls.parent as? View)?.let { holder ->
                val margins = holder.layoutParams as LinearLayout.LayoutParams
                margins.bottomMargin = dp(if (first) 4 else 20)
                holder.layoutParams = margins
            }
            val sign = if (state.newPage || state.secondary) null else lineStatusSign(state)
            val domain = state.address?.let(::browserDisplayAddress)?.first?.removePrefix("www.")
            val model = LineBar.Model(
                label = domain.orEmpty(), sign = sign, assistant = app, private = privateMode,
                hint = if (state.newPage && !first && !privateMode && !context.lineLarge)
                    context.getText(R.string.line_home_search) else null,
                newPrivate = if (first) actions.newPrivate else null,
                addressAction = addressAction(state, current.third),
                pages = state.tabCount, popup = state.popup, editOutside = actions.edit, siteInfo = actions.siteInfo,
                held = { actions.history(true) },
                ids = LineBar.Ids(R.id.browser_ask, R.id.browser_omnibox, R.id.browser_tabs, R.id.browser_menu,
                    R.id.browser_site_chip, R.id.b49_profile_switch),
                assistantTap = if (privateMode || state.secondary) null else ({
                    val press = bottom.lineHost()?.onAssistant
                    if (press != null) press() else {
                        val entry = lineTablet?.assistantAnchor?.companionEntry ?: controls.assistantAnchor.companionEntry ?: ask.companionEntry
                        entry?.open?.invoke("")
                    }
                }),
                assistantHold = if (privateMode || state.secondary) null else ({
                    (lineTablet?.assistantAnchor?.companionEntry ?: controls.assistantAnchor.companionEntry ?: ask.companionEntry)?.choose?.invoke()
                    Unit
                }),
                profile = profileSwitch?.takeIf { it.isEnabled && !first && !state.secondary }?.let { target -> { target.performClick(); Unit } },
                pageList = if (first) null else actions.tabs,
                menu = if (first) null else ({ actions.menu(lineTablet ?: controls) }), submit = {},
            )
            lineTablet?.bind(model, LineTabletBar.Navigation(
                back = actions.back, forward = actions.forward, reload = actions.reloadStop, bookmark = actions.bookmark,
                canBack = state.backHistory, canForward = state.forward, canReload = state.canReload,
                canBookmark = state.canBookmark, loading = state.loading,
                backId = R.id.browser_back, forwardId = R.id.browser_forward, reloadId = R.id.browser_reload_stop,
                bookmarkId = R.id.browser_bookmark,
                forwardHistory = { actions.history(false); Unit },
                split = actions.split?.takeIf { state.canSplit && !privateMode },
                splitActive = state.splitActive,
            ), state.trayOpen)
            controls.bind(if (lineTablet == null) model else LineBar.Model(
                mode = LineBar.Mode.SEARCH, private = privateMode, assistant = app,
                assistantTap = model.assistantTap, assistantHold = model.assistantHold,
                editOutside = actions.edit, submit = {},
            ))
            lineGroup?.show(state.group.takeIf { lineTablet == null })
        }
        controls.loading(if (state.loading) state.progress / 100f else null)
    }

    /** Reader has its own window. Hand each action back to the same live page after dismissal. */
    fun readerBar(leave: (() -> Unit) -> Unit): View? {
        val (state, app, choice) = linePresentation ?: return null
        val source = lineControls ?: return null
        return LineBar(context).apply {
            bind(LineBar.Model(
                label = state.address?.let(::browserDisplayAddress)?.first?.removePrefix("www.").orEmpty(),
                sign = lineStatusSign(state), assistant = app, private = privateMode, pages = state.tabCount,
                popup = state.popup, editOutside = { leave(actions.edit) }, siteInfo = { leave(actions.siteInfo) },
                addressAction = addressAction(state, choice, leave),
                held = { leave { actions.history(true) } }, pageList = { leave(actions.tabs) },
                assistantTap = if (privateMode) null else ({
                    leave {
                        val press = this@BrowserToolbar.bottom.lineHost()?.onAssistant
                        if (press != null) press()
                        else (source.assistantAnchor.companionEntry ?: ask.companionEntry)?.open?.invoke("")
                    }
                }),
                assistantHold = if (privateMode) null else ({
                    leave { (source.assistantAnchor.companionEntry ?: ask.companionEntry)?.choose?.invoke() }
                }),
                profile = profileSwitch?.takeIf { it.isEnabled }?.let { button ->
                    { leave { button.performClick() } }
                },
                menu = { leave { actions.menu(source) } }, submit = {},
            ))
        }
    }

    private var profileSwitch: ProfileSwitchButton? = null

    /** The host binds the current, native tab identity, not a page-supplied profile. */
    fun setProfileSwitch(host: ProfileSwitchHost?, currentTab: () -> String? = { null }) {
        profileSwitch?.detach()
        profileSwitch = host?.let { ProfileSwitchButton(context, it, currentTab) }
        // The next placement rebuilds the row, including the new independent 48 dp slot.
        layoutKey = null
    }

    private var askOverride: View? = null

    /**
     * B47: during a Drive or Watch session the host shows the session's pill in ✦'s place
     * (the pill comes from DriveChrome; the host connects the two). Null puts ✦ back.
     * Only the v12 row has the slot; the earlier look ignores the override.
     */
    fun setAskSlotOverride(view: View?) {
        if (privateMode || askOverride === view) return
        val shown = askOverride ?: ask
        askOverride = view
        if (!v12) return
        val row = shown.parent as? ViewGroup ?: return
        val index = row.indexOfChild(shown)
        row.removeView(shown)
        val next = view ?: ask
        next.detach()
        row.addView(next, index, if (view == null) ask.buttonParams() else overrideParams())
    }

    private fun overrideParams() = LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)).apply { gravity = Gravity.CENTER_VERTICAL }

    private fun controlFor(slot: V12Slot): View? = when (slot) {
        V12Slot.BACK -> back
        V12Slot.FORWARD -> forward
        V12Slot.RELOAD -> reload
        V12Slot.TABS -> tabs
        V12Slot.PROFILE -> profileSwitch
        V12Slot.ASK -> if (privateMode) ask else askOverride ?: ask
        V12Slot.MENU -> menu
        V12Slot.CLOSE -> close
        V12Slot.TITLE, V12Slot.SITE, V12Slot.OMNIBOX -> null
    }

    /** B42: switch the colours, the site control and the omnibox between the earlier look and v12. */
    fun setPrivateCompanionAvailable(available: Boolean) {
        if (!privateMode || privateCompanionAvailable == available) return
        privateCompanionAvailable = available
        placeAsk()
        state?.let(::render)
    }

    private fun placeAsk() {
        ask.visibility = askVisibility(v12, privateMode, privateCompanionAvailable, BrowserChromePreferences(context).oneWindow)
    }

    private fun applyLook() {
        val background = if (v12) palette.page else colors.surface
        top.setBackgroundColor(background)
        bottom.setBackgroundColor(background)
        wideRow.setBackgroundColor(if (v12) palette.page else Color.TRANSPARENT)
        wideRow.setPadding(0, 0, 0, 0)
        placeAsk()
        (pill.background as GradientDrawable).setColor(if (v12) palette.sunken else colors.pill)
        // B46C: the pill owns the fill; a focused inner ripple otherwise paints a rectangle.
        address.background = if (v12) null else ripple(colors.secondary)
        address.setTextColor(if (v12) palette.text else colors.ink)
        address.textSize = if (v12) V12Size.ADDRESS_SP else 16f
        address.typeface = if (v12) android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) else null
        progressPaint.color = if (v12) palette.accent else colors.accent
        title.textSize = if (v12Wide) V12Size.TITLE_WIDE_SP else V12Size.TITLE_SP
        site.background = ripple(if (v12) palette.muted else colors.secondary)
        pill.addView(site, 0, LinearLayout.LayoutParams(dp(48), dp(48)))
        listOf(site, siteStatus, close, reload, back, forward, bookmark, ask, tabs, menu).forEach { it.tag = null }
        state?.let { updateAddress(it.address, it.searchTerms) }
    }

    fun render(state: ToolbarState) {
        val previous = this.state
        this.state = state
        profileSwitch?.refresh()
        val addressValue = state.address
        if (previous == null || previous.address != addressValue || previous.searchTerms != state.searchTerms) {
            updateAddress(addressValue, state.searchTerms)
        }
        if (line) return renderLine(state)
        if (v12) {
            renderV12(state)
            return
        }
        val siteLabel = if (privateMode) R.string.browser_site_private else state.siteStatus
        val siteGlyph = when (siteLabel) {
            R.string.browser_site_private -> Glyph.PRIVATE
            R.string.browser_connection_secure -> Glyph.LOCK
            R.string.browser_connection_insecure -> Glyph.WARNING
            R.string.browser_site_file -> Glyph.FILE
            else -> Glyph.INFO
        }
        updateSite(siteGlyph, siteLabel, addressValue != null)
        back.update(Glyph.BACK, R.string.browser_back)
        back.isLongClickable = state.backHistory
        when (availableShortcut()) {
            ToolbarShortcut.FORWARD -> forward.update(Glyph.FORWARD, R.string.browser_forward, state.forward)
            ToolbarShortcut.NEW_TAB -> forward.update(Glyph.ADD, R.string.new_tab, state.capacity)
            ToolbarShortcut.SHARE -> forward.update(Glyph.SHARE, R.string.share_page, state.canShare)
            ToolbarShortcut.BOOKMARK -> forward.update(Glyph.STAR, R.string.history_save_bookmark, state.canBookmark)
            ToolbarShortcut.DRAW_TO_ASK -> forward.update(Glyph.PEN, R.string.b35_draw, state.address != null)
        }
        forward.isLongClickable = availableShortcut() == ToolbarShortcut.FORWARD && state.forward
        bookmark.update(Glyph.STAR, R.string.history_save_bookmark, state.canBookmark)
        ask.update(
            if (privateMode && !privateCompanionAvailable) Glyph.ADD else Glyph.ASK,
            if (privateMode && !privateCompanionAvailable) R.string.browser_new_private_tab else R.string.browser_ask,
            !privateMode || privateCompanionAvailable || state.capacity,
        )
        menu.update(Glyph.MENU, R.string.page_menu)
        if (state.popup) {
            tabs.update(Glyph.CLOSE, R.string.close_popup)
        } else {
            tabs.update(Glyph.TABS, R.string.tabs, count = state.tabCount)
            tabs.contentDescription = context.resources.getQuantityString(R.plurals.tab_count, state.tabCount, state.tabCount)
        }
        tabs.isSelected = state.trayOpen
        if (Build.VERSION.SDK_INT >= 30) {
            tabs.stateDescription = if (state.popup) null else context.getString(
                if (state.trayOpen) R.string.browser_expanded else R.string.browser_collapsed,
            )
        }
        reload.update(
            if (state.loading) Glyph.CLOSE else Glyph.RELOAD,
            if (state.loading) R.string.browser_stop_loading else R.string.reload_page,
            state.canReload || state.loading,
        )
        progress.visibility = if (state.loading) View.VISIBLE else View.INVISIBLE
        progress.invalidate()
    }

    /** B42: the v12 icons and labels; the same controls, actions and TalkBack names as the earlier look. */
    private fun renderV12(state: ToolbarState) {
        val siteLabel = if (privateMode) R.string.browser_site_private else state.siteStatus
        val host = state.address?.let(::browserDisplayAddress)?.first?.removePrefix("www.")
        title.text = v12FocusBarTitle(state.title, state.searchTerms, host, state.failed,
            context.getString(if (privateMode) R.string.b43_private_results_title else R.string.b43_search_results_title),
            context.getString(if (privateMode) R.string.b43_private_new_tab_title else R.string.b42_new_tab_title),
            context.getString(R.string.tab_loading))
        domain.text = host?.takeIf { state.searchTerms == null }.orEmpty()
        domain.visibility = if (domain.text.isEmpty()) View.GONE else View.VISIBLE
        titles.contentDescription = listOf(title.text, domain.text).filter { it.isNotEmpty() }.joinToString(", ")
        close.showV12(V12Icon.CLOSE, R.string.b42_close_browser)
        site.isEnabled = state.address != null
        site.contentDescription = context.getString(
            R.string.browser_site_info_status, context.getString(R.string.browser_site_info), context.getString(siteLabel),
        )
        site.tooltipText = site.contentDescription
        val statusKey = siteLabel to (state.address == null)
        if (site.tag != statusKey) {
            site.tag = statusKey
            val pixels = dp(V12Size.OMNIBOX_ICON)
            val icon = when {
                state.address == null -> V12IconDrawable(context, if (privateMode) V12Icon.EYE_OFF else V12Icon.SEARCH, palette.muted, pixels)
                siteLabel == R.string.browser_connection_secure -> V12IconDrawable(context, V12Icon.LOCK, palette.muted, pixels)
                siteLabel == R.string.browser_site_private -> V12IconDrawable(context, V12Icon.EYE_OFF, palette.muted, pixels)
                siteLabel == R.string.browser_connection_insecure -> ToolbarIcon(Glyph.WARNING, palette.muted, pixels, 0)
                siteLabel == R.string.browser_site_file -> ToolbarIcon(Glyph.FILE, palette.muted, pixels, 0)
                else -> ToolbarIcon(Glyph.INFO, palette.muted, pixels, 0)
            }
            site.text = ""
            site.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
            site.setPadding((dp(48) - pixels) / 2, 0, (dp(48) - pixels) / 2, 0)
        }
        val label = false // B46D: compact icon-only row; TalkBack labels remain.
        back.showV12(V12Icon.ARROW_LEFT, R.string.browser_back, nav = R.string.b42_nav_back.takeIf { label })
        back.isLongClickable = state.backHistory
        when (availableShortcut()) {
            ToolbarShortcut.FORWARD -> forward.showV12(V12Icon.ARROW_RIGHT, R.string.browser_forward, state.forward, nav = R.string.b42_nav_forward.takeIf { label })
            ToolbarShortcut.NEW_TAB -> forward.showV12(V12Icon.PLUS, R.string.new_tab, state.capacity, nav = R.string.b42_nav_new_tab.takeIf { label })
            ToolbarShortcut.SHARE -> forward.showV12(V12Icon.SHARE, R.string.share_page, state.canShare, nav = R.string.b42_nav_share.takeIf { label })
            ToolbarShortcut.BOOKMARK -> forward.showV12(V12Icon.BOOKMARK, R.string.history_save_bookmark, state.canBookmark, nav = R.string.b42_nav_bookmark.takeIf { label })
            ToolbarShortcut.DRAW_TO_ASK -> forward.showV12(V12Icon.EDIT, R.string.b35_draw, state.address != null, nav = R.string.b42_nav_draw.takeIf { label })
        }
        forward.isLongClickable = availableShortcut() == ToolbarShortcut.FORWARD && state.forward
        ask.showV12(
            if (privateMode && !privateCompanionAvailable) V12Icon.PLUS else V12Icon.ASK,
            if (privateMode && !privateCompanionAvailable) R.string.browser_new_private_tab else R.string.browser_ask,
            !privateMode || privateCompanionAvailable || state.capacity,
            nav = (if (privateMode && !privateCompanionAvailable) R.string.b42_nav_new_tab else R.string.b42_nav_ask).takeIf { label },
        )
        menu.showV12(V12Icon.MENU_V, R.string.page_menu, nav = R.string.b42_nav_menu.takeIf { label })
        if (state.popup) {
            tabs.showV12(V12Icon.CLOSE, R.string.close_popup, nav = R.string.b42_nav_close.takeIf { label })
        } else {
            tabs.showV12(V12Icon.TABS, R.string.tabs, count = state.tabCount, nav = R.string.b42_nav_tabs.takeIf { label })
            tabs.contentDescription = context.resources.getQuantityString(R.plurals.tab_count, state.tabCount, state.tabCount)
        }
        tabs.isSelected = state.trayOpen
        if (Build.VERSION.SDK_INT >= 30) {
            tabs.stateDescription = if (state.popup) null else context.getString(
                if (state.trayOpen) R.string.browser_expanded else R.string.browser_collapsed,
            )
        }
        reload.showV12(
            if (state.loading) V12Icon.CLOSE else V12Icon.RELOAD,
            if (state.loading) R.string.browser_stop_loading else R.string.reload_page,
            state.canReload || state.loading,
            pixels = if (v12Wide) V12Size.ICON else V12Size.OMNIBOX_ICON,
        )
        progress.visibility = if (state.loading) View.VISIBLE else View.INVISIBLE
        progress.invalidate()
    }

    private fun ImageButton.showV12(icon: V12Icon, label: Int, enabled: Boolean = true, count: Int = 0, nav: Int? = null, pixels: Int = V12Size.ICON) {
        val navLabel = nav?.let(context::getString)
        val appearance = listOf(icon, count, enabled, navLabel, pixels)
        if (tag != appearance) {
            tag = appearance
            setImageDrawable(V12IconDrawable(context, icon, if (enabled) palette.text else palette.tertiary, dp(pixels), count, navLabel,
                labelColor = if (enabled) palette.muted else palette.tertiary))
            alpha = 1f
        }
        isEnabled = enabled
        contentDescription = context.getString(label)
        tooltipText = contentDescription
    }

    private fun availableShortcut(): ToolbarShortcut =
        if (shortcut == ToolbarShortcut.DRAW_TO_ASK && (privateMode || ask.companionEntry == null))
            ToolbarShortcut.FORWARD else shortcut

    private fun updateAddress(value: String?, searchTerms: String?) {
        val display = if (v12) value?.let(::browserDisplayAddress)?.let { it.first.removePrefix("www.") to "" }
            else searchTerms?.let { it to "" } ?: value?.let(::browserDisplayAddress)
        if (v12) address.setTextColor(if (display == null) palette.muted else palette.text)
        val fullText = display?.let { (host, path) ->
            SpannableString(host + path).apply {
                if (path.isNotEmpty()) setSpan(
                    ForegroundColorSpan(colors.secondary), host.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        } ?: context.getString(if (v12) R.string.b42_search_or_address else R.string.browser_search_or_address)
        address.text = fullText
        address.contentDescription = if (display == null) context.getString(R.string.browser_edit_address)
            else context.getString(R.string.browser_edit_current_address, fullText)
    }

    private fun updateSite(glyph: Glyph, label: Int, enabled: Boolean) {
        if (site.tag != glyph) {
            site.tag = glyph
            site.text = ""
            site.setPadding(site.dp(12), 0, site.dp(12), 0)
            site.setCompoundDrawablesRelativeWithIntrinsicBounds(
                ToolbarIcon(glyph, colors.ink, site.dp(24), 0), null, null, null,
            )
        }
        site.isEnabled = enabled
        site.contentDescription = context.getString(
            R.string.browser_site_info_status, context.getString(R.string.browser_site_info), context.getString(label),
        )
    }

    private fun placeClearChip() {
        val chip = clearChip ?: return
        val rail = marksRail ?: return
        val overlay = pageChrome?.takeIf { collapsed }
        if (chip.parent === (overlay ?: rail)) return
        chip.detach()
        if (overlay == null) {
            rail.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        } else {
            // Share B29's protected 48 dp reveal strip without restoring rows or resizing Gecko.
            // Keep Clear at the same elevation as the reveal and slow-load buttons for hit testing.
            val slowLoad = overlay.findViewById<View>(R.id.browser_slow_load)
            overlay.addView(chip, overlay.indexOfChild(slowLoad),
                FrameLayout.LayoutParams(WRAP_CONTENT, chip.dp(48), Gravity.BOTTOM or Gravity.END))
        }
    }

    fun updateCollapse(hide: Boolean, animate: Boolean) {
        collapsed = hide
        if (line) {
            top.visibility = if (lineTablet != null && topAvailable) View.VISIBLE else View.GONE
            val talkBack = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                ?.isTouchExplorationEnabled == true
            val hidden = covered || (hide && !talkBack)
            val motion = LineMotion.motions.getValue(if (hidden) "bar.hide" else "bar.show")
            bottom.animate().cancel()
            if (!animate || !ValueAnimator.areAnimatorsEnabled() || bottom.height == 0 || covered) {
                bottom.visibility = if (hidden) View.GONE else View.VISIBLE
                bottom.translationY = 0f
            } else {
                if (bottom.visibility != View.VISIBLE) bottom.translationY = bottom.height.toFloat()
                bottom.visibility = View.VISIBLE
                bottom.animate().translationY(if (hidden) bottom.height.toFloat() else 0f)
                    .setDuration(motion.ms.toLong()).withEndAction { if (hidden) bottom.visibility = View.GONE }.start()
            }
            return
        }
        placeClearChip()
        if (v12) {
            updateV12Collapse(hide, animate)
            return
        }
        val reduceMotion = !ValueAnimator.areAnimatorsEnabled()
        listOf(top, bottom).forEach { row ->
            row.animate().cancel()
            if (row.childCount == 0) {
                row.visibility = View.GONE
                return@forEach
            }
            val displacement = if (row === top) -row.height.toFloat() else row.height.toFloat()
            if (!animate || row.height == 0) {
                row.alpha = if (hide) 0f else 1f
                row.translationY = 0f
                row.visibility = if (hide) View.GONE else View.VISIBLE
                return@forEach
            }
            if (!hide && row.visibility != View.VISIBLE) {
                row.alpha = if (reduceMotion) 0f else 1f
                row.translationY = if (reduceMotion) 0f else displacement
                row.visibility = View.VISIBLE
            }
            row.animate()
                .translationY(if (hide && !reduceMotion) displacement else 0f)
                .alpha(if (hide && reduceMotion) 0f else 1f)
                .setDuration(170)
                .withEndAction { if (collapsed) row.visibility = View.GONE }
                .start()
        }
    }

    /**
     * R19: the one row and the weighted page are siblings in a vertical LinearLayout.
     * Animate the actual occupied height, not just the pixels, so the page claims the
     * space on every frame. At the top the children slide upwards; at the bottom the
     * shrinking row is pushed down by the growing page.
     */
    private fun updateV12Collapse(hide: Boolean, animate: Boolean) {
        val row = if (layoutKey?.first == AddressBarPosition.TOP) top else bottom
        val other = if (row === top) bottom else top
        other.visibility = View.GONE
        val running = v12CollapseAnimator
        val start = if (running != null) running.animatedValue as Int
            else if (row.visibility == View.VISIBLE) row.height else 0
        running?.cancel()
        v12CollapseAnimator = null
        row.animate().cancel()
        row.alpha = 1f
        row.translationY = 0f
        val fullHeight = dp(V12Size.BROWSER_ROW) + progress.dp(2)
        val end = if (hide) 0 else fullHeight

        fun height(visible: Int) {
            row.layoutParams?.let { params ->
                params.height = visible
                row.layoutParams = params
            }
            val offset = if (row === top) (visible - fullHeight).toFloat() else 0f
            for (index in 0 until row.childCount) row.getChildAt(index).translationY = offset
        }
        fun finish(restoreVisibility: Boolean = true) {
            // A fullscreen or PiP transition may have hidden the host during a reveal.
            // Only a synchronous placement/reveal is allowed to force it visible again.
            if (hide || restoreVisibility) row.visibility = if (hide) View.GONE else View.VISIBLE
            row.layoutParams?.let { params ->
                params.height = WRAP_CONTENT
                row.layoutParams = params
            }
            for (index in 0 until row.childCount) row.getChildAt(index).translationY = 0f
        }

        if (!animate || !ValueAnimator.areAnimatorsEnabled() || start == end || row.layoutParams == null) {
            finish()
            return
        }
        row.visibility = View.VISIBLE
        height(start)
        val animator = ValueAnimator.ofInt(start, end).apply { duration = 170L }
        v12CollapseAnimator = animator
        animator.addUpdateListener { animation ->
            if (v12CollapseAnimator === animation) {
                height(animation.animatedValue as Int)
                if (animation.animatedFraction >= 1f) {
                    v12CollapseAnimator = null
                    finish(restoreVisibility = false)
                }
            }
        }
        animator.start()
    }

    private fun resetV12Collapse() {
        v12CollapseAnimator?.cancel()
        v12CollapseAnimator = null
        for (row in listOf(top, bottom)) {
            row.animate().cancel()
            row.alpha = 1f
            row.translationY = 0f
            row.layoutParams?.let { params ->
                params.height = WRAP_CONTENT
                row.layoutParams = params
            }
            for (index in 0 until row.childCount) row.getChildAt(index).translationY = 0f
        }
    }

    private fun iconButton(id: Int, click: (View) -> Unit) = ImageButton(context).apply {
        this.id = id
        background = ripple(colors.secondary)
        setPadding(0, 0, 0, 0)
        scaleType = android.widget.ImageView.ScaleType.CENTER
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        isFocusable = true
        setOnClickListener { click(it) }
    }

    private fun ImageButton.update(glyph: Glyph, label: Int, enabled: Boolean = true, count: Int = 0) {
        val appearance = Triple(glyph, count, enabled)
        if (tag != appearance) {
            tag = appearance
            setImageDrawable(ToolbarIcon(glyph, colors.ink, dp(24), count))
            alpha = if (enabled) 1f else 0.38f
        }
        isEnabled = enabled
        contentDescription = context.getString(label)
        tooltipText = contentDescription
    }

    private fun ripple(color: Int) = RippleDrawable(
        ColorStateList.valueOf((color and 0x00FFFFFF) or 0x20000000), null,
        GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 24f },
    )

    private fun View.buttonParams() = LinearLayout.LayoutParams(dp(48), dp(48))
    private fun progressParams() = LinearLayout.LayoutParams(MATCH_PARENT, progress.dp(2))
}

private fun View.detach() {
    (parent as? ViewGroup)?.removeView(this)
}

private class ToolbarGestureRow(
    context: Context,
    private val sideways: ((Int) -> Unit)? = null,
    private val upwards: (() -> Unit)? = null,
    private val phoneActions: Boolean = false,
    private val beforeMeasure: ((Int) -> Unit)? = null,
) : LinearLayout(context) {
    private var downX = 0f
    private var downY = 0f
    private val distance = dp(36)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        beforeMeasure?.invoke(MeasureSpec.getSize(widthMeasureSpec))
        if (phoneActions && childCount > 0) {
            val cell = (MeasureSpec.getSize(widthMeasureSpec) / childCount).coerceIn(dp(48), dp(64))
            for (index in 0 until childCount) getChildAt(index).layoutParams.width = cell
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.x
            downY = event.y
        }
        return event.actionMasked == MotionEvent.ACTION_MOVE && direction(event) != 0
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            when (val direction = direction(event)) {
                0 -> performClick()
                UP -> upwards?.invoke()
                else -> sideways?.invoke(direction)
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun direction(event: MotionEvent): Int {
        val x = event.x - downX
        val y = event.y - downY
        return when {
            sideways != null && abs(x) >= distance && abs(x) > abs(y) * 1.25f -> if (x < 0) 1 else -1
            upwards != null && y <= -distance && abs(y) > abs(x) * 1.25f -> UP
            else -> 0
        }
    }

    private companion object {
        const val UP = 2
    }
}

private enum class Glyph { BACK, FORWARD, CLOSE, RELOAD, MENU, ADD, ASK, STAR, SHARE, TABS, LOCK, PRIVATE, FILE, INFO, WARNING, PEN }

/** One native icon set keeps the touch targets and their labels independent of font scale. */
private class ToolbarIcon(
    private val glyph: Glyph,
    color: Int,
    private val pixels: Int,
    private val count: Int,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = 1.65f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun getIntrinsicWidth(): Int = pixels
    override fun getIntrinsicHeight(): Int = pixels
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Required by Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        paint.style = Paint.Style.STROKE
        when (glyph) {
            Glyph.BACK, Glyph.FORWARD -> {
                if (glyph == Glyph.FORWARD) {
                    canvas.translate(24f, 0f)
                    canvas.scale(-1f, 1f)
                }
                canvas.lines(11f, 6f, 5f, 12f, 11f, 18f)
                canvas.lines(5f, 12f, 20f, 12f)
            }
            Glyph.CLOSE -> {
                canvas.lines(6f, 6f, 18f, 18f)
                canvas.lines(18f, 6f, 6f, 18f)
            }
            Glyph.RELOAD -> {
                canvas.drawArc(5f, 5f, 19f, 19f, 35f, 285f, false, paint)
                canvas.lines(19f, 5f, 19f, 10f, 14f, 10f)
            }
            Glyph.MENU -> {
                paint.style = Paint.Style.FILL
                for (x in listOf(5f, 12f, 19f)) canvas.drawCircle(x, 12f, 1.45f, paint)
            }
            Glyph.ADD -> {
                canvas.lines(5f, 12f, 19f, 12f)
                canvas.lines(12f, 5f, 12f, 19f)
            }
            Glyph.ASK -> canvas.lines(12f, 3f, 14.5f, 9.5f, 21f, 12f, 14.5f, 14.5f, 12f, 21f, 9.5f, 14.5f, 3f, 12f, 9.5f, 9.5f, 12f, 3f)
            Glyph.PEN -> canvas.lines(4f, 20f, 5f, 15f, 16f, 4f, 20f, 8f, 9f, 19f, 4f, 20f)
            Glyph.STAR -> canvas.lines(12f, 3f, 14.7f, 9f, 21f, 9.6f, 16.3f, 14f, 17.7f, 20.5f, 12f, 17.2f, 6.3f, 20.5f, 7.7f, 14f, 3f, 9.6f, 9.3f, 9f, 12f, 3f)
            Glyph.SHARE -> {
                canvas.lines(8f, 11f, 16f, 6f)
                canvas.lines(8f, 13f, 16f, 18f)
                canvas.drawCircle(6f, 12f, 2.4f, paint)
                canvas.drawCircle(18f, 5f, 2.4f, paint)
                canvas.drawCircle(18f, 19f, 2.4f, paint)
            }
            Glyph.TABS -> {
                canvas.drawRoundRect(4f, 4f, 20f, 20f, 3f, 3f, paint)
                paint.style = Paint.Style.FILL
                paint.textSize = if (count < 10) 12f else 9f
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(count.toString(), 12f, 12f - (paint.ascent() + paint.descent()) / 2f, paint)
            }
            Glyph.LOCK -> {
                canvas.drawRoundRect(5.5f, 10f, 18.5f, 20f, 2f, 2f, paint)
                canvas.drawArc(8f, 4f, 16f, 12f, 180f, 180f, false, paint)
                canvas.lines(8f, 8f, 8f, 10f)
                canvas.lines(16f, 8f, 16f, 10f)
            }
            Glyph.PRIVATE -> {
                canvas.lines(4f, 11f, 20f, 11f)
                canvas.lines(7f, 10f, 9f, 5f, 12f, 6f, 15f, 5f, 17f, 10f)
                canvas.drawCircle(8f, 16f, 2.6f, paint)
                canvas.drawCircle(16f, 16f, 2.6f, paint)
                canvas.lines(11f, 16f, 13f, 16f)
            }
            Glyph.FILE -> canvas.lines(6f, 3f, 14f, 3f, 18f, 7f, 18f, 21f, 6f, 21f, 6f, 3f)
            Glyph.INFO, Glyph.WARNING -> {
                if (glyph == Glyph.INFO) canvas.drawCircle(12f, 12f, 8f, paint)
                else canvas.lines(12f, 3f, 21f, 20f, 3f, 20f, 12f, 3f)
                canvas.lines(12f, 12f, 12f, 15f)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(12f, 8.9f, 0.9f, paint)
            }
        }
        canvas.restore()
    }

    private fun Canvas.lines(vararg points: Float) {
        val path = android.graphics.Path().apply {
            moveTo(points[0], points[1])
            for (index in 2 until points.size step 2) lineTo(points[index], points[index + 1])
        }
        drawPath(path, paint)
    }
}
