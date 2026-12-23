// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

internal fun Activity.lineShare(
    url: String, personal: Boolean, copy: (String) -> Unit, send: (String) -> Unit, pdf: (() -> Unit)?,
): LineSheet {
    val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val sheet = LineSheet(this, getString(R.string.line_share_page), column)
    val clean = CleanLink.withoutTracking(url)
    var withoutTracking = clean != url
    fun address() = if (withoutTracking) clean else url
    var updateQr: (() -> Unit)? = null
    if (personal) {
        val code = ImageView(this).apply {
            contentDescription = getString(R.string.page_qr_image)
            setBackgroundColor(Color.WHITE)
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (lineLarge || resources.configuration.screenWidthDp < 360) orientation = LinearLayout.VERTICAL
            addView(code, lineDp(142), lineDp(142))
            addView(lineWords(getString(R.string.line_qr_detail), LineType(19f, 25f, 520)).apply {
                setPadding(lineDp(16), 0, 0, 0)
            })
        }
        updateQr = {
            val bitmap = pageQrBitmap(address())
            code.setImageDrawable(bitmap?.let { BitmapDrawable(resources, it).apply { isFilterBitmap = false } })
            row.visibility = if (bitmap == null) View.GONE else View.VISIBLE
        }
        updateQr?.invoke()
        column.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = lineDp(12) })
    }
    var decided = false
    fun action(label: Int, icon: Int, run: () -> Unit) = LineRows.row(this, getString(label), icon = icon) {
        if (!decided) {
            decided = true
            sheet.dismiss()
            run()
        }
    }
    val rows = mutableListOf<View>(action(R.string.line_copy_link, Signs.drawable.line_icon_copy) { copy(address()) })
    if (clean != url) {
        val label = getString(R.string.line_without_tracking)
        rows += LineRows.row(this, label, end = LineButtons.toggle(this, label, true) { enabled ->
            if (!decided) { withoutTracking = enabled; updateQr?.invoke() }
        })
    }
    rows += action(R.string.line_send_other, Signs.drawable.line_icon_share) { send(address()) }
    pdf?.takeIf { personal }?.let { rows += action(R.string.line_as_pdf, Signs.drawable.line_icon_file, it) }
    column.addView(LineRows.list(this, rows))
    return sheet
}

internal fun Activity.lineZoom(
    initial: Int, desktop: Pair<Boolean, () -> Unit>?, adjust: (Int) -> Boolean,
): LineSheet {
    val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val sheet = LineSheet(this, getString(R.string.line_text_colours), column)
    val percent = lineWords(getString(R.string.page_zoom_percent, initial), LineType(19f, 24f, 620)).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val slider = LineButtons.slider(this, getString(R.string.page_zoom),
        (SiteZoom.MAX - SiteZoom.MIN) / SiteZoom.STEP, (initial - SiteZoom.MIN) / SiteZoom.STEP) { value ->
        val zoom = SiteZoom.MIN + value * SiteZoom.STEP
        if (adjust(zoom)) percent.text = getString(R.string.page_zoom_percent, zoom)
    }
    column.addView(slider)
    column.addView(percent, MATCH_PARENT, WRAP_CONTENT)
    if (desktop != null) {
        val label = getString(R.string.line_computer)
        var decided = false
        val switch = LineButtons.toggle(this, label, desktop.first) {
            if (!decided) {
                decided = true
                sheet.dismiss()
                desktop.second()
            }
        }
        column.addView(LineRows.row(this, label, end = switch))
    }
    return sheet
}

internal fun Activity.lineTranslationOptions(
    from: String, always: Boolean, never: Boolean, onAlways: (Boolean) -> Unit, onNever: (Boolean) -> Unit,
): LineSheet {
    fun option(label: String, selected: Boolean, change: (Boolean) -> Unit) =
        LineRows.row(this, label, end = LineButtons.toggle(this, label, selected, change))
    return LineSheet(this, getString(R.string.page_translate_options), LineRows.list(this, listOf(
        option(getString(R.string.b47g_translate_always_language, from), always, onAlways),
        option(getString(R.string.page_translate_never_site), never, onNever),
    )))
}
