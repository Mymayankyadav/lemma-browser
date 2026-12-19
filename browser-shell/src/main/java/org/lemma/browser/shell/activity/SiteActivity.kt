// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.activity

import java.net.IDN
import java.net.URI
import java.util.Locale

/** An owner-selected host. The positive local alias is the only identity allowed out. */
class SelectedSite(
    val alias: Long,
    hostname: String,
    val includeSubdomains: Boolean = false,
    val visits: Boolean = true,
    val activeTime: Boolean = true,
) {
    internal val host = requireNotNull(normalizeHost(hostname)) { "Invalid site selection" }

    init {
        require(alias > 0 && (visits || activeTime))
        require(!includeSubdomains || ('.' in host && !host.all { it.isDigit() || it == '.' }))
    }
}

private fun normalizeHost(input: String): String? {
    if (input.isEmpty() || input.length > 1024 || input.any { it in "/:@?#%\\[]" || it.isWhitespace() }) return null
    val host = runCatching { IDN.toASCII(input, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
        ?.lowercase(Locale.ROOT)?.removeSuffix(".") ?: return null
    if (host.isEmpty() || host.length > 253 || host.split('.').any { it.length !in 1..63 }) return null
    if (host.all { it.isDigit() || it == '.' }) {
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 || it.toInt().toString() != it }) return null
    }
    return host
}

/** Parse and discard the address synchronously. Never put a URI or hostname into a signal or error. */
private fun addressHost(location: String): String? {
    val uri = runCatching { URI(location) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) return null
    val authority = uri.rawAuthority ?: return null
    if (':' in authority) {
        val port = authority.substringAfter(':')
        if (port.any { it !in '0'..'9' } || port.toIntOrNull() !in 1..65535) return null
    }
    return normalizeHost(authority.substringBefore(':'))
}

class SiteActivityGrant(val revision: Long, sites: List<SelectedSite>, val idleMillis: Long = 60_000L) {
    private val choices = sites.sortedByDescending { it.host.length }

    init {
        require(revision > 0 && idleMillis > 0 && choices.isNotEmpty())
        require(choices.distinctBy { it.alias }.size == choices.size && choices.distinctBy { it.host }.size == choices.size)
    }

    internal fun match(location: String): SelectedSite? {
        val host = addressHost(location) ?: return null
        if (host == "new-tab.lemma.invalid" || host == "blank-tab.lemma.invalid") return null
        return choices.firstOrNull { host == it.host || it.includeSubdomains && host.endsWith("." + it.host) }
    }
}

enum class SiteTabSource { MANUAL_PERSONAL, PRIVATE, DRIVE, LOOKUP, AUTOMATED, INTERNAL }

sealed interface SiteActivitySignal {
    val alias: Long

    data class Visit(override val alias: Long, val atMillis: Long) : SiteActivitySignal
    data class Active(override val alias: Long, val startMillis: Long, val endMillis: Long) : SiteActivitySignal
    data class Gap(override val alias: Long, val startMillis: Long, val endMillis: Long) : SiteActivitySignal
}

/** Local, synchronous, owner-scoped callbacks. The host rotates the revision on revoke or account change. */
interface SiteActivityHost {
    fun habitGoalsEnabled(): Boolean = false
    fun runtimeAvailable(): Boolean = false
    fun grantedRevision(): Long? = null
    fun onSignal(signal: SiteActivitySignal)
}

enum class SiteNavigation { USER, RELOAD, AUTOMATIC, REDIRECT }

