// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import java.util.UUID

/** Never change a live profile's version speculatively. Only the new blank receives version + 1. */
internal class SwitchAttempt(
    private val profile: TabProfile,
    private val revision: Long,
    private val address: String?,
) {
    val origin = TabTransferOrigin.switch(profile)
    fun current(live: TabProfile, navigation: Long, location: String?): Boolean =
        live == profile && navigation == revision && location == address
}

internal typealias SwitchSettlement = (published: Boolean) -> Unit
internal data class SwitchAdmission(val id: String, val expiresAtElapsed: Long)
internal typealias HoldSource = (admission: SwitchAdmission?) -> SwitchSettlement?
internal typealias PublishHome = (accepted: Boolean) -> Boolean
internal typealias SwitchVote = (settle: SwitchSettlement?) -> Unit

/** A Binder reply wins before its UI work runs. A queued disconnect cannot reverse that reply. */
internal class SwitchReply<T>(private var pending: T?) {
    @Synchronized fun take(): T? = pending.also { pending = null }
}

/** The source holds the original off-tray until the destination actually publishes the blank. */
internal class SwitchSource(private val deadline: Long, private var hold: HoldSource?) {
    private val admission = SwitchAdmission(UUID.randomUUID().toString(), deadline)

    fun decide(ready: Boolean, now: Long): SwitchSettlement? {
        val action = hold ?: return null
        hold = null
        val finish = action(admission.takeIf { ready && now < deadline }) ?: return null
        var settled = false
        return { published ->
            if (!settled) {
                settled = true
                finish(published)
            }
        }
    }
}

/** A claim never extends the sender's deadline. Staging reserves a blank without assigning the old ref. */
internal class SwitchDestination(
    private val deadline: Long,
    private val now: () -> Long,
    private val sourceAlive: () -> Boolean = { true },
    private val report: (SwitchVote?) -> Boolean,
) {
    private var used = false

    fun isCurrent(): Boolean = now() < deadline && sourceAlive()

    fun admit(stage: (deadline: Long) -> PublishHome?): Boolean {
        if (used) return false
        used = true
        val publish = if (isCurrent()) stage(deadline) else null
        if (publish == null || !isCurrent()) {
            publish?.invoke(false)
            report(null)
            return false
        }
        var settled = false
        fun finish(receipt: SwitchSettlement?) {
            if (settled) return
            settled = true
            // A late vote rolls the reserved blank back. Once published, a slow final
            // receipt can only confirm publication, never resurrect the original.
            val accepted = receipt != null && isCurrent()
            val published = publish(accepted)
            receipt?.invoke(accepted && published)
        }
        if (report(::finish)) return true
        finish(null)
        return false
    }
}
