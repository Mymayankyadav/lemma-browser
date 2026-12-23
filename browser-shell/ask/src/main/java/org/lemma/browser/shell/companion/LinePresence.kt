// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.approvals.look.Assistant
import java.time.Instant

/** A name is only meaningful for a live, authorized attachment to this personal group. */
internal fun lineRecipient(
    presence: CompanionPresence?, now: Instant, personal: Boolean, visible: Boolean, eligible: Boolean,
): Assistant? {
    if (!personal || !visible || !eligible) return null
    val live = (presence as? CompanionPresence.Listening)?.attachment ?: return null
    return live.assistant.takeIf { live.expiresAt > now }
}
