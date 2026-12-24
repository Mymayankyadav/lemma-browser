// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import org.lemma.browser.shell.pagetools.PartScope
import org.lemma.browser.shell.pagetools.siteKey

/** Hidden parts use origins, while page appearance uses the host across schemes and ports.
 * A range removes a key only if it lost its last visit. Everything also covers orphaned keys. */
internal class AppearanceClear private constructor(
    val everything: Boolean,
    val origins: Set<String>,
    private val hosts: Set<String>,
) {
    fun styleKeys(keys: Set<String>): List<String> = keys.filter { key ->
        key.startsWith(STYLE) && (everything || key.removePrefix(STYLE) in hosts)
    }

    companion object {
        const val STYLE = "linePageStyle:"
        val ALL = AppearanceClear(true, emptySet(), emptySet())

        fun range(removed: Iterable<String>, remaining: Iterable<String>): AppearanceClear {
            val origins = mutableSetOf<String>()
            val hosts = mutableSetOf<String>()
            for (address in removed) {
                PartScope.at(address)?.site?.let(origins::add)
                siteKey(address)?.let(hosts::add)
            }
            for (address in remaining) {
                if (origins.isEmpty() && hosts.isEmpty()) break
                PartScope.at(address)?.site?.let(origins::remove)
                siteKey(address)?.let(hosts::remove)
            }
            return AppearanceClear(false, origins, hosts)
        }
    }
}
