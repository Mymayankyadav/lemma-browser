// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.TypedValue
import org.lemma.browser.shell.R

/**
 * B42 · the v12 browser chrome (lemma-control assets-v12, `v12/docs/v12-spec.md` sections 1, 4, 6 and 8). It is drawn
 * only when the host turns on [org.lemma.browser.shell.omnibox.BrowserChromePreferences.v12Look]; with it off the
 * toolbar keeps its earlier look.
 */
internal data class V12Palette(
    val page: Int,
    val surface: Int,
    val sunken: Int,
    val border: Int,
    val hairline: Int,
    val text: Int,
    val muted: Int,
    val tertiary: Int,
    val accent: Int,
    val accentSoft: Int,
    val accentInk: Int,
    val onAccent: Int,
    /** B43: the status tokens of assets-v12 v12.css (errors, a secure connection, Claude rows, warnings). */
    val danger: Int = 0,
    val success: Int = 0,
    val info: Int = 0,
    val warning: Int = 0,
)

internal object V12Tokens {
    /** Spec section 1, day column. */
    val day = V12Palette(
        page = 0xFFFAF9F5.toInt(), surface = 0xFFFFFFFF.toInt(), sunken = 0xFFF0EEE6.toInt(),
        border = 0xFFD4D1C9.toInt(), hairline = 0xFFE3E0D7.toInt(), text = 0xFF141413.toInt(),
        muted = 0xFF5E5D59.toInt(), tertiary = 0xFF6C6B66.toInt(), accent = 0xFFA8476D.toInt(),
        accentSoft = 0xFFF3E4E8.toInt(), accentInk = 0xFF7E3150.toInt(), onAccent = 0xFFFFFFFF.toInt(),
        danger = 0xFFB83A2E.toInt(), success = 0xFF3C744A.toInt(), info = 0xFF2F6DB5.toInt(), warning = 0xFF935F04.toInt(),
    )

    /** Spec section 1, night column. */
    val night = V12Palette(
        page = 0xFF262624.toInt(), surface = 0xFF30302E.toInt(), sunken = 0xFF1F1E1D.toInt(),
        border = 0xFF50504D.toInt(), hairline = 0xFF3D3D3A.toInt(), text = 0xFFFAF9F5.toInt(),
        muted = 0xFFC2C0B6.toInt(), tertiary = 0xFF9C9A92.toInt(), accent = 0xFFD885A2.toInt(),
        accentSoft = 0xFF443138.toInt(), accentInk = 0xFFF2B8CB.toInt(), onAccent = 0xFF141413.toInt(),
        danger = 0xFFF28570.toInt(), success = 0xFF8BAF78.toInt(), info = 0xFF96BDE6.toInt(), warning = 0xFFE0A84F.toInt(),
    )

    /**
     * B43 VP03: the private browser's lavender ground (frames native-private-home, -results and -article), read from the
     * assets-v12 frames: page, card, line and the violet accent; the text and status inks stay the day and night ones.
     */
    val privateDay = day.copy(
        page = 0xFFEDE9F4.toInt(), surface = 0xFFFBFAFA.toInt(), sunken = 0xFFE4DEEE.toInt(), border = 0xFFD9D1E4.toInt(),
        hairline = 0xFFD9D1E4.toInt(), muted = 0xFF544D65.toInt(), accent = 0xFF6E4592.toInt(),
        accentSoft = 0xFFE4DBF0.toInt(), accentInk = 0xFF5A3779.toInt(),
    )

    val privateNight = night.copy(
        page = 0xFF181521.toInt(), surface = 0xFF251F31.toInt(), sunken = 0xFF413051.toInt(), border = 0xFF40364D.toInt(),
        hairline = 0xFF40364D.toInt(), muted = 0xFFD1C5DD.toInt(), accent = 0xFFD4ABEE.toInt(),
        accentSoft = 0xFF413051.toInt(), accentInk = 0xFFE6CCF7.toInt(),
    )

    fun palette(context: Context): V12Palette =
        if (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) night
        else day

    fun privatePalette(context: Context): V12Palette = if (palette(context) === night) privateNight else privateDay
}

