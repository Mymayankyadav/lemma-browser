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

/** Native-only lineage, carried inside the one-use same-UID capability, never in an Intent extra. */
data class TabTransferOrigin(
    val ref: String,
    val version: Int,
    val openerRef: String? = null,
    val openerVersion: Int? = null,
    val switching: Boolean = false,
) {
    companion object {
        fun child(openedBy: TabProfile): TabTransferOrigin =
            TabTransferOrigin(openedBy.ref, openedBy.version)

        fun switch(old: TabProfile): TabTransferOrigin =
            TabTransferOrigin(old.ref, old.version + 1, old.openerRef, old.openerVersion, switching = true)
    }
}

interface ProfileSwitchHost {
    fun currentProfile(): TabProfileKind
    fun hasPendingWork(): Boolean
    fun switchProfile()
}

interface ProfileLinkTarget {
    fun openLink(url: String, inGroup: Boolean, kind: TabProfileKind, source: OpenSource)
}
