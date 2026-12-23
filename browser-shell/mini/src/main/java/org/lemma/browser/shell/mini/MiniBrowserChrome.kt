// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import org.lemma.browser.shell.GeckoPageFrame
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import kotlin.math.roundToInt
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs

internal fun Context.miniPx(dp: Float): Int = (dp * resources.displayMetrics.density).roundToInt()
internal fun Context.miniPx(dp: Int): Int = miniPx(dp.toFloat())

internal class MiniColors(context: Context) {
    val line = BrowserChromePreferences(context).lineLook
    private val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    val palette = V12Tokens.palette(context).takeIf { BrowserChromePreferences(context).v12Look }
    val surface = if (line) LineFill.ground.of(context) else palette?.surface ?: color("#FFFFFF", "#3B3B39")
    val sunk = palette?.sunken ?: color("#ECE9E2", "#2E2E2C")
    val border = if (line) LineEdge.outline.of(context) else palette?.border ?: color("#D4D1C9", "#50504D")
    val ink = if (line) LineWords.words.of(context) else palette?.text ?: color("#181716", "#F9F9F5")
    val secondary = if (line) LineWords.quiet.of(context) else palette?.muted ?: color("#5E5D59", "#CAC9C1")
    val chrome = if (line) LineFill.raised.of(context) else surface
    val chromeInk = if (line) LineWords.white.of(context) else ink
    val progress = palette?.accent ?: color("#A8476D", "#E993B2")
    val ai = palette?.info ?: color("#2F6DB5", "#8DB8EA")
    val onAi = color("#FFFFFF", "#10233A")
    val danger = palette?.danger ?: color("#B83A2E", "#F28570")

    fun ripple(context: Context, fill: Int = Color.TRANSPARENT, radius: Int = 8): Drawable =
        RippleDrawable(
            ColorStateList.valueOf(0x26000000 or (ink and 0x00ffffff)),
            context.miniBackground(fill, radius),
            context.miniBackground(Color.WHITE, radius),
        )

    private fun color(light: String, dark: String) = Color.parseColor(if (night) dark else light)
}

internal fun Context.miniBackground(color: Int, radius: Int, border: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = miniPx(radius).toFloat()
        border?.let { setStroke(miniPx(1), it) }
    }

internal fun miniButton(
    context: Context,
    colors: MiniColors,
    symbol: MiniSymbol,
    label: Int,
    color: Int = colors.ink,
    onClick: () -> Unit,
): ImageButton = ImageButton(context).apply {
    background = colors.ripple(context)
    val icon = when (symbol) {
        MiniSymbol.BACK -> V12Icon.BACK
        MiniSymbol.RELOAD -> V12Icon.RELOAD
        MiniSymbol.CLOSE -> V12Icon.CLOSE
        MiniSymbol.ASK -> V12Icon.ASK
        MiniSymbol.GLOBE -> V12Icon.GLOBE
        else -> null
    }
    val lineIcon = when (symbol) {
        MiniSymbol.BACK -> Signs.drawable.line_icon_back
        MiniSymbol.RELOAD -> Signs.drawable.line_icon_reload
        MiniSymbol.EXPAND -> Signs.drawable.line_icon_expand
        MiniSymbol.CLOSE -> Signs.drawable.line_icon_close
        MiniSymbol.ASK -> Signs.drawable.line_mark
        MiniSymbol.MENU -> Signs.drawable.line_icon_more
        MiniSymbol.GLOBE -> Signs.drawable.line_icon_globe
        MiniSymbol.UP -> Signs.drawable.line_icon_up
        MiniSymbol.DOWN -> Signs.drawable.line_icon_down
        MiniSymbol.DOCK -> Signs.drawable.line_icon_split
        else -> null
    }
    setImageDrawable(if (colors.line && lineIcon != null) context.getDrawable(lineIcon)?.mutate()?.apply { setTint(color) }
    else if (colors.palette != null && icon != null)
        V12IconDrawable(context, icon, color, context.miniPx(22))
    else MiniIcon(context, symbol, color))
    contentDescription = context.getString(label)
    tooltipText = contentDescription
    scaleType = ImageView.ScaleType.CENTER
    minimumWidth = context.miniPx(48)
    minimumHeight = context.miniPx(48)
    isFocusable = true
    setOnClickListener { onClick() }
}

