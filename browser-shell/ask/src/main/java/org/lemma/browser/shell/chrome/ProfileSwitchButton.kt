// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import androidx.appcompat.widget.AppCompatImageButton
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveProfileTones
import org.lemma.browser.approvals.driveGlyph
import org.lemma.browser.approvals.driveShape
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
        val privateMode = kind == TabProfileKind.PRIVATE
        // The colours of the frames' switch: a lavender or mint tile, 40 in a 48 target.
        val tone = (if (privateMode) DriveProfileTones.private else DriveProfileTones.personal(V12Sheet.night(context))).solid
        val inset = context.v12Px(4)
        fun tile(fill: Int) = InsetDrawable(context.driveShape(fill, 12), inset, inset, inset, inset)
        background = RippleDrawable(ColorStateList.valueOf((tone.ink and 0x00FFFFFF) or 0x2E000000), tile(tone.fill), tile(-1))
        setPadding(0, 0, 0, 0)
        setImageDrawable(context.driveGlyph(if (privateMode) DriveIcon.PRIVATE else DriveIcon.PERSONAL, tone.ink, 24))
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
