// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.approvals.look.Assistant
import java.time.Instant

/** A call follows the signed-in owner. A code still belongs to exactly one group. */
internal fun CompanionCallStatus?.presence(group: CompanionPresence?): CompanionPresence? = when (this?.phase) {
    CompanionCallPhase.WAITING -> CompanionPresence.Waiting
    CompanionCallPhase.JOINED -> CompanionPresence.Joined(checkNotNull(joined))
    CompanionCallPhase.NOBODY -> CompanionPresence.Nobody
    CompanionCallPhase.LEFT -> CompanionPresence.Left
    else -> group
}

/** Display only. Page reads still need the group's exact unexpired attachment. */
internal fun lineRecipient(
    presence: CompanionPresence?, now: Instant, personal: Boolean, visible: Boolean, eligible: Boolean,
): Assistant? {
    if (!personal || !visible || !eligible) return null
    if (presence is CompanionPresence.Joined) return presence.assistant
    val live = (presence as? CompanionPresence.Listening)?.attachment ?: return null
    return live.assistant.takeIf { live.expiresAt > now }
}