internal enum class MiniSymbol { BACK, RELOAD, EXPAND, CLOSE, ASK, MENU, GLOBE, RESIZE, UP, DOWN, DOCK, FLOAT, MINIMISE, MOVE_UP, MOVE_DOWN, MOVE_LEFT, MOVE_RIGHT }

internal class MiniIcon(context: Context, private val symbol: MiniSymbol, color: Int) : Drawable() {
    private val size = context.miniPx(22)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }
    private val path = Path()
    private val oval = RectF()

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        when (symbol) {
            MiniSymbol.BACK -> {
                stroke(canvas, 12f, 5f, 5f, 12f, 12f, 19f)
                stroke(canvas, 5f, 12f, 20f, 12f)
            }
            MiniSymbol.RELOAD -> {
                oval.set(5f, 5f, 19f, 19f)
                canvas.drawArc(oval, -24f, 298f, false, paint)
                stroke(canvas, 19f, 5f, 19f, 10f, 14f, 10f)
            }
            MiniSymbol.EXPAND -> {
                stroke(canvas, 15f, 5f, 19f, 5f, 19f, 9f)
                stroke(canvas, 19f, 5f, 14f, 10f)
                stroke(canvas, 5f, 15f, 5f, 19f, 9f, 19f)
                stroke(canvas, 5f, 19f, 10f, 14f)
            }
            MiniSymbol.CLOSE -> {
                stroke(canvas, 6f, 6f, 18f, 18f)
                stroke(canvas, 18f, 6f, 6f, 18f)
            }
            MiniSymbol.ASK -> {
                stroke(canvas, 11f, 3f, 13f, 9f, 19f, 11f, 13f, 13f, 11f, 19f, 9f, 13f, 3f, 11f, 9f, 9f, 11f, 3f)
                stroke(canvas, 19f, 3f, 19f, 7f)
                stroke(canvas, 17f, 5f, 21f, 5f)
            }
            MiniSymbol.MENU -> {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(5f, 12f, 1.35f, paint)
                canvas.drawCircle(12f, 12f, 1.35f, paint)
                canvas.drawCircle(19f, 12f, 1.35f, paint)
                paint.style = Paint.Style.STROKE
            }
            MiniSymbol.GLOBE -> {
                canvas.drawCircle(12f, 12f, 8f, paint)
                oval.set(8.5f, 4f, 15.5f, 20f)
                canvas.drawOval(oval, paint)
                stroke(canvas, 4f, 12f, 20f, 12f)
            }
            MiniSymbol.RESIZE -> {
                stroke(canvas, 6f, 18f, 18f, 6f)
                stroke(canvas, 12f, 18f, 18f, 12f)
            }
            MiniSymbol.DOCK, MiniSymbol.FLOAT -> {
                canvas.drawRoundRect(4f, 4f, 20f, 20f, 2f, 2f, paint)
                if (symbol == MiniSymbol.DOCK) stroke(canvas, 4f, 15f, 20f, 15f)
                else canvas.drawRoundRect(9f, 10f, 17f, 17f, 1f, 1f, paint)
            }
            MiniSymbol.MINIMISE -> {
                stroke(canvas, 5f, 19f, 10f, 14f, 5f, 14f)
                stroke(canvas, 10f, 14f, 10f, 19f)
                stroke(canvas, 19f, 5f, 14f, 10f, 19f, 10f)
                stroke(canvas, 14f, 10f, 14f, 5f)
            }
            MiniSymbol.MOVE_UP, MiniSymbol.MOVE_DOWN, MiniSymbol.MOVE_LEFT, MiniSymbol.MOVE_RIGHT -> {
                canvas.save()
                canvas.rotate(when (symbol) {
                    MiniSymbol.MOVE_DOWN -> 180f
                    MiniSymbol.MOVE_LEFT -> -90f
                    MiniSymbol.MOVE_RIGHT -> 90f
                    else -> 0f
                }, 12f, 12f)
                stroke(canvas, 5f, 11f, 12f, 4f, 19f, 11f)
                stroke(canvas, 12f, 4f, 12f, 20f)
                canvas.restore()
            }
            MiniSymbol.UP -> stroke(canvas, 6f, 15f, 12f, 9f, 18f, 15f)
            MiniSymbol.DOWN -> stroke(canvas, 6f, 9f, 12f, 15f, 18f, 9f)
        }
        canvas.restore()
    }

    private fun stroke(canvas: Canvas, vararg points: Float) {
        path.rewind()
        path.moveTo(points[0], points[1])
        for (index in 2 until points.size step 2) path.lineTo(points[index], points[index + 1])
        canvas.drawPath(path, paint)
    }

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated by Android")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

