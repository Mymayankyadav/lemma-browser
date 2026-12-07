// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Activity
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.DrivePolicy
import org.lemma.browser.guard.GuardedDriveEntry
import java.net.URI

/** Observes the rule query arriving from Gecko's blocking listener in the dedicated Drive process. */
object TrapGuardRuntimeFixture {
    data class RuleQuery(val initiator: String?, val destination: String?, val action: String?)

    private val fixture = Regex("http://127\\.0\\.0\\.1:8765/bf4-traps/[a-z0-9-]{1,40}\\.html" +
        "\\?run=[a-f0-9]{32}&guard=1(&socket=[0-9]{1,5})?")

    fun open(
        activity: Activity, page: URI, policy: DrivePolicy, audit: AuditDestination, onQuery: (RuleQuery) -> Unit,
    ): AutoCloseable {
        val uri = page.toASCIIString()
        require(fixture.matches(uri))
        return GuardedDriveEntry.launch(activity, uri, policy, audit, { initiator, destination, action ->
            onQuery(RuleQuery(initiator, destination, action))
            policy.evaluate(initiator, destination, action)
        }, {})
    }
}
