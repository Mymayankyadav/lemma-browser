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
    title: String, targets: SharePageTargets?, note: (String, Undo?) -> Unit,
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
    fun action(label: String, icon: Int, run: () -> Unit) = LineRows.row(this, label, icon = icon) {
        if (!decided && sheet.acceptingInput) {
            decided = true
            sheet.dismiss()
            run()
        }
    }
    val rows = mutableListOf<View>(action(getString(R.string.line_copy_link), Signs.drawable.line_icon_copy) { copy(address()) })
    if (clean != url) {
        val label = getString(R.string.line_without_tracking)
        rows += LineRows.row(this, label, end = LineButtons.toggle(this, label, true) { enabled ->
            if (!decided) { withoutTracking = enabled; updateQr?.invoke() }
        })
    }
    rows += action(getString(R.string.line_send_other), Signs.drawable.line_icon_share) { send(address()) }
    val list = LineRows.list(this, rows)
    column.addView(list)
    fun insert(at: Int, row: View) {
        list.addView(View(this).apply { setBackgroundColor(LineEdge.line.of(context)) }, at,
            LinearLayout.LayoutParams(MATCH_PARENT, lineDp(1)))
        list.addView(row, at + 1, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    if (personal && targets != null) {
        val sentTitle = title.takeUnless { it.isBlank() || it == url || it == clean }
            ?: getString(R.string.line_share_page)
        val afterShare = list.childCount
        sheet.setOnShowListener {
            targets.devices { devices ->
                if (!decided && sheet.acceptingInput) {
                    devices.forEachIndexed { i, device ->
                        val label = getString(R.string.line_send_page_to, device.name)
                        insert(afterShare + i * 2, action(label, Signs.drawable.line_icon_phone) {
                            val selected = address()
                            targets.send(device, selected, sentTitle) { sent ->
                                note(if (sent) getString(R.string.line_sent_page_to, device.name)
                                    else getString(R.string.line_retry), null)
                            }
                        })
                    }
                }
            }
        }
        if (targets.tutorAvailable) {
            insert(list.childCount, action(getString(R.string.line_give_page), Signs.drawable.line_icon_chat) {
                val selected = address()
                targets.give(selected, sentTitle) { receipt ->
                    note(getString(if (receipt != null) R.string.line_tutor_done else R.string.line_retry), receipt)
                }
            })
        }
    }
    pdf?.takeIf { personal }?.let {
        insert(list.childCount, action(getString(R.string.line_as_pdf), Signs.drawable.line_icon_file, it))
    }
    return sheet
}

internal fun Activity.lineZoom(
    opening: PageTextStyle, desktop: Pair<Boolean, () -> Unit>?, site: String?, canOverlay: Boolean,
    adjust: (PageTextStyle) -> Boolean,
): LineSheet {
    val initial = opening.zoom
    var choice = opening
    fun applyChoice(next: PageTextStyle): Boolean {
        if (!adjust(next)) return false
        choice = next
        return true
    }
    val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val sheet = LineSheet(this, getString(R.string.line_text_colours), column)
    val percent = lineWords(getString(R.string.page_zoom_percent, initial), LineType(19f, 24f, 620)).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val slider = LineButtons.slider(this, getString(R.string.page_zoom),
        (SiteZoom.MAX - SiteZoom.MIN) / SiteZoom.STEP, (initial - SiteZoom.MIN) / SiteZoom.STEP) { value ->
        val zoom = SiteZoom.MIN + value * SiteZoom.STEP
        if (applyChoice(choice.copy(zoom = zoom))) percent.text = getString(R.string.page_zoom_percent, zoom)
    }
    column.addView(slider)
    column.addView(percent, MATCH_PARENT, WRAP_CONTENT)
    fun option(words: String, selected: Boolean, clicked: (Boolean) -> Unit) {
        val toggle = LineButtons.toggle(this, words, selected, clicked)
        column.addView(LineRows.row(this, words, end = toggle))
    }
    if (canOverlay) {
        val tones = LinearLayout(this).apply {
            setPadding(0, lineDp(12), 0, lineDp(8))
            isBaselineAligned = false
        }
        fun mark() {
            for (i in 0 until tones.childCount) {
                val item = tones.getChildAt(i)
                item.isSelected = choice.tone.ordinal == i
                (item.background as android.graphics.drawable.GradientDrawable).setStroke(
                    lineDp(3), if (item.isSelected) LineWords.words.of(this) else Color.TRANSPARENT)
            }
        }
        fun tone(mode: PageTone, label: Int, icon: Int, ground: Int, ink: Int) {
            val words = getString(label)
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                contentDescription = words
                minimumHeight = lineDp(78)
                background = lineShape(null, 20).apply { setColor(ground) }
                addView(lineIcon(icon, 24, null).apply { setColorFilter(ink) })
                addView(lineWords(words, LineType(17f, 22f, 600)).apply {
                    setTextColor(ink)
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                setOnClickListener {
                    if (applyChoice(choice.copy(tone = mode))) mark()
                }
            }
            tones.addView(tile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                if (mode != PageTone.ORIGINAL) marginStart = lineDp(8)
            })
        }
        tone(PageTone.ORIGINAL, R.string.line_page_original, Signs.drawable.line_icon_sun,
            LineFill.sheet.of(this), LineWords.words.of(this))
        tone(PageTone.PAPER, R.string.line_page_paper, Signs.drawable.line_icon_book, 0xfff6eedc.toInt(), 0xff3b3222.toInt())
        tone(PageTone.DARK, R.string.line_page_dark, Signs.drawable.line_icon_moon, 0xff15191b.toInt(), 0xffe6e9e7.toInt())
        mark()
        column.addView(tones, MATCH_PARENT, WRAP_CONTENT)
        option(getString(R.string.line_page_spacing), choice.wider) { applyChoice(choice.copy(wider = it)) }
    }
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
    if (site != null) option(getString(R.string.line_page_remember, site), choice.always) {
        applyChoice(choice.copy(always = it))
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