internal class MiniFavicon(context: Context, private val colors: MiniColors) : FrameLayout(context) {
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val monogram = TextView(context).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        textSize = 14f
        setTextColor(colors.ink)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        background = context.miniBackground(colors.sunk, 6)
        clipToOutline = true
        addView(image, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(monogram, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    fun render(bitmap: Bitmap?, host: String) {
        val first = host.firstOrNull()?.uppercase().orEmpty()
        when {
            bitmap != null -> image.setImageBitmap(bitmap)
            first.isEmpty() -> image.setImageDrawable(MiniIcon(context, MiniSymbol.GLOBE, colors.secondary))
            else -> image.setImageDrawable(null)
        }
        monogram.text = if (bitmap == null) first else ""
    }
}

internal class MiniBubble(context: Context, private val colors: MiniColors) : FrameLayout(context) {
    private val fav = MiniFavicon(context, colors)
    private val badge = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(colors.onAi)
        background = context.miniBackground(colors.ai, 10)
        text = "C"
        textSize = 11f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.miniPx(3).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    private val ring = RectF()
    private var progress: Int? = null

    init {
        setWillNotDraw(false)
        background = colors.ripple(context, colors.surface, 28)
        elevation = context.miniPx(6).toFloat()
        isFocusable = true
        addView(fav, LayoutParams(context.miniPx(28), context.miniPx(28), Gravity.CENTER))
        addView(badge, LayoutParams(context.miniPx(20), context.miniPx(20), Gravity.TOP or Gravity.RIGHT))
    }

    fun render(page: MiniTabPresentation?, host: String, watchAttached: Boolean) {
        fav.render(page?.favicon, host)
        badge.visibility = if (watchAttached) VISIBLE else GONE
        contentDescription = if (host.isEmpty()) context.getString(R.string.mini_restore)
        else context.getString(R.string.mini_bubble_title, host)
        val percent = page?.progress?.coerceIn(0, 100)
        progress = if (page?.loading == true) percent else null
        val details = listOfNotNull(
            progress?.let { context.getString(R.string.mini_loading, it) },
            context.getString(R.string.mini_claude_attached).takeIf { watchAttached },
        ).joinToString(", ")
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            stateDescription = details.takeIf { it.isNotEmpty() }
        } else if (details.isNotEmpty()) {
            contentDescription = "$contentDescription, $details"
        }
        invalidate()
    }

    override fun getAccessibilityClassName(): CharSequence = ImageButton::class.java.name

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val percent = progress ?: return
        val inset = paint.strokeWidth
        ring.set(inset, inset, width - inset, height - inset)
        paint.color = colors.border
        canvas.drawOval(ring, paint)
        paint.color = colors.progress
        canvas.drawArc(ring, -90f, 3.6f * percent.coerceAtLeast(2), false, paint)
    }
}

/** Gecko measures the wider layout; Android maps both drawing and touch into the fitted frame. */
internal class MiniPageFrame(context: Context, private val onAccessiblePageAction: () -> Unit) : GeckoPageFrame(context) {
    var pageLayoutWidth: Float? = null
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            onAccessiblePageAction()
        }
        return super.onRequestSendAccessibilityEvent(child, event)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        val child = getChildAt(0) ?: return
        val pageWidth = (pageLayoutWidth?.let { context.miniPx(it) } ?: width).coerceAtLeast(width)
        val scale = if (width > 0 && pageWidth > 0) width.toFloat() / pageWidth else 1f
        child.measure(
            MeasureSpec.makeMeasureSpec(pageWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((height / scale).roundToInt(), MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val child = getChildAt(0) ?: return
        val scale = if (width > 0 && child.measuredWidth > 0) width.toFloat() / child.measuredWidth else 1f
        child.layout(0, 0, child.measuredWidth, child.measuredHeight)
        child.pivotX = 0f
        child.pivotY = 0f
        child.scaleX = scale
        child.scaleY = scale
    }
}
