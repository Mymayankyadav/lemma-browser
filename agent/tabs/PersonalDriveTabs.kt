// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.httpsDriveOrigin
import org.lemma.browser.rules.Origin

/**
 * In-memory, site-specific B52 read grants. Only the native screen-lock result can create one.
 * A changed tab version, origin, expired clock or Stop revokes the capability.
 */
internal class PersonalDriveTabs(
    private val tabs: DriveTabs,
    private val nowMillis: () -> Long,
) {
    private data class Key(val binding: DriveTabBinding, val origin: Origin)
    private data class Grant(val serial: Long, val expiresAt: Long)
    private var serial = 0L
    private val grants = mutableMapOf<Key, Grant>()

    /** One immutable authority for a read through final publication. A child expiring changes this value. */
    data class Scope(
        val top: Origin, val origins: List<String>, val revision: Long, val expiresAt: Long,
    )

    fun scope(binding: DriveTabBinding, top: Origin): Scope? {
        if (stopped || binding.profile != DriveTabProfile.PERSONAL ||
            tabs.identity(binding.tabRef)?.binding != binding) return null
        val now = nowMillis()
        val live = grants.filter { (key, grant) -> key.binding == binding && grant.expiresAt > now }
        if (Key(binding, top) !in live) return null
        return Scope(top, live.keys.map { it.origin.value }.sorted(), live.values.maxOf { it.serial },
            live.values.minOf { it.expiresAt })
    }

    private var stopped = false

    fun allowAfterScreenLock(binding: DriveTabBinding, site: Origin, verified: Boolean): Boolean {
        if (stopped || !verified || binding.profile != DriveTabProfile.PERSONAL ||
            tabs.identity(binding.tabRef)?.binding != binding) return false
        grants[Key(binding, site)] = Grant(++serial, Math.addExact(nowMillis(), READ_MILLIS))
        return true
    }

    /** Check the live site and exact current profile version on every read, not a cached rule. */
    fun permitsRead(binding: DriveTabBinding, site: Origin): Boolean =
        binding.profile == DriveTabProfile.PERSONAL &&
            tabs.identity(binding.tabRef)?.binding == binding &&
            (grants[Key(binding, site)]?.let { it.expiresAt > nowMillis() } == true)

    fun revokeTab(ref: String) { grants.keys.removeAll { it.binding.tabRef == ref } }
    fun stop() {
        stopped = true
        grants.clear()
    }

    companion object { const val READ_MILLIS = 15 * 60 * 1000L }
}

/** Applies before classification, including branches that handle a step without invoking the base policy. */
internal class PersonalReadGate(
    private val bindingFor: (String) -> DriveTabBinding?,
    private val allowed: (DriveTabBinding, Origin) -> Boolean,
    private val readNeeded: (DriveTabBinding, Origin) -> Unit,
) {
    fun allows(context: StepContext): Boolean {
        val step = context.step
        val binding = if (step is DriveStep.OpenTab) {
            // Guards use the prospective child ref. Read authority stays with the prepared page.
            val source = context.openSource ?: return false
            if (source.tabRef == context.tabId || bindingFor(source.tabRef) != source) return false
            if (step.sourceKind == DriveOpenSource.STANDALONE) {
                if (step.openerRef != null || step.openerVersion != null) return false
            } else if (step.openerRef != source.tabRef || step.openerVersion != source.tabVersion) return false
            source
        } else {
            bindingFor(context.tabId)?.takeIf { it.tabRef == context.tabId } ?: return false
        }
        if (binding.profile == DriveTabProfile.PRIVATE) return true
        val page = context.page.httpsDriveOrigin() ?: return false
        if (!allowed(binding, page)) {
            if (context.step.kind == StepKind.READ_MAP) readNeeded(binding, page)
            return false
        }
        // A grant for the top-level site cannot authorize a different frame.
        return listOfNotNull(context.target?.frameOrigin, context.frameOrigin).all { raw ->
            val frame = Origin.parse(raw) ?: return@all false
            frame == page || allowed(binding, frame)
        }
    }

    fun protect(policy: DrivePolicy) = DrivePolicy { context ->
        if (allows(context)) policy.evaluate(context) else StepPermission.Block
    }
}

/** Defer UI until policy returns. Only one completion of the native challenge can issue this grant. */
internal fun requestPersonalRead(
    scheduler: DriveScheduler, site: Origin, verify: ((String, () -> Unit) -> Unit)?,
    current: () -> Boolean, show: (String, (() -> Unit)?) -> Unit,
    takeOver: () -> Unit, grant: () -> Unit,
) {
    scheduler.after(0) {
        if (!current()) return@after
        var started = false
        var completed = false
        val unlock: (() -> Unit)? = verify?.let { authenticate ->
            {
                if (!started && current()) {
                    started = true
                    takeOver()
                    if (current()) authenticate(site.value) {
                        scheduler.dispatch {
                            if (completed) return@dispatch
                            completed = true
                            if (current()) grant()
                        }
                    }
                }
            }
        }
        show(site.value, unlock)
    }
}
