// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.SitePermission
import java.time.LocalDate

internal enum class SiteAnswer { ONCE, OPEN, NEVER }

/** Owned by one live tab. Changing a document within the same origin keeps its open-page grants. */
internal class OpenPageRights(private val today: () -> LocalDate = { LocalDate.now() }) {
    private var site: BrowserOrigin? = null
    private val granted = mutableMapOf<SitePermission, LocalDate>()

    fun allows(origin: BrowserOrigin, permission: SitePermission): Boolean {
        if (site != origin) return false
        val date = granted[permission] ?: return false
        if (permission == SitePermission.LOCATION && date != today()) {
            granted.remove(permission)
            return false
        }
        return true
    }

    fun answer(origin: BrowserOrigin, permissions: Set<SitePermission>, answer: SiteAnswer) {
        if (origin != site) clear()
        site = origin
        for (permission in permissions) {
            if (answer == SiteAnswer.OPEN) granted[permission] = today() else granted.remove(permission)
        }
    }

    fun forget(permission: SitePermission) { granted.remove(permission) }

    fun clear() {
        site = null
        granted.clear()
    }
}
