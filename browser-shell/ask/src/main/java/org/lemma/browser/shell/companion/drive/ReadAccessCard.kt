// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import java.time.Instant

object ReadAccessCard {
    internal fun details(card: LinearLayout, request: DecisionRequest) {
        card.line("Site · ${request.site}")
        card.line("Access · Read only")
        card.line("Ends · After 15 minutes or Stop")
        card.line("Uses your Personal profile. Editing, uploads and submission are excluded.")
    }

    fun view(context: Context, request: DecisionRequest, host: DriveTaskHost, snapshot: () -> DriveTaskSnapshot?,
             now: () -> Instant, presses: DecisionPresses): LinearLayout {
        require(request.effect == DecisionEffect.READ_ACCESS && request.tier == DecisionTier.SCREEN_LOCK)
        return DecisionCard.view(context, request, host, snapshot, now, presses)
    }
}
