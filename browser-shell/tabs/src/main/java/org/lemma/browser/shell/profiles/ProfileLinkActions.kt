// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuRegistry

internal object ProfileLinkActions {
    fun register(view: ManualTabView, target: ProfileLinkTarget) =
        register(view.menuRegistry, target, view::profileLinkAvailable)

    fun register(registry: MenuRegistry, target: ProfileLinkTarget,
        available: (TabProfileKind, Boolean) -> Boolean) {
        fun bind(id: String, group: Boolean = false, override: TabProfileKind? = null, image: Boolean = false) {
            registry.register(id, { context ->
                available(override ?: if (context.isPrivate) TabProfileKind.PRIVATE else TabProfileKind.PERSONAL, group)
            }) { context ->
                val kind = override ?: if (context.isPrivate) TabProfileKind.PRIVATE else TabProfileKind.PERSONAL
                val url = (if (image) context.imageUrl else context.linkUrl) ?: return@register
                target.openLink(url, group, kind, if (override == null) OpenSource.LINK else OpenSource.OWNER_OVERRIDE)
            }
        }
        bind(MenuIds.OpenLinkNewTab)
        bind(MenuIds.OpenLinkInGroup, group = true)
        bind(MenuIds.OpenLinkPrivateTab, override = TabProfileKind.PRIVATE)
        bind(MenuIds.OpenLinkPersonalTab, override = TabProfileKind.PERSONAL)
        bind(MenuIds.OpenImageNewTab, image = true)
    }
}
