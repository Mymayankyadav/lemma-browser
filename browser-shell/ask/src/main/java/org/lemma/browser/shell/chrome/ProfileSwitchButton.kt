// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.appcompat.widget.AppCompatImageButton
import org.lemma.browser.shell.R
import org.lemma.browser.shell.profiles.ProfileSwitchHost
import org.lemma.browser.shell.profiles.TabProfileKind

internal fun profileSwitchLabel(kind: TabProfileKind): Int = when (kind) {
    TabProfileKind.PRIVATE -> R.string.b49_switch_from_private
    TabProfileKind.PERSONAL -> R.string.b49_switch_from_personal
}

internal fun requestProfileSwitch(host: ProfileSwitchHost, confirm: (() -> Unit) -> Unit) {
    if (host.hasPendingWork()) confirm(host::switchProfile) else host.switchProfile()
}

internal class ProfileSwitchButton(
    context: Context,
    private val host: ProfileSwitchHost,
    private val currentTab: () -> String?,
) : AppCompatImageButton(context, null, android.R.attr.imageButtonStyle) {
    private var sheet: ProfileSwitchSheet? = null

    init {
        id = R.id.b49_profile_switch
        minimumWidth = context.v12Px(48)
        minimumHeight = context.v12Px(48)
        setPadding(0, 0, 0, 0)
        scaleType = ScaleType.CENTER
        isFocusable = true
        refresh()
        setOnClickListener {
            val activity = context as? Activity ?: return@setOnClickListener
            val identity = currentTab() ?: return@setOnClickListener
            val kind = host.currentProfile()
            if (activity.isFinishing || activity.isDestroyed || sheet != null) return@setOnClickListener
            requestProfileSwitch(host) { proceed ->
                sheet = ProfileSwitchSheet(activity, kind, identity.substringBefore(':').removePrefix("tab-"), {
                    if (currentTab() == identity && host.currentProfile() == kind) proceed()
                }, { sheet = null }).also { it.show() }
            }
        }
    }

    fun refresh() {
        val kind = host.currentProfile()
        val palette = if (kind == TabProfileKind.PRIVATE) V12Tokens.privatePalette(context) else V12Tokens.palette(context)
        val color = if (kind == TabProfileKind.PRIVATE) palette.accent else palette.success
        background = v12SlotBackground(palette)
        setImageDrawable(if (kind == TabProfileKind.PRIVATE)
            V12IconDrawable(context, V12Icon.EYE_OFF, color, context.v12Px(22))
        else ProfilePersonIcon(color, context.v12Px(22)))
        contentDescription = context.getString(profileSwitchLabel(kind))
        tooltipText = contentDescription
        isEnabled = currentTab() != null
    }

    override fun onDetachedFromWindow() {
        sheet?.dismiss()
        sheet = null
        super.onDetachedFromWindow()
    }
}

private class ProfilePersonIcon(color: Int, private val pixels: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
    }
    override fun getIntrinsicWidth() = pixels
    override fun getIntrinsicHeight() = pixels
    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        canvas.drawCircle(12f, 7f, 3.5f, paint)
        canvas.drawArc(4f, 13f, 20f, 25f, 180f, 180f, false, paint)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Required by Drawable")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
