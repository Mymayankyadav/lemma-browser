// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

enum class TabProfileKind(val wire: String) {
    PRIVATE("private"), PERSONAL("personal")
}

enum class OpenSource(val wire: String?) {
    STANDALONE("standalone"), LINK("link"), POPUP("popup"), OWNER_OVERRIDE(null)
}

data class TabProfile(
    val ref: String,
    val kind: TabProfileKind,
    val version: Int,
    val openerRef: String?,
    val openerVersion: Int?,
    val context: String,
)

interface ProfileSwitchHost {
    fun currentProfile(): TabProfileKind
    fun hasPendingWork(): Boolean
    fun switchProfile()
}

interface ProfileLinkTarget {
    fun openLink(url: String, inGroup: Boolean, kind: TabProfileKind, source: OpenSource)
}
