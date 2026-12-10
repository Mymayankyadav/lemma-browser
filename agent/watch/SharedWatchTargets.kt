// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

/** A link between an owner-shared Companion element and the result card BF4 can actually affect. */
class SharedWatchTargets private constructor(
    private val documentId: String,
    private val layoutId: String,
    private val matches: Map<String, Match>,
) {
    private data class Match(val element: ViewPageElement, val card: ViewPageElement)

    fun onPage(page: ViewPageGeometry): ViewPageGeometry {
        if (page.documentId != documentId || page.layoutId != layoutId) return page
        val valid = matches.mapNotNull { (id, match) ->
            val current = page.elements[id] ?: return@mapNotNull null
            val card = match.card
            if (current.secure || current.bounds != match.element.bounds || current.text != match.element.text ||
                !page.viewport.contains(card.bounds) || page.overlapsSecure(card.bounds) ||
                page.protectedRegions.any(card.bounds::intersects)) return@mapNotNull null
            id to current.copy(watchItem = card.watchItem)
        }
        return if (valid.isEmpty()) page else page.copy(elements = page.elements + valid)
    }

    companion object {
        fun bind(
            page: ViewPageGeometry,
            sharedNames: Map<String, String>,
            results: Collection<ViewPageElement>,
        ): SharedWatchTargets? {
            val layout = page.layoutId ?: return null
            // BF4 and Companion have separate page-map namespaces. Never parse a wire ID
            // into a BF4 ref. Bind only a unique result containing the same named element.
            val candidates = results.filter {
                it.watchItem != null && it.text.isNotBlank() && page.viewport.contains(it.bounds) &&
                    !page.overlapsSecure(it.bounds) && page.protectedRegions.none(it.bounds::intersects)
            }.groupBy { it.text }
            val matches = sharedNames.mapNotNull { (id, name) ->
                val element = page.elements[id]?.takeIf { !it.secure && it.text == name } ?: return@mapNotNull null
                val card = candidates[element.text]?.singleOrNull { it.bounds.contains(element.bounds) }
                    ?: return@mapNotNull null
                id to Match(element, card)
            }.toMap()
            return if (matches.isEmpty()) null else SharedWatchTargets(page.documentId, layout, matches)
        }
    }
}
