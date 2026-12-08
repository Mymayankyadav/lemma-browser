// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import org.lemma.browser.shell.ask.AddressBarInput
import org.lemma.browser.shell.ask.addressBarInput
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.Continuation
import kotlin.coroutines.startCoroutine

internal enum class SuggestionGroup {
    COMMANDS, CLIPBOARD, TABS, LIBRARY, LEMMA, MONEY, WEB, ANSWERS, ASK;

    companion object {
        fun forScope(scope: SuggestionScope): SuggestionGroup? = when (scope) {
            SuggestionScope.ALL -> null
            SuggestionScope.CLIPBOARD -> CLIPBOARD
            SuggestionScope.TABS -> TABS
            SuggestionScope.BOOKMARKS, SuggestionScope.HISTORY -> LIBRARY
            SuggestionScope.LEMMA -> LEMMA
            SuggestionScope.MONEY -> MONEY
            SuggestionScope.WEB -> WEB
            SuggestionScope.ANSWERS -> ANSWERS
            SuggestionScope.ASK -> ASK
            SuggestionScope.COMMANDS -> COMMANDS
        }
    }
}

internal data class SuggestionSection(
    val group: SuggestionGroup,
    val rows: List<Suggestion> = emptyList(),
    val offline: Boolean = false,
)

internal data class SuggestionPolicy(
    val privateMode: Boolean,
    val online: Boolean,
    val webSuggestions: Boolean,
) {
    fun allows(query: OmniboxQuery, scope: SuggestionScope): Boolean {
        if (scope == SuggestionScope.ALL || (query.scope != SuggestionScope.ALL && query.scope != scope)) return false
        if (privateMode && scope != SuggestionScope.CLIPBOARD && scope != SuggestionScope.TABS) return false
        if (scope == SuggestionScope.WEB) return online && webSuggestions && maySendWebSuggestion(query.text)
        return query.text.isNotEmpty() || scope in localScopes
    }
}

private val localScopes = setOf(SuggestionScope.CLIPBOARD, SuggestionScope.TABS, SuggestionScope.BOOKMARKS, SuggestionScope.HISTORY)

/** Shared by an asynchronous provider and the engine so queued work can drop an obsolete query. */
internal class SuggestionCancellation : AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<SuggestionCancellation>
    @Volatile var cancelled = false
}

/**
 * Providers start independently. Each completed section is published once, after the preceding
 * sections, so an asynchronous response cannot move an already visible row.
 */
internal class SuggestionEngine(
    private val dispatch: (() -> Unit) -> Unit,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Pending(val provider: SuggestionProvider) {
        val cancellation = SuggestionCancellation()
        var rows: List<Suggestion>? = null
        var cancelTimer: (() -> Unit)? = null
        var cancelStart: (() -> Unit)? = null

        fun cancel() {
            cancellation.cancelled = true
            cancelTimer?.invoke()
            cancelStart?.invoke()
        }
    }

    private class Request(
        val query: OmniboxQuery,
        val slots: Map<SuggestionGroup, List<Pending>>,
        val offline: Boolean,
        val publish: (List<SuggestionSection>) -> Unit,
    ) {
        var nextGroup = 0
        val sections = mutableListOf<SuggestionSection>()
    }

    private var active: Request? = null

    /** Terminal UI actions must wait until every preceding section has settled. */
    val isComplete: Boolean get() = active?.nextGroup == SuggestionGroup.entries.size

    fun query(query: OmniboxQuery, policy: SuggestionPolicy, providers: List<SuggestionProvider>, publish: (List<SuggestionSection>) -> Unit) {
        cancel()
        val slots = if (addressBarInput(query.text) == AddressBarInput.Invalid) emptyMap() else providers
            .filter { policy.allows(query, it.scope) }
            .distinctBy(SuggestionProvider::id)
            .sortedBy { it.scope.ordinal }
            .mapNotNull { provider -> SuggestionGroup.forScope(provider.scope)?.let { it to Pending(provider) } }
            .groupBy({ it.first }, { it.second })
        val request = Request(query, slots, query.scope == SuggestionScope.ALL && !policy.online, publish)
        active = request
        publish(emptyList())
        flush(request)
        for (slot in slots.values.flatten()) {
            if (active !== request) break
            if (slot.provider.scope == SuggestionScope.WEB) {
                slot.cancelStart = schedule(WEB_DEBOUNCE_MILLIS) { start(request, slot) }
            } else {
                start(request, slot)
            }
        }
    }

    fun cancel() {
        active?.slots?.values?.forEach { slots -> slots.forEach(Pending::cancel) }
        active = null
    }

    private fun start(request: Request, slot: Pending) {
        if (slot.cancellation.cancelled) return
        if (slot.provider.scope !in localScopes) {
            slot.cancelTimer = schedule(PROVIDER_TIMEOUT_MILLIS) { finish(request, slot, emptyList()) }
        }
        val load: suspend () -> List<Suggestion> = { slot.provider.suggest(request.query.text, GROUP_LIMIT) }
        load.startCoroutine(object : Continuation<List<Suggestion>> {
            override val context = slot.cancellation
            override fun resumeWith(result: Result<List<Suggestion>>) {
                dispatch { finish(request, slot, result.getOrDefault(emptyList())) }
            }
        })
    }

    private fun finish(request: Request, slot: Pending, rows: List<Suggestion>) {
        if (active !== request || slot.rows != null) return
        slot.rows = rows.take(GROUP_LIMIT)
        slot.cancel()
        flush(request)
    }

    private fun flush(request: Request) {
        if (active !== request) return
        val previousCount = request.sections.size
        val wasComplete = request.nextGroup == SuggestionGroup.entries.size
        while (request.nextGroup < SuggestionGroup.entries.size) {
            val group = SuggestionGroup.entries[request.nextGroup]
            val slots = request.slots[group].orEmpty()
            if (slots.any { it.rows == null }) break

            val timestamp = now()
            val rows = slots.flatMap { it.rows.orEmpty() }
                .sortedByDescending { rank(it, request.query.text, group, timestamp) }
                .distinctBy(Suggestion::action)
                .take(GROUP_LIMIT)
            val offline = group == SuggestionGroup.WEB && request.offline
            if (rows.isNotEmpty() || offline) request.sections.add(SuggestionSection(group, rows, offline))
            request.nextGroup++
        }
        if (request.sections.size != previousCount || (!wasComplete && isComplete)) {
            request.publish(request.sections.toList())
        }
    }

    private fun rank(row: Suggestion, query: String, group: SuggestionGroup, now: Long): Double {
        val score = row.score.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0) ?: 0.0
        val exact = if (group == SuggestionGroup.LEMMA && row.title.equals(query, ignoreCase = true)) 0.3 else 0.0
        val recent = row.updatedAtMillis?.let { 0.1 * (1.0 - (now - it) / RECENCY_WINDOW_MILLIS).coerceIn(0.0, 1.0) } ?: 0.0
        return score + exact + recent
    }

    private companion object {
        const val GROUP_LIMIT = 6
        const val WEB_DEBOUNCE_MILLIS = 120L
        const val PROVIDER_TIMEOUT_MILLIS = 300L
        const val RECENCY_WINDOW_MILLIS = 30.0 * 24 * 60 * 60 * 1000
    }
}
