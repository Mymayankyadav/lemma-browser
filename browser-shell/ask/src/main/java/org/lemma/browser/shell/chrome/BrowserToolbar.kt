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
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ask.companionEntry
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.marks.MarksRail
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.ToolbarShortcut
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

internal data class ToolbarState(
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
)

internal class BrowserToolbar(
    private val context: Context,
    private val privateMode: Boolean,
    private val actions: Actions,
) {
    data class Actions(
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
    private var pageChrome: FrameLayout? = null
    private var clearChip: Button? = null
    private var shortcut = ToolbarShortcut.FORWARD
    private var layoutKey: Pair<AddressBarPosition, Boolean>? = null
    private var state: ToolbarState? = null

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
    private val ask = iconButton(R.id.browser_ask) { button ->
        val entry = button.companionEntry?.takeIf { !privateMode && it.canSend }
        if (entry == null) actions.ask() else entry.open("")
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
    private val wideRow = ToolbarGestureRow(context, upwards = actions.openTray).apply {
        gravity = Gravity.CENTER_VERTICAL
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

    fun place(position: AddressBarPosition, shortcut: ToolbarShortcut, wide: Boolean, tabStrip: View) {
        val layout = position to wide
        this.shortcut = shortcut
        if (layout != layoutKey) {
            layoutKey = layout
            listOf(tabStrip, progress, pill, reload, back, forward, bookmark, ask, tabs, menu).forEach(View::detach)
            top.removeAllViews()
            bottom.removeAllViews()
            actionRow.removeAllViews()
            wideRow.removeAllViews()
            if (wide) {
                top.addView(tabStrip, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                listOf(back, forward, reload).forEach { wideRow.addView(it, it.buttonParams()) }
                wideRow.addView(pill, LinearLayout.LayoutParams(0, pill.dp(48), 1f))
                listOf(bookmark, ask, tabs, menu).forEach { wideRow.addView(it, it.buttonParams()) }
                top.addView(wideRow, LinearLayout.LayoutParams(MATCH_PARENT, wideRow.dp(56)))
                top.addView(progress, progressParams())
            } else {
                pill.addView(reload, reload.buttonParams())
                listOf(back, forward, tabs, ask, menu).forEach {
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

    fun render(state: ToolbarState) {
        val previous = this.state
        this.state = state
        val addressValue = state.address
        if (previous == null || previous.address != addressValue || previous.searchTerms != state.searchTerms) {
            updateAddress(addressValue, state.searchTerms)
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
            if (privateMode) Glyph.ADD else Glyph.ASK,
            if (privateMode) R.string.browser_new_private_tab else R.string.browser_ask,
            !privateMode || state.capacity,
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

    private fun availableShortcut(): ToolbarShortcut =
        if (shortcut == ToolbarShortcut.DRAW_TO_ASK && (privateMode || ask.companionEntry == null))
            ToolbarShortcut.FORWARD else shortcut

    private fun updateAddress(value: String?, searchTerms: String?) {
        val display = searchTerms?.let { it to "" } ?: value?.let(::browserDisplayAddress)
        val fullText = display?.let { (host, path) ->
            SpannableString(host + path).apply {
                if (path.isNotEmpty()) setSpan(
                    ForegroundColorSpan(colors.secondary), host.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        } ?: context.getString(R.string.browser_search_or_address)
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
        placeClearChip()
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
) : LinearLayout(context) {
    private var downX = 0f
    private var downY = 0f
    private val distance = dp(36)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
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
