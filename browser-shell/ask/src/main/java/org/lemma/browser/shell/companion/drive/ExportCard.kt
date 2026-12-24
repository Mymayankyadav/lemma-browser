// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import java.time.Instant

object ExportCard {
    internal fun details(card: LinearLayout, request: DecisionRequest) {
        card.line("File · ${request.file.orEmpty()} · version ${request.fileVersion}")
        card.line("Destination · Task workspace")
        card.line("Expires · In 24 hours")
        card.line("Chat access · None granted")
        card.line("This copy survives closing tab ${request.tabRef.removePrefix("t")}. The page and private chat will not be saved.")
    }

    fun view(context: Context, request: DecisionRequest, host: DriveTaskHost, snapshot: () -> DriveTaskSnapshot?,
             now: () -> Instant, presses: DecisionPresses, useHere: () -> Unit): LinearLayout {
        require(request.effect == DecisionEffect.EXPORT && request.tier == DecisionTier.SCREEN_LOCK)
        return DecisionCard.view(context, request, host, snapshot, now, presses, useHere = useHere)
    }
}
