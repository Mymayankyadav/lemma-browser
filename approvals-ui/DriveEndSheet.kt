// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.core.R

object DriveEndSheet {
    // Retain the B50 trailing-lambda call shape; new Personal rows use the explicit overload.
    fun view(context: Context, privateCount: Int, close: () -> Unit,
             openTaskChat: () -> Unit): LinearLayout =
        view(context, privateCount, close, openTaskChat, emptyList())

    fun view(context: Context, privateCount: Int, close: () -> Unit, openTaskChat: () -> Unit,
             personalTabs: List<DriveGroupRow>): LinearLayout =
        LinearLayout(context).apply {
            val tones = DriveTones.of(context)
            val look = DriveProfileTones.private
            orientation = LinearLayout.VERTICAL
            isSaveFromParentEnabled = false
            // Closing Private tabs is a Private page of its own, so the sheet takes the Private ground.
            setBackgroundColor(look.ground)
            setPadding(context.drivePx(22), context.drivePx(24), context.drivePx(22), context.drivePx(22))
            addView(TextView(context).apply {
                text = context.getString(R.string.b50_end_disclosure)
                driveText(look.text, 18.5f, DriveFace.BOLD)
                driveHeading()
            })
            listOf(R.string.b50_end_pages, R.string.b50_end_requests, R.string.b50_end_personal).forEachIndexed { index, line ->
                addView(TextView(context).apply {
                    setText(line)
                    driveText(look.text, 15.5f)
                    gravity = Gravity.CENTER_VERTICAL
                    compoundDrawablePadding = context.drivePx(14)
                    setCompoundDrawablesRelative(context.driveIcon(DriveIcon.CHECK, look.ink, 20), null, null, null)
                }, context.driveBelow(if (index == 0) 16 else 12))
            }
            personalTabs.forEach { tab ->
                addView(personalRow(context, tab, DriveSentenceLook(look.text, look.muted, firstSp = 15.5f,
                    box = DriveTone(look.box, look.ink), boxIcon = DriveIcon.PERSONAL, boxSize = 36f)), context.driveBelow(14))
            }
            var ended = false
            fun finish(open: Boolean) {
                if (ended) return
                ended = true
                close()
                if (open) openTaskChat()
            }
            addView(DriveButton(context).apply {
                text = context.getString(R.string.b50_close_private, privateCount)
                look(tones, DriveButtonKind.PRIVATE)
                setOnClickListener { finish(false) }
            }, context.driveBelow(26))
            addView(DriveButton(context).apply {
                text = context.getString(R.string.b50_open_task_chat)
                look(DriveTone(look.bar, look.text, look.pill), tones)
                setOnClickListener { finish(true) }
            }, context.driveBelow(10))
        }

    fun finished(context: Context, files: List<DriveEndFile>, now: Long, openTaskChat: () -> Unit): LinearLayout =
        finished(context, files, now, openTaskChat, emptyList())

    fun finished(context: Context, files: List<DriveEndFile>, now: Long, openTaskChat: () -> Unit,
                 personalTabs: List<DriveGroupRow>, task: String? = null): LinearLayout =
        LinearLayout(context).apply {
            val tones = DriveTones.of(context)
            orientation = LinearLayout.VERTICAL
            isSaveFromParentEnabled = false
            setBackgroundColor(tones.card)
            setPadding(context.drivePx(20), context.drivePx(22), context.drivePx(20), context.drivePx(22))
            if (task != null) addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = task
                    driveText(tones.text, 21.5f, DriveFace.BOLD)
                    driveHeading()
                })
                addView(TextView(context).apply {
                    text = listOfNotNull(personalTabs.size.takeIf { it > 0 }
                        ?.let { resources.getQuantityString(R.plurals.b59_personal_tabs, it, it) },
                        context.getString(R.string.b59_drive_ended)).joinToString(DRIVE_SEPARATOR).driveDots()
                    driveText(tones.muted, 15f)
                }, context.driveBelow(4))
            }, context.driveBelow(0).apply { bottomMargin = context.drivePx(18) })
            addView(TextView(context).apply {
                text = context.getString(R.string.b50_no_browser_access)
                driveNote(tones.receipt, DriveIcon.CHECK)
                driveText(tones.receipt.ink, 16f, DriveFace.BOLD)
            })
            if (personalTabs.isNotEmpty()) addView(LinearLayout(context).apply {
                driveCardShape(tones.receipt.fill, tones.receipt.line)
                addView(TextView(context).apply {
                    setText(R.string.b50_end_personal)
                    driveText(tones.text, 16f, DriveFace.BOLD)
                })
                personalTabs.forEach { tab ->
                    addView(personalRow(context, tab, DriveSentenceLook(tones.text, tones.muted, gap = 5f,
                        badge = DriveTone(tones.mint.fill, tones.mint.ink), badgeIcon = DriveIcon.PERSONAL)), context.driveBelow(12))
                }
            }, context.driveBelow(14))
            if (task != null && files.any { it.remaining(now) != null }) addView(TextView(context).apply {
                setText(R.string.b59_task_files)
                driveText(tones.text, 18f, DriveFace.BOLD)
                driveHeading()
            }, context.driveBelow(22))
            files.forEach { file ->
                file.remaining(now)?.let { left -> addView(DriveSentenceView(context, DriveSentenceLook(tones.text, tones.muted,
                    box = tones.info, boxIcon = DriveIcon.FILE)).apply { text = "${file.name} · $left" }, context.driveBelow(18)) }
            }
            addView(DriveButton(context).apply {
                text = context.getString(R.string.b50_open_task_chat)
                look(tones, DriveButtonKind.PRIMARY)
                setOnClickListener { openTaskChat() }
            }, context.driveBelow(26))
        }

    private fun personalRow(context: Context, tab: DriveGroupRow, look: DriveSentenceLook) = DriveSentenceView(context, look).apply {
        text = "${tab.badge} · Stays open in Personal · No Drive control"
    }
}
