// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import java.util.UUID

enum class DriveTabProfile(val wireName: String) { PERSONAL("personal"), PRIVATE("private") }
enum class DriveOpenSource(val wireName: String) { STANDALONE("standalone"), LINK("link"), POPUP("popup") }

data class DriveTabBinding(val tabRef: String, val tabVersion: Long, val profile: DriveTabProfile)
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
    fun contexts(): Set<String> = physical.values.toSet()
    fun binding(): DriveTabBinding? = selected?.let(live::get)?.binding
    /** Check a proposed open without allocating a context or registering a session. */
    fun openRefusal(source: DriveOpenSource, opener: String?, version: Long?): String? =
        (DriveTabRules.resolve(source, opener, version, live.values, freshContext = "")
            as? DriveTabRules.Resolution.Reject)?.code

    fun open(ref: String, source: DriveOpenSource, opener: String?, version: Long?): DriveTabIdentity? {
        if (ref in live || ref in physical) return null
        val fresh = if (source == DriveOpenSource.STANDALONE) newContext() else ""
        val resolved = DriveTabRules.resolve(source, opener, version, live.values, fresh) as? DriveTabRules.Resolution.Open
            ?: return null
        if (resolved.profile != DriveTabProfile.PRIVATE) return null
        val context = resolved.context
        if (source == DriveOpenSource.STANDALONE && context in physical.values) return null
        return DriveTabIdentity(DriveTabBinding(ref, 1L, DriveTabProfile.PRIVATE), context, opener, version).also {
            live[ref] = it
            physical[ref] = context
        }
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
        return context.takeUnless { it in physical.values }
    }

    fun permits(binding: DriveTabBinding?): Boolean = binding != null && binding == binding()
}