/** One UI-thread tracker per manual window. Only committed aliases survive navigation. */
class SiteActivityTracker private constructor(
    private val host: SiteActivityHost,
    private val grant: SiteActivityGrant,
    private val clock: () -> Long,
) : AutoCloseable {
    private class Tab {
        var committed: SelectedSite? = null
        var request: SiteNavigation? = null
        var loading = false
        var awaitingStart = false
        var candidate: SelectedSite? = null
    }

    private val tabs = mutableMapOf<String, Tab>()
    private var foreground: String? = null
    private var interaction: Long? = null
    private var checkpoint: Long? = null
    var retired = false
        private set

    /** Window focus, selected tab, device lock and visibility must all be current. */
    fun focus(tab: String?, visible: Boolean, focused: Boolean, unlocked: Boolean) {
        val next = tab?.takeIf { it.isNotEmpty() && visible && focused && unlocked }
        val now = advance() ?: return
        if (next != foreground) {
            tabs[foreground]?.let {
                it.request = null
                it.candidate = null
            }
            foreground = next
            interaction = if (next != null) now else null
        }
    }

    fun interacted(tab: String) {
        if (foreground != tab) return
        interaction = advance()
    }

    /** Checkpoint active intervals while attended. Missing heartbeats never extend the trusted interval. */
    fun heartbeat() { advance() }

    fun request(tab: String, navigation: SiteNavigation) {
        if (retired || navigation == SiteNavigation.REDIRECT) return
        val state = tabs.getOrPut(tab, ::Tab)
        // The preceding document may still send its terminal callbacks before the new start.
        state.awaitingStart = true
        state.candidate = null
        state.request = if (foreground == tab) navigation else SiteNavigation.AUTOMATIC
        if (navigation == SiteNavigation.USER && foreground == tab) interacted(tab)
    }

    fun pageStart(tab: String, location: String) {
        if (retired) return
        val state = tabs[tab] ?: return
        if (!state.loading && tab == foreground && advance() == null) return
        state.loading = true
        state.awaitingStart = false
        // A start URL can be an intermediate redirect. Only a reload may retain the previous
        // committed alias if Gecko does not repeat its unchanged location.
        state.candidate = if (state.request == SiteNavigation.RELOAD)
            state.committed?.takeIf { it === grant.match(location) } else null
    }

    fun location(tab: String, location: String) {
        val state = tabs[tab] ?: return
        if (state.loading) {
            if (state.awaitingStart) return
            state.candidate = if (state.request == SiteNavigation.USER || state.request == SiteNavigation.RELOAD)
                grant.match(location) else null
        } else {
            // Same-document changes cannot begin a visit. Do not carry a fragment gesture to a later load.
            state.request = null
            if (state.committed != null && grant.match(location) !== state.committed) {
                if (tab == foreground) advance()
                state.committed = null
            }
        }
    }

    fun pageStop(tab: String, success: Boolean) {
        val state = tabs[tab]?.takeIf { it.loading && !it.awaitingStart } ?: return
        val now = advance() ?: return
        val previous = state.committed
        val site = state.candidate.takeIf { success && tab == foreground }
        val request = state.request
        state.committed = when (request) {
            SiteNavigation.USER -> site
            SiteNavigation.RELOAD -> site?.takeIf { it === previous }
            else -> null
        }
        state.loading = false
        state.request = null
        state.candidate = null
        if (request == SiteNavigation.USER && site != null && site !== previous && site.visits) {
            emit(SiteActivitySignal.Visit(site.alias, now))
        }
    }

    fun closeTab(tab: String, crashed: Boolean = false) {
        if (tab == foreground) {
            advance(crashed)
            foreground = null
            interaction = null
        }
        tabs.remove(tab)
    }

    /** A normal teardown publishes the last attended slice. Revocation discards everything immediately. */
    override fun close() {
        advance()
        revoke()
    }

    fun revoke() {
        retired = true
        foreground = null
        interaction = null
        checkpoint = null
        tabs.clear()
    }

    private fun allowed() = !retired && runCatching {
        host.habitGoalsEnabled() && host.runtimeAvailable() && host.grantedRevision() == grant.revision
    }.getOrDefault(false)

    private fun emit(signal: SiteActivitySignal) {
        if (!allowed() || runCatching { host.onSignal(signal) }.isFailure) revoke()
    }

    private fun advance(crashed: Boolean = false): Long? {
        if (!allowed()) {
            revoke()
            return null
        }
        val now = clock()
        val start = checkpoint ?: now
        if (now < 0 || now < start) {
            revoke()
            return null
        }
        checkpoint = now
        val lastInput = interaction ?: return now
        val site = tabs[foreground]?.takeUnless { it.loading }?.committed ?: return now
        if (!site.activeTime || now == start) return now
        val end = if (now - lastInput >= grant.idleMillis) lastInput + grant.idleMillis else now
        if (end <= start) return now
        if (crashed || now - start > MAX_HEARTBEAT_GAP_MILLIS) {
            interaction = null
            emit(SiteActivitySignal.Gap(site.alias, start, end))
        } else {
            emit(SiteActivitySignal.Active(site.alias, start, end))
        }
        return now.takeUnless { retired }
    }

    companion object {
        const val HEARTBEAT_MILLIS = 5_000L
        const val MAX_HEARTBEAT_GAP_MILLIS = 15_000L

        fun attach(
            source: SiteTabSource, grant: SiteActivityGrant, host: SiteActivityHost, clock: () -> Long,
        ): SiteActivityTracker? {
            if (source != SiteTabSource.MANUAL_PERSONAL) return null
            return SiteActivityTracker(host, grant, clock).takeIf { it.allowed() }
        }
    }
}