/** Spec section 4: the one icon set of the chrome, drawn at 22 (18 in the omnibox). */
internal enum class V12Icon(val resource: Int) {
    TODAY(R.drawable.v12_icon_today), STUDY(R.drawable.v12_icon_study), CALENDAR(R.drawable.v12_icon_calendar),
    LIFE(R.drawable.v12_icon_life), PROGRESS(R.drawable.v12_icon_progress), SEARCH(R.drawable.v12_icon_search),
    INBOX(R.drawable.v12_icon_inbox), MORE(R.drawable.v12_icon_more), BACK(R.drawable.v12_icon_back),
    CLOSE(R.drawable.v12_icon_close), PLUS(R.drawable.v12_icon_plus), TIMER(R.drawable.v12_icon_timer),
    FILTER(R.drawable.v12_icon_filter), EDIT(R.drawable.v12_icon_edit), CHECK(R.drawable.v12_icon_check),
    SHARE(R.drawable.v12_icon_share), HINT(R.drawable.v12_icon_hint), EYE_OFF(R.drawable.v12_icon_eye_off),
    SETTINGS(R.drawable.v12_icon_settings), SITE(R.drawable.v12_icon_site), TABS(R.drawable.v12_icon_tabs),
    ARROW_LEFT(R.drawable.v12_icon_arrow_left), ARROW_RIGHT(R.drawable.v12_icon_arrow_right), ASK(R.drawable.v12_icon_ask),
    MENU_V(R.drawable.v12_icon_menu_v), BOOKMARK(R.drawable.v12_icon_bookmark), RELOAD(R.drawable.v12_icon_reload),
    HELP(R.drawable.v12_icon_help), TRASH(R.drawable.v12_icon_trash), DOWNLOAD(R.drawable.v12_icon_download),
    LOCK(R.drawable.v12_icon_lock), UNDO(R.drawable.v12_icon_undo), LIST(R.drawable.v12_icon_list),
    MAP(R.drawable.v12_icon_map), CHEVRON_DOWN(R.drawable.v12_icon_chevron_down),
    CHEVRON_LEFT(R.drawable.v12_icon_chevron_left), CHEVRON_RIGHT(R.drawable.v12_icon_chevron_right),
    // B43: the few content icons the browser's sheets draw in the frames (rows and chips, never a bar).
    HISTORY(R.drawable.v12_icon_history), COPY(R.drawable.v12_icon_copy), MIC(R.drawable.v12_icon_mic),
    CAMERA(R.drawable.v12_icon_camera), LINK(R.drawable.v12_icon_link), IMAGE(R.drawable.v12_icon_image),
    GLOBE(R.drawable.v12_icon_globe), PRIVATE(R.drawable.v12_icon_private), MINI(R.drawable.v12_icon_mini),
    STAR(R.drawable.v12_icon_star), READING(R.drawable.v12_icon_reading), LAYERS(R.drawable.v12_icon_layers),
    TRANSLATE(R.drawable.v12_icon_translate), LISTEN(R.drawable.v12_icon_listen), READER(R.drawable.v12_icon_reader),
    ZOOM(R.drawable.v12_icon_zoom), DESKTOP(R.drawable.v12_icon_desktop), EXTERNAL(R.drawable.v12_icon_external),
    GROUP(R.drawable.v12_icon_group), PREVIEW(R.drawable.v12_icon_preview), SCAN(R.drawable.v12_icon_scan),
    // B43 VP03: the page tools' controls (the reader's player and text size, translation, a phone) and the private note.
    PLAY(R.drawable.v12_icon_play), PAUSE(R.drawable.v12_icon_pause), MINUS(R.drawable.v12_icon_minus),
    SMARTPHONE(R.drawable.v12_icon_smartphone), ROTATE_CCW(R.drawable.v12_icon_rotate_ccw),
    ROTATE_CW(R.drawable.v12_icon_rotate_cw), SHIELD(R.drawable.v12_icon_shield),
}

/** B46D: one row at the selected edge, for both phone and tablet. */
internal enum class V12Slot { CLOSE, TITLE, SITE, BACK, FORWARD, RELOAD, OMNIBOX, TABS, ASK, MENU }

internal data class V12ChromeLayout(
    val focusBar: List<V12Slot>,
    val browserRow: List<V12Slot>,
    val omniboxAtTop: Boolean,
    val band: List<V12Slot>,
) {
    companion object {
        @Suppress("UNUSED_PARAMETER")
        fun of(wide: Boolean, addressAtTop: Boolean): V12ChromeLayout = V12ChromeLayout(
            focusBar = emptyList(),
            browserRow = listOf(V12Slot.CLOSE, V12Slot.OMNIBOX, V12Slot.ASK, V12Slot.TABS, V12Slot.MENU),
            omniboxAtTop = addressAtTop,
            band = emptyList(),
        )
    }
}

