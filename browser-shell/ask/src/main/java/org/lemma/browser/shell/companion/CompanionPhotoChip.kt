// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.AlertDialog
import android.app.Activity
import android.os.Build
import org.lemma.browser.shell.chrome.v12AlertSheet
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.core.ActivityShieldedWindow
import org.lemma.browser.core.NameShield
import org.lemma.browser.core.ShieldedWindow
import org.lemma.browser.core.WindowProtection
import org.lemma.browser.shell.R

/** Share the window's existing protection and release our reason only after removing all thumbnails. */
internal fun videoPictureShield(activity: Activity): NameShield {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return NameShield(ActivityShieldedWindow(activity))
    val protection = WindowProtection.of(activity.window)
    return NameShield(object : ShieldedWindow {
        override fun protect(on: Boolean) = if (on) protection.hold(this) else protection.release(this)

        override fun afterNextFrame(task: () -> Unit) {
            // Before API 29 there is no frame-commit callback. Cross a draw before either change.
            val window = activity.window.decorView
            window.postOnAnimation { window.postOnAnimation { task() } }
            window.invalidate()
        }
    })
}

/** Both previews read the exact sanitized bytes held by the local draft and later used by Send. */
internal class CompanionPhotoChip(context: Context, private val photo: CompanionJpeg, remove: () -> Unit) : LinearLayout(context) {
    private var thumbnail: Bitmap? = null
    private var preview: android.app.Dialog? = null
    private var videoPicture: String? = null
    private val image = ImageView(context).apply {
        id = R.id.companion_photo_thumbnail
        contentDescription = context.getString(R.string.companion_preview_photo)
        scaleType = ImageView.ScaleType.FIT_CENTER
        isFocusable = true
        setOnClickListener { showPreview() }
    }
    private val dismiss = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = context.getString(R.string.companion_photo) + "  ×"
        contentDescription = context.getString(R.string.companion_remove, context.getString(R.string.companion_photo))
        isAllCaps = false
        minHeight = context.dp(48)
        setOnClickListener { remove() }
    }

    init {
        id = R.id.companion_photo_chip
        gravity = Gravity.CENTER_VERTICAL
        addView(image, LayoutParams(context.dp(80), context.dp(80)))
        addView(dismiss)
    }

    fun setEditable(editable: Boolean) { dismiss.isEnabled = editable }

    /** A set of stills is a single removable file selection. Each thumbnail previews its own bytes. */
    fun number(index: Int, count: Int) {
        val label = context.getString(R.string.line_video_photo, index, count)
        videoPicture = label
        image.contentDescription = label
        dismiss.text = context.getText(R.string.line_video_drop)
        dismiss.contentDescription = dismiss.text
        dismiss.visibility = if (index == count) VISIBLE else GONE
        addView(android.widget.TextView(context).apply { text = label }, 1)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(photo.width, photo.height) / inSampleSize > context.dp(160)) inSampleSize *= 2
        }
        thumbnail = BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size, options)
        image.setImageBitmap(thumbnail)
    }

    private fun showPreview() {
        if (preview != null || !isAttachedToWindow) return
        // Keep Watch and Stop in the focused Activity. A second window would revoke the live file lease.
        if (videoPicture != null) {
            image.isSelected = !image.isSelected
            val size = if (image.isSelected) context.dp(160) else context.dp(80)
            image.layoutParams = LayoutParams(size, size)
            return
        }
        val bitmap = BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size) ?: return
        val full = ImageView(context).apply {
            id = R.id.companion_photo_preview
            contentDescription = context.getString(R.string.companion_photo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            setImageBitmap(bitmap)
        }
        val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()
        // B45: the v12 look shows the photo in a v12 sheet; the earlier look keeps its dialog.
        val dialog: android.app.Dialog = if (activity != null && BrowserChromePreferences(context).v12Look) {
            v12AlertSheet(activity, context.getString(R.string.companion_photo), view = full,
                positive = context.getString(android.R.string.ok) to {})
        } else {
            AlertDialog.Builder(context).setTitle(R.string.companion_photo).setView(full)
                .setPositiveButton(android.R.string.ok, null).create()
        }
        dialog.setOnDismissListener {
            full.setImageDrawable(null)
            bitmap.recycle()
            if (preview === dialog) preview = null
        }
        preview = dialog
        dialog.show()
    }

    override fun onDetachedFromWindow() {
        preview?.dismiss()
        image.setImageDrawable(null)
        thumbnail?.recycle()
        thumbnail = null
        super.onDetachedFromWindow()
    }
}
