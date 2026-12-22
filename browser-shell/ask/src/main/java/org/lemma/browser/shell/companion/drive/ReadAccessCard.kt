// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import java.time.Instant

object ReadAccessCard {
    internal fun details(card: LinearLayout, request: DecisionRequest) {
        val tones = cardTones(card.context)
        card.fact("Site · ${request.site}", tones)
        card.fact("Access · Read only", tones)
        card.fact("Ends · After 15 minutes or Stop", tones)
        card.words("Uses your Personal profile. Editing, uploads and submission are excluded.", tones.muted)
    }

    fun view(context: Context, request: DecisionRequest, host: DriveTaskHost, snapshot: () -> DriveTaskSnapshot?,
             now: () -> Instant, presses: DecisionPresses): LinearLayout {
        require(request.effect == DecisionEffect.READ_ACCESS && request.tier == DecisionTier.SCREEN_LOCK)
        return DecisionCard.view(context, request, host, snapshot, now, presses)
    }
}
