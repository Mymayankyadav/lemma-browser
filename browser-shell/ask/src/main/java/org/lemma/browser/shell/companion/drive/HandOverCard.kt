// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.approvals.DriveStepProgress
import org.lemma.browser.approvals.look.LineLoops
import org.lemma.browser.approvals.look.LineLoopsDrawable
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.shell.R
import org.lemma.browser.shell.profiles.TabProfileKind

object HandOverCard {
    /** Only a final step on the current Personal task can reserve the last part for the Owner. */
    internal fun lastPart(view: DriveTaskSnapshot, event: DriveTaskEvent.HandOver, step: DriveStepProgress?): Int? {
        val scope = event.scope
        if (step == null || step.step != step.total || view.sessionRef.isNullOrBlank() ||
            scope.sessionRef != view.sessionRef || scope.task != view.task || scope.transient ||
            scope.generation?.let { it != view.generation } == true) return null
        val tab = view.liveTabs.lastOrNull()?.takeIf { it.profile == TabProfileKind.PERSONAL } ?: return null
        if (scope.tabRef != null && (scope.tabRef != tab.ref || scope.profile != tab.profile ||
            scope.tabVersion?.let { it != tab.version } == true)) return null
        if (view.events.singleOrNull { it.scope.sequence >= scope.sequence } != event) return null
        return step.total
    }

    fun view(context: Context, event: DriveTaskEvent.HandOver, current: () -> Boolean, stop: () -> Unit,
             takeOver: (() -> Unit)?): LinearLayout = content(context, event, current, stop, takeOver)

    /** When embedded, the fixed task header already owns the same Stop. */
    internal fun content(context: Context, event: DriveTaskEvent.HandOver, current: () -> Boolean,
                         stop: (() -> Unit)?, takeOver: (() -> Unit)?, lastPart: Int? = null): LinearLayout = driveCard(context).apply {
        line("Draft saved", true)
        line("Ready for you", true)
        if (lastPart != null) {
            val ink = LineWords.seaWords.of(context)
            val gold = LineWords.gold.of(context)
            val loops = LineLoops.ready(if (lastPart > 6) 2 else lastPart)
            addView(ImageView(context).apply {
                setImageDrawable(LineLoopsDrawable(loops, resources.displayMetrics.density, ink, ink, ink, gold))
                adjustViewBounds = true
                maxHeight = context.lineDp(92)
                importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            line(context.getString(R.string.line_task_last_part, lastPart - 1, lastPart), true)
        }
        event.checklist.forEach { line(it) }
        line(event.detail)
        line("Your turn to check the declaration, submit and handle any fee.")
        if (stop != null) control("Stop") { if (current()) stop() }
        if (takeOver != null) {
            val words = if (lastPart != null && event.scope.tabRef != null)
                context.getString(R.string.line_task_open_form) else "Take over"
            control(words) { if (current()) takeOver() }
        }
    }
}
