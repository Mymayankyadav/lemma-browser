// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SignedRelaxation
import org.lemma.browser.rules.SignedSiteGrant

/** Inputs come from the host's enrolled phone and owner session. The engine verifies any loosening. */
data class MediaRuleContext(
    val engine: RuleEngine,
    val request: RuleRequest,
    val site: ScopedRule? = null,
    val session: ScopedRule? = null,
    val relaxation: SignedRelaxation? = null,
    val grants: List<SignedSiteGrant> = emptyList(),
    val revokedGrantIds: Set<String> = emptySet(),
)

data class MediaTranscript(val title: String, val pageUrl: String, val language: String, val text: String)

data class OfficialMediaLookup(val title: String, val pageUrl: String) {
    val question: String
        get() = "Find an official or openly licensed copy from the creator, publisher, or course site. Use read-only lookup."
}

/** Host callbacks run on the owner UI thread. Missing Notes or Reader callbacks hide those destinations. */
class MediaSaveHooks {
    var rules: ((Origin) -> MediaRuleContext?)? = null
    var notes: ((MediaTranscript) -> Boolean)? = null
    var reader: ((MediaTranscript) -> Boolean)? = null
    var lookup: ((OfficialMediaLookup) -> Unit)? = null
}
