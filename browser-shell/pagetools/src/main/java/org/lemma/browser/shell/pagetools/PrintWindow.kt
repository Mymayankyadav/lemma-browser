// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.BrowserDownloads

/** A preview stays with one document. Neither opening it nor changing a switch writes to Downloads. */
internal class PrintWindow(
    private val activity: Activity,
    private val chrome: ReaderChrome?,
    private val site: String,
    private val current: () -> Boolean,
    private val original: ((InputStream?) -> Unit) -> Unit,
    private val send: (InputStream, Boolean) -> Unit,
    private val retired: () -> Unit,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val serial = AtomicLong()
    private var rendering: Future<*>? = null
    private var request: AutoCloseable? = null
    private var closed = false
    private var article: PrintArticle? = null
    private var onlyText = false
    private var options = PrintOptions()
    private var preview: PreviewPdf? = null
    private var paperSheet: LineSheet? = null
    private val header = activity.lineWords(site, LineTypes.second, LineWords.quiet)
    private val settings = column()
    private val counter = activity.lineWords("", LineType(16f, 24f, 500)).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val print = LineButtons.button(activity, text(R.string.page_print), LineButtons.Style.SECOND) {
        deliver(false)
    }.apply {
        (this as LinearLayout).addView(activity.lineIcon(Signs.drawable.line_icon_print, 21), 0,
            LinearLayout.LayoutParams(dp(21), dp(21)).apply { marginEnd = dp(8) })
    }
    private val save = LineButtons.button(activity, text(R.string.line_print_save)) { deliver(true) }
    private val frames = LinearLayout(activity)
    private val strip = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(frames, WRAP_CONTENT, MATCH_PARENT)
        setOnScrollChangeListener { _, x, _, _, _ -> display((x + dp(122)) / dp(244)) }
    }
    private val requested = mutableSetOf<Int>()
    private var shown = -1

    private fun dp(size: Int) = activity.lineDp(size)
    private fun text(id: Int) = activity.getString(id)
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun full() = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)

    private val root: LinearLayout = column().apply {
        val body = column().apply {
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(4), dp(20), dp(10))
                addView(activity.lineIconButton(text(R.string.switcher_close), Signs.drawable.line_icon_close) { close() })
                addView(column().apply {
                    addView(activity.lineWords(text(R.string.line_print_keep), LineTypes.page))
                    addView(header)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
            }, full())
            addView(column().apply {
                setBackgroundColor(LineFill.tint.of(activity))
                setPadding(0, dp(20), 0, dp(16))
                addView(strip, MATCH_PARENT, dp(272))
                addView(counter, full().apply { topMargin = dp(10) })
            }, full())
            addView(settings, full().apply { setMargins(dp(20), 0, dp(20), 0) })
            addView(LinearLayout(activity).apply {
                val stack = activity.lineLarge || activity.resources.configuration.screenWidthDp < 360
                if (stack) orientation = LinearLayout.VERTICAL
                addView(print, if (stack) full() else LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(save, (if (stack) full() else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)).apply {
                    if (stack) topMargin = dp(10) else marginStart = dp(10)
                })
            }, full().apply { setMargins(dp(20), dp(8), dp(20), dp(8)) })
        }
        addView(ScrollView(activity).apply { addView(body, MATCH_PARENT, WRAP_CONTENT) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        chrome?.bar?.invoke { action ->
            if (live()) { close(); chrome?.resume?.invoke(action) }
        }?.let { addView(it, full().apply { setMargins(dp(12), 0, dp(12), dp(10)) }) }
    }
    private val dialog: android.app.Dialog = activity.toolScreen(false, root).apply {
        root.setBackgroundColor(LineFill.ground.of(activity))
        setOnDismissListener { close() }
    }
    private val fallback = Runnable { if (live()) ready(null) }

    fun show(source: ReaderSource, address: String) {
        enabled(false)
        dialog.show()
        if (!live()) { close(); return }
        request = source.printArticle(address) { reading ->
            if (live() && serial.get() == 0L) ready(reading)
        }
        if (request == null) ready(null) else main.postDelayed(fallback, 8000)
    }

    private fun live(): Boolean = !closed && dialog.isShowing && current()

    private fun ready(reading: PrintArticle?) {
        main.removeCallbacks(fallback)
        request?.close()
        request = null
        article = reading
        onlyText = reading != null
        controls()
        redraw()
    }

    private fun paperLabel(paper: PrintPaper) = text(when (paper) {
        PrintPaper.A4 -> R.string.line_print_a4
        PrintPaper.A4_ACROSS -> R.string.line_print_a4_across
        PrintPaper.LETTER -> R.string.line_print_letter
        PrintPaper.LETTER_ACROSS -> R.string.line_print_letter_across
    })

    private fun choosePaper() {
        if (!live() || !onlyText || paperSheet != null) return
        val choices = PrintPaper.entries.map { paper ->
            LineRows.row(activity, paperLabel(paper),
                icon = if (paper == options.paper) Signs.drawable.line_icon_check else null) {
                val sheet = paperSheet
                if (sheet?.acceptingInput == true && live()) {
                    sheet.dismiss()
                    if (options.paper != paper) {
                        options = options.copy(paper = paper)
                        controls()
                        redraw()
                    }
                }
            }
        }
        val next = LineSheet(activity, text(R.string.line_print_paper), LineRows.list(activity, choices))
        paperSheet = next
        next.setOnDismissListener { if (paperSheet === next) paperSheet = null }
        next.show()
    }

    private fun controls() {
        settings.removeAllViews()
        if (article == null) return
        fun toggle(id: Int, checked: Boolean, change: (Boolean) -> Unit): View {
            val label = text(id)
            return LineRows.row(activity, label, style = LineRows.Style.SECOND,
                end = LineButtons.toggle(activity, label, checked) { on ->
                    if (live()) { change(on); redraw() }
                })
        }
        val rows = mutableListOf(toggle(R.string.line_print_text, onlyText) {
            onlyText = it
            controls()
        })
        if (onlyText) {
            rows += toggle(R.string.line_print_pictures, options.pictures) { options = options.copy(pictures = it) }
            rows += toggle(R.string.line_print_links, options.links) { options = options.copy(links = it) }
            rows += LineRows.row(activity, text(R.string.line_print_paper), style = LineRows.Style.SECOND,
                end = activity.lineWords(paperLabel(options.paper), LineTypes.second, LineWords.quiet),
                onTap = ::choosePaper)
        }
        settings.addView(LineRows.list(activity, rows), full())
    }

    private fun enabled(on: Boolean) {
        for (button in listOf(print, save)) {
            button.isEnabled = on
            button.alpha = if (on) 1f else .45f
        }
    }

    private fun redraw() {
        val version = serial.incrementAndGet()
        rendering?.cancel(true)
        preview?.close()
        preview = null
        enabled(false)
        header.text = site
        counter.text = ""
        requested.clear()
        shown = -1
        frames.removeAllViews()
        strip.scrollTo(0, 0)
        val reading = article?.takeIf { onlyText }
        val chosen = options
        val directory = activity.cacheDir
        if (reading != null) {
            rendering = worker.submit {
                val result = runCatching {
                    PreviewPdf.make(directory) { ArticlePdf(chosen).write(reading, it) }
                }.getOrNull()
                main.post { receive(version, result) }
            }
        } else {
            original { stream ->
                if (!live() || version != serial.get()) {
                    BrowserDownloads.discard(stream)
                } else if (stream == null) receive(version, null)
                else worker.execute {
                    if (serial.get() != version) {
                        BrowserDownloads.discard(stream)
                    } else {
                        val result = runCatching { PreviewPdf.original(directory, stream) }.getOrNull()
                        main.post { receive(version, result) }
                    }
                }
            }
        }
    }

    private fun receive(version: Long, result: PreviewPdf?) {
        if (!live() || serial.get() != version) {
            result?.close()
            return
        }
        if (result == null) {
            counter.text = text(R.string.page_print_unavailable)
            return
        }
        preview = result
        header.text = activity.resources.getQuantityString(R.plurals.line_print_pages, result.count, site, result.count)
        val margin = ((strip.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels) - dp(228))
            .coerceAtLeast(0) / 2
        frames.setPadding(margin, 0, margin, 0)
        repeat(result.count) { index ->
            frames.addView(ImageView(activity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = activity.getString(R.string.line_print_position, index + 1, result.count)
                setBackgroundColor(android.graphics.Color.WHITE)
            }, LinearLayout.LayoutParams(dp(228), MATCH_PARENT).apply { if (index > 0) marginStart = dp(16) })
        }
        display(0)
    }

    private fun display(at: Int) {
        val source = preview ?: return
        val index = at.coerceIn(0, source.count - 1)
        if (shown == index || !live()) return
        shown = index
        enabled(false)
        counter.text = activity.getString(R.string.line_print_position, index + 1, source.count)
        val radius = (strip.width / dp(244) + 1).coerceIn(1, 4)
        for (old in requested.toList()) if (kotlin.math.abs(old - index) > radius) {
            (frames.getChildAt(old) as ImageView).setImageDrawable(null)
            requested.remove(old)
        }
        val w = dp(228).coerceAtMost(960)
        val h = dp(272).coerceAtMost(1146)
        for (i in (index - radius).coerceAtLeast(0)..(index + radius).coerceAtMost(source.count - 1)) {
            if (!requested.add(i)) continue
            worker.execute {
                val bitmap = runCatching { source.preview(i, w, h) }.getOrNull()
                main.post { rendered(source, i, bitmap) }
            }
        }
        if ((frames.getChildAt(index) as ImageView).drawable != null) enabled(true)
    }

    private fun rendered(source: PreviewPdf, index: Int, bitmap: Bitmap?) {
        if (!live() || preview !== source || index !in requested) {
            bitmap?.recycle()
            return
        }
        if (bitmap == null) {
            requested.remove(index)
            if (shown == index) counter.text = text(R.string.page_print_unavailable)
            return
        }
        (frames.getChildAt(index) as ImageView).setImageBitmap(bitmap)
        if (shown == index) enabled(true)
    }

    private fun deliver(keep: Boolean) {
        val result = preview ?: return
        if (!live() || dialog.window?.decorView?.hasWindowFocus() != true || !print.isEnabled) return
        val data = runCatching { result.take() }.getOrNull()
        close()
        if (data == null) return
        main.post { if (current()) send(data, keep) else BrowserDownloads.discard(data) }
    }

    override fun close() {
        if (closed) return
        closed = true
        serial.incrementAndGet()
        main.removeCallbacks(fallback)
        request?.close()
        rendering?.cancel(true)
        paperSheet?.dismissImmediately()
        dialog.dismiss()
        preview?.close()
        preview = null
        article = null
        frames.removeAllViews()
        worker.shutdown()
        retired()
    }
}
