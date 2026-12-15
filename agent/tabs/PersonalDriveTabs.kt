// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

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
    private val grants = mutableMapOf<Key, Long>()

    fun allowAfterScreenLock(binding: DriveTabBinding, site: Origin, verified: Boolean): Boolean {
        if (!verified || binding.profile != DriveTabProfile.PERSONAL ||
            tabs.identity(binding.tabRef)?.binding != binding) return false
        grants[Key(binding, site)] = Math.addExact(nowMillis(), READ_MILLIS)
        return true
    }

    /** Check the live site and exact current profile version on every read, not a cached rule. */
    fun permitsRead(binding: DriveTabBinding, site: Origin): Boolean =
        binding.profile == DriveTabProfile.PERSONAL &&
            tabs.identity(binding.tabRef)?.binding == binding &&
            (grants[Key(binding, site)]?.let { it > nowMillis() } == true)

    fun revokeTab(ref: String) { grants.keys.removeAll { it.binding.tabRef == ref } }
    fun stop() { grants.clear() }

    companion object { const val READ_MILLIS = 15 * 60 * 1000L }
}
