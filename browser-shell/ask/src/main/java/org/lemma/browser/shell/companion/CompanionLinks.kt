// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.widget.Button
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.v12Button

/** Only the owner-visible, eligible tabs actually sent with the turn can be link targets. */
internal data class CompanionLinkTarget(val tab: CompanionTab, val closed: Boolean, val outside: Boolean)

internal fun resolveConversationLink(
    link: CompanionLink,
    group: String,
    sent: List<CompanionTab>,
    current: List<CompanionTab>,
    access: CompanionAccess,
    canReopen: (CompanionTab) -> Boolean,
    canSeek: Boolean,
): CompanionLinkTarget? {
    if (!link.valid() || link.seekSeconds != null && !canSeek) return null
    val original = sent.filter { if (link.tabRef != null) it.id == link.tabRef else it.address == link.url }
        .singleOrNull()?.takeIf { it.group == group && access.refusal(it) == null } ?: return null
    val matches = current.filter { it.id == original.id }
    if (matches.size > 1) return null
    val live = matches.singleOrNull()
    if (live == null) return if (canReopen(original)) CompanionLinkTarget(original, closed = true, outside = false) else null
    if (access.refusal(live) != null || link.url != null && live.address != link.url) return null
    return CompanionLinkTarget(live, closed = false, outside = live.group != group)
}

internal fun conversationLinkButton(context: Context, palette: V12Palette, link: CompanionLink, open: () -> Unit): Button =
    Button(context).apply {
        text = link.label
        contentDescription = link.label
        v12Button(palette, V12ButtonKind.OUTLINED)
        minimumHeight = context.dp(48)
        setOnClickListener { open() }
    }
