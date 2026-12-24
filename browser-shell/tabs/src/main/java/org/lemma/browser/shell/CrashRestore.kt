// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** Keep the reason for a blank replacement, never its address, title or typed words. */
internal class MissingAddresses {
    private val visits = mutableMapOf<String, String?>()

    fun save(snapshot: TabSnapshot, tooLong: (String) -> Boolean): Boolean {
        val before = visits.toMap()
        visits.keys.retainAll(snapshot.tabs.map { it.id }.toSet())
        snapshot.tabs.forEach { tab ->
            val address = tab.address
            if (address != null && tooLong(address)) {
                if (tab.id !in visits) visits[tab.id] = null
            } else {
                visits.remove(tab.id)
            }
        }
        return visits != before
    }

    fun visit(id: String, visit: String?): Boolean {
        if (id !in visits || visits[id] == visit) return false
        visits[id] = visit
        return true
    }

    fun snapshot(): Map<String, String?> = visits.toMap()
}

internal data class CrashMark(
    val process: String,
    val pid: Int,
    val boot: Int,
    val opened: Long,
    val missing: Map<String, String?>,
)

internal data class PriorExit(val pid: Int, val ended: Long, val unexpected: Boolean)

internal class CrashRestore private constructor(
    val ended: Long?,
    private val snapshot: TabSnapshot,
    val missing: Map<String, String?>,
) {
    val back: List<Boolean> = snapshot.tabs.map { it.id !in missing }
    val selected get() = snapshot.selected

    // A launch intent, other selection or profile change is already a new decision.
    fun current(tabs: TabSnapshot): Boolean =
        tabs.switchRecovery == null && snapshot.selected == tabs.selected && snapshot.tabs == tabs.tabs

    fun clean(tabs: ManualTabs): Boolean = current(tabs.snapshot) &&
        tabs.putAway(snapshot.tabs.mapTo(mutableSetOf(), ManualTab::id))

    companion object {
        fun offer(
            before: CrashMark?, now: CrashMark, modern: Boolean, snapshot: TabSnapshot,
            lastExit: (Int) -> PriorExit?,
        ): CrashRestore? {
            if (before == null || before.process == now.process || before.boot < 0 || before.boot != now.boot ||
                before.opened !in 1..now.opened || snapshot.revision == 0L || snapshot.switchRecovery != null) return null
            val ended = if (!modern) null else {
                val exit = lastExit(before.pid) ?: return null
                if (!exit.unexpected || exit.pid != before.pid || exit.ended !in before.opened..now.opened) return null
                exit.ended
            }
            val missing = snapshot.tabs.filter { it.address == null && it.id in before.missing }
                .associate { it.id to before.missing[it.id] }
            if (missing.isEmpty() && snapshot.tabs.none { it.address != null && it.address != NATIVE_NEW_TAB_ADDRESS }) return null
            return CrashRestore(ended, snapshot, missing)
        }
    }
}