/** B46D: presentation only. The host owns the real Drive/Watch lifecycle and actions. */
internal class V12AiChromeSession(
    val deadlineElapsedRealtimeMillis: Long,
    val takeOver: () -> Unit,
    val stop: () -> Unit,
)

internal fun v12AiChromeMinutes(v12: Boolean, privateMode: Boolean, deadline: Long?, now: Long): Int? {
    if (!v12 || privateMode || deadline == null || deadline <= now) return null
    return (1 + (deadline - now - 1) / 60_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** The visible pink capsule is inset within the larger, accessible button. */
internal class V12SessionPillDrawable(
    context: Context, private val palette: V12Palette, private val label: String,
) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accentSoft }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.accentInk
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, context.resources.displayMetrics)
    }
    private val preferredTextSize = ink.textSize

    override fun getIntrinsicWidth() = (64 * density).toInt()
    override fun getIntrinsicHeight() = (32 * density).toInt()
    override fun draw(canvas: Canvas) {
        val radius = bounds.height() / 2f
        canvas.drawRoundRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(),
            bounds.bottom.toFloat(), radius, radius, background)
        ink.textSize = preferredTextSize
        val available = (bounds.width() - 8 * density).coerceAtLeast(1f)
        if (ink.measureText(label) > available) ink.textSize *= available / ink.measureText(label)
        val metrics = ink.fontMetrics
        canvas.drawText(label, bounds.exactCenterX(), bounds.exactCenterY() - (metrics.ascent + metrics.descent) / 2, ink)
    }
    override fun setAlpha(alpha: Int) { background.alpha = alpha; ink.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { background.colorFilter = colorFilter; ink.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Spec sizes, in dp. */
internal object V12Size {
    const val FOCUS_BAR_PHONE = 56
    const val FOCUS_BAR_WIDE = 64
    const val BROWSER_ROW = 52
    const val OMNIBOX_PHONE = 48
    const val OMNIBOX_WIDE = 40
    const val BAND = 64
    const val BAND_INSET = 12
    const val BAND_RADIUS = 24
    const val OMNIBOX_GAP = 8
    const val ICON = 22
    const val OMNIBOX_ICON = 18
    const val LABEL_SP = 12f
    const val TITLE_SP = 15f
    const val TITLE_WIDE_SP = 17f
    const val DOMAIN_SP = 12f
    const val ADDRESS_SP = 15f
}

/**
 * A v12 icon in a fixed box, with an optional count (the Tabs item) and an optional label under it (the navigation
 * band's item style: the icon in a 48 x 28 pill, the label 12/500 under it).
 */
internal class V12IconDrawable(
    context: Context,
    icon: V12Icon,
    private val color: Int,
    private val iconPixels: Int,
    private val count: Int = 0,
    private val label: String? = null,
    private val labelColor: Int = color,
) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val scaled = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, context.resources.displayMetrics)
    private val glyph: Drawable = checkNotNull(context.getDrawable(icon.resource)).mutate().apply { setTint(color) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = this@V12IconDrawable.color
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = labelColor
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = V12Size.LABEL_SP * scaled
    }
    private val labelHeight = if (label == null) 0 else (labelPaint.fontMetrics.let { it.descent - it.ascent } + 2 * density).toInt()

    override fun getIntrinsicWidth(): Int = if (label == null) iconPixels else maxOf(iconPixels, labelPaint.measureText(label).toInt())
    override fun getIntrinsicHeight(): Int = iconPixels + labelHeight

    override fun draw(canvas: Canvas) {
        val box = bounds
        val left = box.centerX() - iconPixels / 2
        val top = box.centerY() - (iconPixels + labelHeight) / 2
        glyph.setBounds(left, top, left + iconPixels, top + iconPixels)
        glyph.draw(canvas)
        if (count > 0) {
            // As the earlier Tabs glyph: the count inside the square, smaller from two digits on.
            val text = count.toString()
            textPaint.textSize = (if (count < 10) 11f else 8.5f) * iconPixels / 22f * scaled / density
            val metrics = textPaint.fontMetrics
            canvas.drawText(text, box.centerX().toFloat(), top + iconPixels / 2f - (metrics.ascent + metrics.descent) / 2f, textPaint)
        }
        if (label != null) {
            val metrics = labelPaint.fontMetrics
            canvas.drawText(label, box.centerX().toFloat(), top + iconPixels + 2 * density - metrics.ascent, labelPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        glyph.alpha = alpha
        textPaint.alpha = alpha
        labelPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        glyph.colorFilter = colorFilter
        textPaint.colorFilter = colorFilter
        labelPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
