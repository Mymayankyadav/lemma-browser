// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.DriveButton
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveIconButton
import org.lemma.browser.approvals.DriveRow
import org.lemma.browser.approvals.DriveTone
import org.lemma.browser.approvals.DriveTones
import org.lemma.browser.approvals.driveBelow
import org.lemma.browser.approvals.driveIcon
import org.lemma.browser.approvals.drivePx
import org.lemma.browser.approvals.driveRule
import org.lemma.browser.approvals.driveShape
import org.lemma.browser.approvals.driveText

/*
 * B59: the task thread as the frames draw it (Drive v7, pages 12 and 24). Only drawing: DriveThread decides who may read
 * a message, who receives a reply and when a control works.
 */

/** Each role keeps one icon in the thread, in the picker and in the list of participants. */
internal fun roleIcon(role: ParticipantRole): DriveIcon = when (role) {
    ParticipantRole.MAIN, ParticipantRole.WORKER -> DriveIcon.SPARK
    ParticipantRole.REVIEWER -> DriveIcon.CHECK
    ParticipantRole.WORKSPACE -> DriveIcon.FILE
    ParticipantRole.SECURITY -> DriveIcon.LOCK
}

internal fun DriveTones.role(role: ParticipantRole): DriveTone = when (role) {
    ParticipantRole.MAIN -> DriveTone(berry.fill, berry.ink)
    ParticipantRole.WORKER -> DriveTone(violet.fill, violet.ink)
    ParticipantRole.REVIEWER -> DriveTone(receipt.fill, receipt.ink)
    ParticipantRole.WORKSPACE -> DriveTone(sunken, muted)
    ParticipantRole.SECURITY -> info
}

private val MENTION = Regex("(?<![\\p{L}\\p{N}_.])@[\\p{L}\\p{N}_-]+")

/** The same characters, with a mention in the accent colour. It is only a colour: a mention in a text routes nothing. */
private fun mentions(text: String, ink: Int): CharSequence = SpannableString(text).apply {
    MENTION.findAll(text).forEach {
        setSpan(ForegroundColorSpan(ink), it.range.first, it.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(TypefaceSpan("sans-serif-medium"), it.range.first, it.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

/** One message: the owner's in a berry bubble at the end, everyone else's beside the icon of their role. */
internal fun LinearLayout.message(author: String, role: ParticipantRole?, said: String) {
    val tones = cardTones(context)
    if (role == null) {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveFromParentEnabled = false
            background = context.driveShape(tones.berry.fill, 18)
            setPadding(context.drivePx(18), context.drivePx(12), context.drivePx(18), context.drivePx(14))
            words(author, tones.berry.ink, 15.5f, DriveFace.BOLD, 0)
            words(said, tones.text, 16f, top = 2).text = mentions(said, tones.berry.ink)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.END
            topMargin = context.drivePx(12)
            bottomMargin = context.drivePx(4)
            marginStart = context.drivePx(56)
        })
        return
    }
    val tone = tones.role(role)
    addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isSaveFromParentEnabled = false
        boxed(roleIcon(role), tone, 32, 0) {
            addView(DriveRow(context, DriveRow.Kind.LEAD, 8).apply {
                isSaveFromParentEnabled = false
                words(author, tones.text, 16f, DriveFace.BOLD, 0)
                if (role.label != author) words(role.label, tones.muted, 14.5f, top = 0).gravity = Gravity.BOTTOM
            }, context.driveBelow(0))
        }
        words(said, tones.text, 16f, top = 2).apply {
            text = mentions(said, tones.berry.ink)
            (layoutParams as LinearLayout.LayoutParams).marginStart = context.drivePx(45)
        }
    }, context.driveBelow(12).apply { bottomMargin = context.drivePx(6) })
}

/** A text field on the sand ground of the frames; the caller decides what may be typed and when. */
internal fun EditText.taskField(tones: DriveTones, radius: Int) {
    driveText(tones.text, 16f)
    setHintTextColor(tones.muted)
    background = context.driveShape(tones.sand, radius, tones.border)
    minHeight = context.drivePx(48)
    setPaddingRelative(context.drivePx(17), context.drivePx(11), context.drivePx(17), context.drivePx(11))
}

/** The line that says who receives a reply, over the field with its mention and send controls. */
internal class TaskComposer(context: Context, mention: () -> Unit, send: () -> Unit, participants: () -> Unit) {
    private val tones = cardTones(context)
    val view: LinearLayout = driveCard(context).apply { setPadding(0, 0, 0, context.drivePx(8)) }
    val destinations: TextView
    val input: EditText
    val mention: DriveIconButton
    val send: DriveIconButton

    init {
        view.addView(context.driveRule(tones.hairline))
        val row = DriveRow(context, DriveRow.Kind.SPREAD, 6).apply { isSaveFromParentEnabled = false }
        view.addView(row, context.driveBelow(2))
        destinations = row.words("", tones.muted, 14.5f, top = 0).apply {
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = context.drivePx(9)
            setCompoundDrawablesRelative(context.driveIcon(DriveIcon.PERSONAL, tones.muted, 18), null, null, null)
        }
        row.press("Participants", tones, DriveButtonKind.QUIET) { participants() }.compact()
        input = EditText(context).apply {
            hint = "Message task"
            isSaveEnabled = false
            maxLines = 5
            taskField(tones, 24)
        }
        fun round(name: String, icon: DriveIcon, tint: Int, fill: Int, run: () -> Unit) =
            DriveIconButton(context, icon, tint, 20, fill).apply {
                text = name
                isSaveEnabled = false
                setOnClickListener { run() }
            }
        this.mention = round("@", DriveIcon.MENTION, tones.muted, tones.sunken, mention)
        this.send = round("Send", DriveIcon.SEND, tones.onAccent, tones.accent, send)
        view.addView(LinearLayout(context).apply {
            gravity = Gravity.BOTTOM
            isSaveFromParentEnabled = false
            addView(this@TaskComposer.mention, LinearLayout.LayoutParams(context.drivePx(48), context.drivePx(48)))
            addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = context.drivePx(4)
                marginEnd = context.drivePx(4)
            })
            addView(this@TaskComposer.send, LinearLayout.LayoutParams(context.drivePx(48), context.drivePx(48)))
        }, context.driveBelow(2))
    }
}

/** A quiet control beside a line of text. */
internal fun DriveButton.compact() {
    textSize = 14.5f
    setPadding(context.drivePx(10), context.drivePx(6), context.drivePx(10), context.drivePx(6))
}

/** One person of the task: the icon of the role beside the label that the picker shows too. */
internal fun LinearLayout.person(participant: DriveParticipant): TextView {
    val tones = cardTones(context)
    lateinit var name: TextView
    if (childCount > 0) rule(tones)
    boxed(roleIcon(participant.role), tones.role(participant.role), 36, if (childCount == 0) 4 else 12) {
        name = words(RolePicker.label(participant), tones.text, 16f, DriveFace.BOLD, 0)
    }
    return name
}
