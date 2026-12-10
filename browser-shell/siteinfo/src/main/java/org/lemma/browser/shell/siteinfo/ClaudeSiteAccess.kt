// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

/**
 * Personal-site access disclosed by the phone host after it checks the existing B27/A20 policy.
 * The browser passes an exact web origin and never receives a proof, signing key, or request scope.
 */
interface ClaudeSiteAccessHost {
    fun readSiteAccess(origin: String, onResult: (ClaudeSiteAccess?) -> Unit)

    /** Complete after the host has persisted the ID to the revokedGrantIds consumed by B27. */
    fun revokeGrant(grantId: String, onResult: (Boolean) -> Unit)

    /** Open A20's phone approval UI for this origin. The phone chooses and authorizes any grant. */
    fun openPhoneApproval(origin: String)
}

sealed interface ClaudeSiteAccess {
    data object NotOnList : ClaudeSiteAccess
    data object NeverAsk : ClaudeSiteAccess

    data class Granted(
        val level: ClaudeSiteLevel,
        val grantId: String,
        val duration: ClaudeGrantDuration,
    ) : ClaudeSiteAccess {
        init {
            require(grantId.isNotBlank())
        }
    }
}

enum class ClaudeSiteLevel { READ_ONLY, EVERYDAY }

sealed interface ClaudeGrantDuration {
    data class Session(val expiresAtEpochSecond: Long) : ClaudeGrantDuration
    data object UntilRevoked : ClaudeGrantDuration
}

internal data class ClaudeSiteRow(
    val access: ClaudeSiteAccess?,
    val revokeGrantId: String? = null,
    val canOpenPhoneApproval: Boolean = false,
)

internal class ClaudeSiteAccessActions(privateMode: Boolean, private val origin: String, host: ClaudeSiteAccessHost?) {
    private val host = if (privateMode) null else host
    val isAvailable: Boolean get() = host != null

    fun read(onResult: (ClaudeSiteAccess?) -> Unit) {
        host?.readSiteAccess(origin, onResult)
    }

    fun revoke(row: ClaudeSiteRow?, onResult: (Boolean) -> Unit) {
        val grantId = row?.revokeGrantId ?: return
        host?.revokeGrant(grantId, onResult)
    }

    fun openPhoneApproval(row: ClaudeSiteRow?) {
        if (row?.canOpenPhoneApproval == true) host?.openPhoneApproval(origin)
    }
}

internal fun claudeSiteRow(
    privateMode: Boolean,
    access: ClaudeSiteAccess?,
    nowEpochSecond: Long,
    revokedGrantIds: Set<String> = emptySet(),
): ClaudeSiteRow? {
    if (privateMode) return null
    val active = when (access) {
        is ClaudeSiteAccess.Granted -> {
            val session = access.duration as? ClaudeGrantDuration.Session
            if (access.grantId in revokedGrantIds || (session != null && session.expiresAtEpochSecond <= nowEpochSecond)) {
                ClaudeSiteAccess.NotOnList
            } else access
        }
        else -> access
    }
    return ClaudeSiteRow(
        active,
        revokeGrantId = (active as? ClaudeSiteAccess.Granted)?.grantId,
        canOpenPhoneApproval = active == ClaudeSiteAccess.NotOnList ||
            (active is ClaudeSiteAccess.Granted && active.level == ClaudeSiteLevel.READ_ONLY),
    )
}
