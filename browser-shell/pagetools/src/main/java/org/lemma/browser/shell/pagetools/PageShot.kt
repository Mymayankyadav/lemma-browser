// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.agent.CompanionPixels
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12AlertBuilder
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.companion.PictureAccess
import org.lemma.browser.shell.marks.DrawPoint
import org.lemma.browser.shell.marks.DrawingTool
import org.lemma.browser.shell.marks.LineDrawTools
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import kotlin.math.roundToInt

internal fun PageTools.Document.pictureAccess(): PictureAccess? {
    if (!loaded || session.settings.usePrivateMode || !view.isShown || view.session !== session) return null
    val owner = generateSequence(view.parent) { it.parent }.filterIsInstance<CompanionBrowser>().firstOrNull()
    return owner?.pictureAccess(view)
}

/** Pictures exist only in the foreground sheet. Neither opening it nor editing stages a file. */
internal class PageShot(
    private val activity: Activity,
    private val page: PageTools.Document,
    private val access: PictureAccess,
    private val selected: () -> Boolean,
) : Dialog(activity) {
    private val main = Handler(Looper.getMainLooper())
    private val callback = Executor { main.post(it) }
    private val generation = page.generation
    private val address = page.url
    private val editor = ShotEditor(activity, ::label)
    private val options = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val modes = LinearLayout(activity).apply {
        background = activity.lineShape(LineFill.raisedSeg, 28)
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }
    private val note = activity.lineWords("", LineTypes.second, LineWords.lightQuiet).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val ask = control(R.string.b35_ask) { output(true) }
    private val share = control(R.string.shot_share, true) { output(false) }
    private val draw = control(R.string.shot_draw) { drawing(true) }
    private val frame = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(LineFill.scrim.of(activity))
    }
    private val drawing = LineDrawTools(activity, TextView(activity).apply { visibility = View.GONE },
        Button(activity).apply { visibility = View.GONE }, Button(activity).apply {
            setOnClickListener { drawing(false) }
        }, Button(activity).apply {
            setText(R.string.b46_site_info_done)
            setOnClickListener { drawing(false) }
        }, editor::undo, { choose(it, editor.colour) }, { choose(editor.tool ?: DrawingTool.PEN, it) })
    private var labelDialog: Dialog? = null
    private var capture: ShotCapture? = null
    private var whole = false
    private var part = false
    private var numbers = true
    private var ready = false
    private var saving = false
    private var started = false

    private fun valid() = isShowing && selected() && page.generation == generation &&
        page.url == address && access.valid() && !page.session.settings.usePrivateMode

    /** Whole-page capture moves Gecko between strips, then restores the original offset. */
    fun ownsViewport(document: PageTools.Document?) = document === page && whole && capture != null &&
        frame.hasWindowFocus() && valid()

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window?.setBackgroundDrawable(ColorDrawable(LineFill.scrim.of(activity)))
        val close = activity.lineIconButton(activity.getString(R.string.shot_discard), Signs.drawable.line_icon_close,
            size = 26, tint = LineWords.white) { dismiss() }
        val bar = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(close)
            addView(activity.lineWords(activity.getString(R.string.line_menu_picture),
                LineType(22f, 28f, 640), LineWords.white), weight())
            addView(activity.lineIconButton(activity.getString(R.string.b35_undo), Signs.drawable.line_icon_undo,
                tint = LineWords.white) { if (!saving) editor.undo() })
        }
        frame.addView(bar)
        frame.addView(editor, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        options.addView(modes, MATCH_PARENT, WRAP_CONTENT)
        val cover = activity.getString(R.string.shot_cover)
        options.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(86)
            addView(activity.lineIcon(Signs.drawable.line_icon_eyeoff, 23, LineWords.white).apply {
                background = activity.lineShape(LineFill.raisedSeg, 22)
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(activity.lineWords(cover, LineTypes.row, LineWords.white))
                addView(note)
            }, weight())
            addView(LineButtons.toggle(activity, cover, true) {
                numbers = it
                if (!saving) capture()
            })
        }, MATCH_PARENT, WRAP_CONTENT)
        options.addView(LinearLayout(activity).apply {
            addView(draw, weight(1.13f))
            addView(ask, weight().apply { marginStart = dp(8) })
            addView(share, weight(1.68f).apply { marginStart = dp(8) })
        })
        val panels = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(options, MATCH_PARENT, WRAP_CONTENT)
            addView(drawing, MATCH_PARENT, WRAP_CONTENT)
            setPadding(dp(14), dp(10), dp(14), dp(22))
        }
        frame.addView(ScrollView(activity).apply { addView(panels) }, MATCH_PARENT, WRAP_CONTENT)
        drawing.visibility = View.GONE
        controls()
        setContentView(frame)
    }

    private fun dp(value: Int) = activity.lineDp(value)
    private fun weight(size: Float = 1f) = LinearLayout.LayoutParams(0, WRAP_CONTENT, size)

    private fun control(id: Int, gold: Boolean = false, block: () -> Unit) =
        activity.lineWords(activity.getString(id),
            if (id == R.string.shot_share) LineTypes.button else LineTypes.smallButton,
            if (gold) LineWords.onGold else LineWords.white).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            val icon = when (id) {
                R.string.shot_draw -> Signs.drawable.line_icon_pencil
                R.string.b35_ask -> Signs.drawable.line_icon_chat
                else -> null
            }
            minimumHeight = dp(if (icon != null || id == R.string.shot_share) 52 else 48)
            minimumWidth = dp(48)
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = activity.lineShape(when {
                gold -> LineFill.marigold
                icon != null -> LineFill.raisedDisc
                else -> null
            }, 26)
            if (icon != null && !activity.lineLarge) {
                val sign = activity.getDrawable(icon)?.mutate()?.apply {
                    setBounds(0, 0, dp(21), dp(21))
                    setTint(LineWords.white.of(activity))
                }
                setCompoundDrawablesRelative(sign, null, null, null)
                compoundDrawablePadding = dp(4)
            }
            setOnClickListener { if (valid() && !saving) block() }
        }

    private fun controls() {
        modes.removeAllViews()
        listOf(R.string.shot_screen, R.string.shot_all, R.string.shot_part).forEachIndexed { i, name ->
            val chosen = when (i) { 1 -> whole; 2 -> part; else -> !whole && !part }
            modes.addView(control(name, chosen) {
                if (!chosen || !ready) {
                    whole = i == 1
                    part = i == 2
                    capture()
                }
            }.apply { isSelected = chosen }, weight())
        }
        for (button in listOf(draw, ask, share)) {
            button.isEnabled = ready && !saving
            button.alpha = if (button.isEnabled) 1f else .55f
        }
        ask.visibility = if (access.connected()) View.VISIBLE else View.GONE
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(MATCH_PARENT, MATCH_PARENT)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && started && labelDialog == null) dismiss()
        if (hasFocus && !started && isShowing) {
            started = true
            capture()
            main.post(observe)
        }
    }

    private val observe = object : Runnable {
        override fun run() {
            if (!valid()) return dismiss()
            ask.visibility = if (access.connected()) View.VISIBLE else View.GONE
            main.postDelayed(this, 250)
        }
    }

    override fun onStop() {
        main.removeCallbacks(observe)
        labelDialog?.dismiss()
        capture?.close()
        capture = null
        editor.replace(null, false)
        super.onStop()
    }

    private fun capture() {
        capture?.close()
        ready = false
        editor.replace(null, false)
        controls()
        if (!valid()) return dismiss()
        note.setText(R.string.b45_draw_capturing)
        lateinit var next: ShotCapture
        val debug = activity.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        next = ShotCapture(access, page.source, whole, numbers, debug, {
            valid() && capture === next && frame.hasWindowFocus()
        }) { image, places ->
            if (next !== capture || !valid()) image?.recycle()
            else {
                ready = image != null
                editor.replace(image, part)
                note.text = when {
                    !ready -> activity.getString(R.string.b35_capture_unavailable)
                    !numbers -> ""
                    places == 0 -> activity.getString(R.string.shot_nothing)
                    else -> activity.resources.getQuantityString(R.plurals.shot_covers, places, places)
                }
                controls()
            }
        }
        capture = next
        next.start()
    }

    private fun drawing(on: Boolean) {
        drawing.visibility = if (on) View.VISIBLE else View.GONE
        options.visibility = if (on) View.GONE else View.VISIBLE
        if (on) choose(DrawingTool.PEN, editor.colour) else editor.tool = null
    }

    private fun choose(next: DrawingTool, colour: Int) {
        editor.tool = next
        editor.colour = colour
        drawing.select(next, colour)
    }

    private fun label(point: DrawPoint) {
        if (!valid()) return
        val field = EditText(activity).apply {
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            filters = arrayOf(InputFilter.LengthFilter(80))
        }
        val box = V12AlertBuilder(activity).setTitle(R.string.b35_add_label).setView(field)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (valid()) editor.text(point, field.text.toString())
            }.create()
        box.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        box.setOnDismissListener { labelDialog = null }
        labelDialog = box
        box.show()
    }

    private fun output(toApp: Boolean) {
        if (!ready || saving || !valid() || toApp && !access.connected()) return
        val image = runCatching(editor::output).getOrNull() ?: return note.setText(R.string.b35_capture_unavailable)
        saving = true
        controls()
        CompletableFuture.supplyAsync {
            try {
                if (toApp) {
                    val scale = minOf(1.0, CompanionPixels.MAX_EDGE.toDouble() / maxOf(image.width, image.height))
                    val small = Bitmap.createScaledBitmap(image, maxOf(1, (image.width * scale).roundToInt()),
                        maxOf(1, (image.height * scale).roundToInt()), true)
                    try { CompanionPixels.file(small) to null } finally { if (small !== image) small.recycle() }
                } else {
                    val bytes = ByteArrayOutputStream()
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                    null to bytes.toByteArray()
                }
            } finally { image.recycle() }
        }.whenCompleteAsync({ data, error ->
            saving = false
            if (valid() && frame.hasWindowFocus()) {
                val jpeg = data?.first
                val png = data?.second
                when {
                    error == null && toApp && jpeg != null && access.connected() -> {
                        dismiss()
                        access.attach(jpeg)
                    }
                    error == null && !toApp && png != null && PictureProvider.share(activity, png) -> dismiss()
                    else -> {
                        controls()
                        note.setText(R.string.b35_capture_unavailable)
                    }
                }
            }
        }, callback)
    }
}
