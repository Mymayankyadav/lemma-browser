// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

/** One document's live authority, retained across Binder and Gecko startup without caching a grant. */
internal class PublicResearchReadPermit(
    private val document: String,
    private val access: PublicResearchAccess,
) : AutoCloseable {
    @Volatile private var closed = false

    fun allows(request: String): Boolean = !closed && request == document && access.allows(document) && !closed

    override fun close() { closed = true }
}
