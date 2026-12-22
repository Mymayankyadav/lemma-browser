// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.agent.tabs.requestPersonalRead
import org.lemma.browser.rules.Origin

/** B52: native owner-only sheets; their callbacks come from the kit host, never a page or Claude. */
object PersonalDriveNotice {
    fun switchSheet(context: Context, from: DriveTabProfile, pendingRequest: Boolean,
                    stay: () -> Unit, switch: () -> Unit): LinearLayout = LinearLayout(context).apply {
        val tones = sheet()
        val to = if (from == DriveTabProfile.PERSONAL) "Private" else "Personal"
        val target = if (from == DriveTabProfile.PERSONAL) tones.violet else tones.mint
        addView(TextView(context).apply {
            text = "Switch this Drive tab to $to?"
            driveText(tones.text, 21f, DriveFace.BOLD)
            driveHeading()
        })
        addView(TextView(context).apply {
            text = "The current page closes. A fresh blank page opens in the same tab. " +
                "Switching profiles does not give Claude permission to read or act."
            driveText(tones.muted, 15.5f)
            setLineSpacing(0f, 1.12f)
        }, context.driveBelow(8))
        if (pendingRequest) addView(TextView(context).apply {
            text = "Cancel the pending upload request."
            driveNote(DriveTone(target.fill, target.ink), DriveIcon.CLOSE)
        }, context.driveBelow(16))
        var decided = false
        fun choose(action: () -> Unit) {
            if (decided) return
            decided = true
            action()
        }
        addView(DriveRow(context, DriveRow.Kind.LEAD).apply {
            addView(DriveButton(context).apply {
                text = "Stay"
                look(tones, DriveButtonKind.OUTLINED)
                setOnClickListener { choose(stay) }
            })
            addView(DriveButton(context).apply {
                text = "Switch"
                look(tones, DriveButtonKind.PRIMARY)
                setOnClickListener { choose(switch) }
            })
        }, context.driveBelow(20))
    }

    private fun LinearLayout.sheet(): DriveTones = DriveTones.of(context).also { tones ->
        orientation = LinearLayout.VERTICAL
        isSaveFromParentEnabled = false
        setBackgroundColor(tones.card)
        setPadding(context.drivePx(22), context.drivePx(22), context.drivePx(22), context.drivePx(20))
    }

    /** Both seats defer the prompt until the denied read has returned. The host owns screen lock. */
    internal fun requestRead(
        view: DriveChrome, browser: GeckoDriveBrowser, scheduler: DriveScheduler, binding: DriveTabBinding,
        site: Origin, verify: ((String, () -> Unit) -> Unit)?, active: () -> Boolean, takeOver: () -> Unit,
    ) {
        requestPersonalRead(scheduler, site, verify, current = {
            active() && browser.currentTabBinding() == binding && browser.currentPersonalSite() == site &&
                !browser.personalReadAllowed(binding, site)
        }, show = view::showPersonalReadAccess, takeOver = {
            view.dismissSheet()
            takeOver()
        }, grant = { browser.allowPersonalReadAfterScreenLock(binding, site, verified = true) })
    }

    fun readAccess(context: Context, site: String, stay: () -> Unit,
                   unlock: (() -> Unit)?): LinearLayout = LinearLayout(context).apply {
        val tones = sheet()
        fun row(value: String, icon: DriveIcon, top: Int) = addView(TextView(context).apply {
            text = value
            driveText(tones.text, 15f, DriveFace.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = context.drivePx(13)
            setCompoundDrawablesRelative(context.driveIcon(icon, tones.muted, 18), null, null, null)
        }, context.driveBelow(top))
        addView(TextView(context).apply {
            text = "Allow read access first"
            driveText(tones.berry.ink, 13.6f, DriveFace.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = context.drivePx(12)
            setCompoundDrawablesRelative(context.driveIcon(DriveIcon.LOCK, tones.berry.ink, 21), null, null, null)
        })
        addView(TextView(context).apply {
            text = "Read your application?"
            driveText(tones.text, 21f, DriveFace.BOLD)
            driveHeading()
        }, context.driveBelow(8))
        addView(DriveFactView(context, tones).apply { text = "Site · $site" }, context.driveBelow(6))
        row("Read only", DriveIcon.CHECK, 6)
        row("After 15 minutes or Stop", DriveIcon.CLOCK, 10)
        addView(TextView(context).apply {
            text = "Uses your Personal profile. Editing, uploads and submission are excluded."
            driveText(tones.muted, 15f)
            setLineSpacing(0f, 1.1f)
        }, context.driveBelow(12))
        addView(TextView(context).apply {
            text = "Screen lock required"
            driveNote(DriveTone(tones.sunken, tones.muted), DriveIcon.LOCK)
        }, context.driveBelow(14))
        var decided = false
        fun choose(action: () -> Unit) {
            if (decided) return
            decided = true
            action()
        }
        addView(DriveRow(context, DriveRow.Kind.LEAD).apply {
            addView(DriveButton(context).apply {
                text = "Deny"
                look(tones, DriveButtonKind.OUTLINED)
                setOnClickListener { choose(stay) }
            })
            addView(DriveButton(context).apply {
                text = "Unlock to allow read"
                look(tones, DriveButtonKind.PRIMARY, DriveIcon.LOCK)
                isEnabled = unlock != null
                setOnClickListener { unlock?.let(::choose) }
            })
        }, context.driveBelow(18))
    }
}
