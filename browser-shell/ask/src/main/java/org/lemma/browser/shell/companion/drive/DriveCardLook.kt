// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.DriveButton
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveFactView
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveRow
import org.lemma.browser.approvals.DriveTone
import org.lemma.browser.approvals.DriveTones
import org.lemma.browser.approvals.driveBadge
import org.lemma.browser.approvals.driveBelow
import org.lemma.browser.approvals.driveBox
import org.lemma.browser.approvals.driveCardShape
import org.lemma.browser.approvals.driveDots
import org.lemma.browser.approvals.driveHeading
import org.lemma.browser.approvals.driveIcon
import org.lemma.browser.approvals.driveNote
import org.lemma.browser.approvals.drivePx
import org.lemma.browser.approvals.driveRule
import org.lemma.browser.approvals.driveText
import org.lemma.browser.shell.chrome.V12Sheet

/*
 * B59: the parts every task card is made of (Drive v7, pages 12 to 16 and 26 to 34). Each call adds one view with the
 * caller's exact words to the card; none of them decides what is shown or what a press does.
 */

internal fun cardTones(context: Context): DriveTones = DriveTones.of(V12Sheet.night(context))

/** A card of the task thread, on the same unsaved, unfilled base as [driveCard]. */
internal fun taskCard(context: Context, tones: DriveTones): LinearLayout = driveCard(context).apply {
    driveCardShape(tones.sand, tones.hairline)
    layoutParams = context.driveBelow(8).apply { bottomMargin = context.drivePx(8) }
}

internal fun ViewGroup.words(value: String, color: Int, sp: Float = 15f, face: DriveFace = DriveFace.BODY, top: Number = 6): TextView =
    TextView(context).apply {
        text = value.driveDots()
        isSaveEnabled = false
        driveText(color, sp, face)
        setLineSpacing(0f, 1.1f)
    }.also { if (this is LinearLayout) addView(it, context.driveBelow(top)) else addView(it) }

internal fun LinearLayout.heading(value: String, tones: DriveTones, sp: Float = 20.5f, top: Number = 10): TextView =
    words(value, tones.text, sp, DriveFace.BOLD, top).apply {
        driveHeading()
        (layoutParams as LinearLayout.LayoutParams).bottomMargin = context.drivePx(5)
    }

/** The small coloured line that says what kind of card this is. */
internal fun TextView.caption(icon: DriveIcon?, color: Int) {
    driveText(color, 13.6f, DriveFace.BOLD)
    letterSpacing = 0.02f
    gravity = Gravity.CENTER_VERTICAL
    compoundDrawablePadding = context.drivePx(12)
    setCompoundDrawablesRelative(icon?.let { context.driveIcon(it, color, 21) }, null, null, null)
}

/** "File · transcript.pdf · version 1": the label at the start, the value bold at the end; see [DriveFactView]. */
internal fun LinearLayout.fact(value: String, tones: DriveTones, label: String? = null): DriveFactView =
    DriveFactView(context, tones).apply {
        lead = label
        text = value
        isSaveEnabled = false
    }.also { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }

internal fun LinearLayout.badge(value: String, tone: DriveTone): TextView = TextView(context).apply {
    text = value
    isSaveEnabled = false
    driveBadge(tone)
}.also { addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }

internal fun LinearLayout.note(value: String, tone: DriveTone, icon: DriveIcon?): TextView = TextView(context).apply {
    text = value
    isSaveEnabled = false
    driveNote(tone, icon)
}.also { addView(it, context.driveBelow(12)) }

internal fun LinearLayout.rule(tones: DriveTones) {
    addView(context.driveRule(tones.hairline).apply {
        layoutParams = context.driveBelow(10, maxOf(1, context.drivePx(1))).apply { bottomMargin = context.drivePx(4) }
    })
}

/** A card's own list of actions; a click empties it, so every control in it goes at once. */
internal fun LinearLayout.actionList(): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    isSaveFromParentEnabled = false
}.also { addView(it, context.driveBelow(0)) }

internal fun LinearLayout.actionRow(kind: DriveRow.Kind = DriveRow.Kind.LEAD): DriveRow = DriveRow(context, kind)
    .apply { isSaveFromParentEnabled = false }.also { addView(it, context.driveBelow(14)) }

internal fun ViewGroup.press(value: String, tones: DriveTones, kind: DriveButtonKind, icon: DriveIcon? = null, run: () -> Unit): DriveButton =
    DriveButton(context).apply {
        text = value
        look(tones, kind, icon)
        isSaveEnabled = false
        setOnClickListener { run() }
    }.also { if (this is LinearLayout) addView(it, context.driveBelow(if (kind == DriveButtonKind.QUIET) 2 else 10)) else addView(it) }

/** An icon box at the start of one or two lines: a finished step, a worker, a file. */
internal fun LinearLayout.boxed(icon: DriveIcon, tone: DriveTone, size: Number = 38, top: Number = 12, lines: LinearLayout.() -> Unit) {
    addView(LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        isSaveFromParentEnabled = false
        addView(context.driveBox(icon, tone, size, size.toFloat() * 0.55f), LinearLayout.LayoutParams(context.drivePx(size), context.drivePx(size))
            .apply { marginEnd = context.drivePx(13) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isSaveFromParentEnabled = false
            lines()
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }, context.driveBelow(top))
}
