// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import java.util.UUID

data class ProfileOpenRequest(
    val source: OpenSource,
    val openerRef: String? = null,
    val openerVersion: Int? = null,
    val override: TabProfileKind? = null,
    // The caller supplies a fresh root ID when beginning an independent Private context.
    val newPrivateContext: String = "private-${UUID.randomUUID()}",
)

sealed interface ProfileResolution {
    data class Open(val kind: TabProfileKind, val openerRef: String?, val context: String) : ProfileResolution
    data class Reject(val code: String) : ProfileResolution
}

/** Native callers alone may construct OWNER_OVERRIDE; it has no wire representation. */
object ProfileRules {
    fun resolve(request: ProfileOpenRequest, live: Collection<TabProfile>): ProfileResolution {
        if (request.source != OpenSource.OWNER_OVERRIDE && request.override != null) {
            return ProfileResolution.Reject("invalid_override")
        }
        if (request.source == OpenSource.STANDALONE) {
            return ProfileResolution.Open(TabProfileKind.PRIVATE, null, request.newPrivateContext)
        }
        val opener = live.singleOrNull { it.ref == request.openerRef }
            ?: return ProfileResolution.Reject("missing_opener")
        if (opener.version != request.openerVersion) return ProfileResolution.Reject("stale_opener")
        val kind = if (request.source == OpenSource.OWNER_OVERRIDE) {
            request.override ?: return ProfileResolution.Reject("invalid_override")
        } else opener.kind
        val context = when {
            kind == TabProfileKind.PERSONAL -> "personal"
            opener.kind == TabProfileKind.PRIVATE -> opener.context
            else -> request.newPrivateContext
        }
        return ProfileResolution.Open(kind, opener.ref, context)
    }
}
