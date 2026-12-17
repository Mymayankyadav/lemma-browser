// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.DriveScheduler
import java.util.UUID

enum class DriveTabProfile(val wireName: String) { PERSONAL("personal"), PRIVATE("private") }
enum class DriveOpenSource(val wireName: String) { STANDALONE("standalone"), LINK("link"), POPUP("popup") }

data class DriveTabBinding(val tabRef: String, val tabVersion: Long, val profile: DriveTabProfile)
data class DriveTabSwitch(val before: DriveTabIdentity, val after: DriveTabIdentity, val retiredContext: String?)

data class DriveTabIdentity(
    val binding: DriveTabBinding,
    val contextId: String,
    val openerRef: String? = null,
    val openerVersion: Long? = null,
)

/** UI-thread owned identity registry; contexts outlive their opener until the last child closes. */
internal class DriveTabs(private val newContext: () -> String = { "lemma-drive-${UUID.randomUUID()}" }) {
    private val live = linkedMapOf<String, DriveTabIdentity>()
    private val physical = mutableMapOf<String, String>()
    var selected: String? = null
        private set

    fun identity(ref: String): DriveTabIdentity? = live[ref]
    fun contexts(): Set<String> = physical.values.filterTo(mutableSetOf()) { it != DriveTabRules.PERSONAL_CONTEXT }
    fun binding(): DriveTabBinding? = selected?.let(live::get)?.binding
    /** Check a proposed open without allocating a context or registering a session. */
    fun openRefusal(source: DriveOpenSource, opener: String?, version: Long?): String? =
        (DriveTabRules.resolve(source, opener, version, live.values, freshContext = "")
            as? DriveTabRules.Resolution.Reject)?.code

    fun open(ref: String, source: DriveOpenSource, opener: String?, version: Long?): DriveTabIdentity? =
        register(ref, source, opener, version, null)

    /** Only a native long press can request this distinct, signed-in tab. */
    fun openOwnerPersonal(ref: String, origin: DriveTabBinding): DriveTabIdentity? {
        if (origin.profile != DriveTabProfile.PRIVATE || identity(origin.tabRef)?.binding != origin) return null
        return register(ref, null, origin.tabRef, origin.tabVersion, DriveTabProfile.PERSONAL)
    }

    private fun register(ref: String, source: DriveOpenSource?, opener: String?, version: Long?,
                         overrideProfile: DriveTabProfile?): DriveTabIdentity? {
        if (ref in live || ref in physical) return null
        val fresh = if (source == DriveOpenSource.STANDALONE) newContext() else ""
        val resolved = DriveTabRules.resolve(source, opener, version, live.values, fresh, overrideProfile)
            as? DriveTabRules.Resolution.Open
            ?: return null
        val context = resolved.context
        if (source == DriveOpenSource.STANDALONE && context in physical.values) return null
        return DriveTabIdentity(DriveTabBinding(ref, 1L, resolved.profile), context, opener, version).also {
            live[ref] = it
            physical[ref] = context
        }
    }

    /**
     * Native Owner action only. Never represented as a DriveStep. The caller must pause and
     * cancel in-flight requests before replacing the GeckoSession with a blank document.
     */
    fun switchOwner(ref: String, target: DriveTabProfile): DriveTabSwitch? {
        val old = live[ref] ?: return null
        if (old.binding.profile == target) return null
        val context = if (target == DriveTabProfile.PERSONAL) DriveTabRules.PERSONAL_CONTEXT else newContext()
        if (context != DriveTabRules.PERSONAL_CONTEXT && context in physical.values) return null
        val updated = old.copy(
            binding = old.binding.copy(tabVersion = Math.addExact(old.binding.tabVersion, 1L), profile = target),
            contextId = context, openerRef = null, openerVersion = null,
        )
        live[ref] = updated
        physical[ref] = context
        val retired = old.contextId.takeIf { it != DriveTabRules.PERSONAL_CONTEXT && it !in physical.values }
        return DriveTabSwitch(old, updated, retired)
    }

    fun replace(ref: String) {
        val tab = live[ref] ?: return
        live[ref] = tab.copy(binding = tab.binding.copy(tabVersion = Math.addExact(tab.binding.tabVersion, 1L)))
    }

    fun select(ref: String): Boolean {
        if (ref !in live) return false
        if (selected != ref) {
            selected?.let(::replace)
            replace(ref)
            selected = ref
        }
        return true
    }

    fun retire(ref: String) {
        live.remove(ref)
        if (selected == ref) selected = null
    }

    /** Call after native session closure, including deferred popup handoff. */
    fun closed(ref: String): String? {
        val context = physical.remove(ref) ?: return null
        return context.takeUnless { it == DriveTabRules.PERSONAL_CONTEXT || it in physical.values }
    }

    fun permits(binding: DriveTabBinding?): Boolean = binding != null && binding == binding()
}

/** A Personal observation belongs to one exact live grant set, even while the last probe is pending. */
internal class SettlementAuthority(
    private val personal: Boolean,
    private val scope: () -> PersonalDriveTabs.Scope?,
) {
    private val captured = if (personal) scope() else null

    fun current(): Boolean = !personal || captured != null && captured == scope()

    fun permits(baseline: SettlementAuthority?): Boolean = current() && baseline?.current() != false

    fun deadline(scheduler: DriveScheduler, capMillis: Long, baseline: SettlementAuthority?, allowed: () -> Boolean,
                 discard: () -> Unit, publish: () -> Unit): AutoCloseable =
        scheduler.after(capMillis) {
            if (allowed() && permits(baseline)) publish() else discard()
        }
}
