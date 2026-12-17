// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
internal typealias RequestCommit = (ready: Boolean) -> Boolean
internal typealias PublishHome = (commit: (() -> Boolean)?) -> Boolean
internal typealias SwitchVote = (request: RequestCommit?) -> Unit

/** A Binder reply wins before its UI work runs. A queued disconnect cannot reverse that reply. */
internal class SwitchReply<T>(private var pending: T?) {
    @Synchronized fun take(): T? = pending.also { pending = null }
}

/** One process owner per admitted switch. Only the decision runs off the UI thread. */
internal class PendingAdmission(
    val admission: SwitchAdmission,
    settle: SwitchSettlement,
    private val now: () -> Long,
    private val post: (Runnable) -> Unit,
    private val cancel: (Runnable) -> Unit,
) {
    private val pending = SwitchReply(Unit)
    private val timeout = Runnable { take(false) }
    // The owner stays registered through queued cleanup. A recreated tray replaces the
    // callback on the UI thread, even if the decision has already won on a Binder thread.
    private var sink: SwitchSettlement? = settle
    private var host: Any? = null

    fun start(schedule: (Runnable, Long) -> Boolean): Boolean {
        check(live.putIfAbsent(admission.id, this) == null)
        val remaining = admission.expiresAtElapsed - now()
        if (remaining > 0 && schedule(timeout, remaining)) return true
        take(false)
        return false
    }

    fun attach(current: Any, settle: SwitchSettlement) {
        host = current
        sink = settle
    }

    fun detach(current: Any, fallback: SwitchSettlement) {
        if (host != null && host !== current) return
        host = current
        sink = fallback
    }

    /** A closing Private tray or popup has no persisted row or replacement host. */
    fun releasePage() {
        if (host != null) return
        sink = {}
        take(false)
    }

    /** No storage, Activity or UI work in the synchronous reply. Death and expiry share this take. */
    fun take(commit: Boolean): Boolean {
        if (pending.take() == null) return false
        val yes = commit && now() < admission.expiresAtElapsed
        post(Runnable {
            cancel(timeout)
            val finish = checkNotNull(sink)
            try {
                finish(yes)
            } finally {
                sink = null
                host = null
                live.remove(admission.id, this)
            }
        })
        return yes
    }

    companion object {
        private val live = ConcurrentHashMap<String, PendingAdmission>()
        fun find(id: String): PendingAdmission? = live[id]
    }
}

/** The source holds the original off-tray until the commit request, death or deadline wins. */
internal class SwitchSource(private val deadline: Long, private var hold: HoldSource?) {
    val admission = SwitchAdmission(UUID.randomUUID().toString(), deadline)

    fun decide(ready: Boolean, now: Long): SwitchSettlement? {
        val action = hold ?: return null
        hold = null
        val finish = action(admission.takeIf { ready && now < deadline }) ?: return null
        val once = SwitchReply(finish)
        return { published -> once.take()?.invoke(published) }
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
            publish?.invoke(null)
            report(null)
            return false
        }
        var settled = false
        fun finish(request: RequestCommit?) {
            if (settled) return
            settled = true
            val decision = SwitchReply(request)
            try {
                // Publication calls this after every fallible local preparation and immediately
                // before making the reserved home live. A rejected preparation declines the vote.
                val commit: (() -> Boolean)? = if (request == null || !isCurrent()) null else {
                    { isCurrent() && decision.take()?.invoke(true) == true }
                }
                publish(commit)
            } finally {
                decision.take()?.invoke(false)
            }
        }
        if (report(::finish)) return true
        finish(null)
        return false
    }
}
