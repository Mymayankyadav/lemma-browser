// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.library.libraryLook
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12IconButton
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12Text
import kotlin.math.roundToInt

/** Owner-opened, read-only PDF preview. Render one bounded page off the UI thread, never alter the saved file. */
internal fun showV12DownloadPreview(activity: Activity, record: DownloadRecord, uri: Uri, openWith: () -> Boolean): Boolean {
    if (activity.isFinishing || activity.isDestroyed || uri.scheme != "content" ||
        record.state != DownloadState.COMPLETE || !record.isPdf || record.risk != null) return false
    val line = BrowserChromePreferences(activity).lineLook
    val palette = V12Tokens.palette(activity)
    val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val dialog = Dialog(activity, if (night) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val inset = activity.v12Px(if (V12Sheet.wide(activity)) 32 else 16)
    val heading = record.name.substringBeforeLast('.', record.name).ifBlank { record.name }
    var alive = true
    var current = 0
    var total = 0
    var pending = false
    var rendered: Bitmap? = null
    val status = TextView(activity).apply {
        if (line) lineAppearance(LineTypes.second, LineWords.quiet) else v12Text(palette.muted, 14f)
        setText(R.string.library_loading)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val image = ImageView(activity).apply {
        id = R.id.b47h_pdf_page_image
        adjustViewBounds = true
        scaleType = ImageView.ScaleType.FIT_CENTER
        visibility = View.GONE
        background = GradientDrawable().apply {
            setColor(palette.surface)
            setStroke(activity.v12Px(1), palette.border)
            cornerRadius = activity.v12Px(16).toFloat()
        }
        setPadding(activity.v12Px(12), activity.v12Px(12), activity.v12Px(12), activity.v12Px(12))
    }
    fun button(label: Int, kind: V12ButtonKind, run: () -> Unit) = Button(activity).apply {
        setText(label)
        if (line) libraryLook(kind == V12ButtonKind.PRIMARY) else v12Button(palette, kind)
        setOnClickListener { run() }
    }
    val previous = button(R.string.b47h_pdf_previous, V12ButtonKind.OUTLINED) {}
    val next = button(R.string.b47h_pdf_next, V12ButtonKind.OUTLINED) {}
    fun render(index: Int) {
        if (!alive || pending) return
        pending = true
        previous.isEnabled = false
        next.isEnabled = false
        downloadWorkers.execute {
            val result = runCatching {
                val descriptor = checkNotNull(activity.contentResolver.openFileDescriptor(uri, "r"))
                val pdf = try { PdfRenderer(descriptor) } catch (error: Exception) {
                    descriptor.close()
                    throw error
                }
                pdf.use { document ->
                    val count = document.pageCount
                    require(index in 0 until count)
                    document.openPage(index).use { page ->
                        val scale = 1600f / maxOf(page.width, page.height).coerceAtLeast(1)
                        val bitmap = Bitmap.createBitmap((page.width * scale).roundToInt().coerceAtLeast(1),
                            (page.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bitmap to count
                        } catch (error: Exception) {
                            bitmap.recycle()
                            throw error
                        }
                    }
                }
            }
            activity.runOnUiThread {
                pending = false
                if (!alive || activity.isFinishing || activity.isDestroyed) {
                    result.getOrNull()?.first?.recycle()
                    return@runOnUiThread
                }
                result.onSuccess { (bitmap, count) ->
                    current = index
                    total = count
                    image.setImageBitmap(bitmap)
                    rendered?.recycle()
                    rendered = bitmap
                    image.visibility = View.VISIBLE
                    image.contentDescription = activity.getString(R.string.b47h_pdf_image, current + 1, total)
                    status.text = activity.getString(R.string.b47h_pdf_page, current + 1, total)
                }.onFailure {
                    status.setText(R.string.b47h_pdf_unavailable)
                }
                previous.isEnabled = current > 0
                next.isEnabled = current + 1 < total
            }
        }
    }
    previous.setOnClickListener { if (current > 0) render(current - 1) }
    next.setOnClickListener { if (current + 1 < total) render(current + 1) }
    val content = LinearLayout(activity).apply {
        id = R.id.b47h_pdf_preview_root
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(if (line) LineFill.ground.of(activity) else palette.page)
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(v12IconButton(activity, palette, V12Icon.CLOSE, activity.getString(R.string.b43_close)) {
                dialog.dismiss()
            }, LinearLayout.LayoutParams(activity.v12Px(48), activity.v12Px(48)))
            addView(TextView(activity).apply {
                text = heading
                if (line) lineAppearance(LineTypes.section) else v12Text(palette.text, 17f, 600)
                maxLines = 2
                gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }, LinearLayout.LayoutParams(MATCH_PARENT, activity.v12Px(56)))
        addView(v12Hairline(activity, palette))
        addView(ScrollView(activity).apply {
            isFillViewport = true
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(inset, activity.v12Px(16), inset, activity.v12Px(24))
                addView(TextView(activity).apply {
                    text = heading
                    if (line) lineAppearance(LineType(30f, 36f, 600, serif = true))
                    else {
                        v12Text(palette.text, if (V12Sheet.wide(activity)) 38f else 30f)
                        typeface = Typeface.SERIF
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
                })
                addView(TextView(activity).apply {
                    setText(R.string.b47h_pdf_preview)
                    if (line) lineAppearance(LineTypes.second, LineWords.quiet) else v12Text(palette.muted, 14f)
                    setPadding(0, activity.v12Px(8), 0, activity.v12Px(8))
                })
                addView(button(R.string.library_downloads, V12ButtonKind.OUTLINED) { dialog.dismiss() },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(image, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = activity.v12Px(16)
                })
                addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = activity.v12Px(12)
                })
                addView(LinearLayout(activity).apply {
                    addView(previous, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(next, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = activity.v12Px(8) })
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = activity.v12Px(8) })
                if (line) activity.pdfTutor(dialog, record, uri) {
                    alive && !pending && rendered != null
                }?.let { action ->
                    addView(action, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        topMargin = activity.lineDp(8)
                    })
                }
                addView(button(R.string.library_open_with, V12ButtonKind.OUTLINED) {
                    if (openWith()) dialog.dismiss() else status.setText(R.string.library_file_unavailable)
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = activity.v12Px(8) })
            })
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
    dialog.setContentView(content)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    dialog.setOnDismissListener {
        alive = false
        image.setImageDrawable(null)
        rendered?.recycle()
        rendered = null
    }
    dialog.show()
    dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
    render(0)
    return true
}
