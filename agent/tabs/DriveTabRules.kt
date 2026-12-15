// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

/** The same opener/version rules as B49. Native override is intentionally not a DriveStep field. */
object DriveTabRules {
    const val PERSONAL_CONTEXT = "personal"
    sealed interface Resolution {
        data class Open(val profile: DriveTabProfile, val context: String, val opener: String?) : Resolution
        data class Reject(val code: String) : Resolution
    }

    fun resolve(source: DriveOpenSource?, openerRef: String?, openerVersion: Long?,
                live: Collection<DriveTabIdentity>, freshContext: String,
                nativeOverride: DriveTabProfile? = null): Resolution {
        if (source != null && nativeOverride != null) return Resolution.Reject("invalid_override")
        if (source == DriveOpenSource.STANDALONE) {
            if (openerRef != null || openerVersion != null) return Resolution.Reject("invalid_opener")
            return Resolution.Open(DriveTabProfile.PRIVATE, freshContext, null)
        }
        val opener = live.singleOrNull { it.binding.tabRef == openerRef }
            ?: return Resolution.Reject("missing_opener")
        if (opener.binding.tabVersion != openerVersion) return Resolution.Reject("stale_opener")
        val kind = if (source == null) nativeOverride ?: return Resolution.Reject("invalid_override")
            else opener.binding.profile
        val context = when {
            kind == DriveTabProfile.PERSONAL -> PERSONAL_CONTEXT
            opener.binding.profile == DriveTabProfile.PRIVATE -> opener.contextId
            else -> freshContext
        }
        return Resolution.Open(kind, context, opener.binding.tabRef)
    }
}
