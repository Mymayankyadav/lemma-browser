// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.resources

import org.lemma.browser.core.resources.LocalBackResult
import org.lemma.browser.core.resources.LocalResourceBinding
import org.lemma.browser.core.resources.LocalResourceHandle
import org.lemma.browser.core.resources.LocalResourceOpen
import org.lemma.browser.core.resources.LocalResourceSnapshot
import org.lemma.browser.core.resources.LocalResourceTabs
import org.lemma.browser.core.resources.LocalResourceViewer
import org.lemma.browser.core.resources.ResourceTabKind

/** Existing browser tabs keep their session, navigation and Back implementations. */
interface WebResourceTabs {
    fun tabRefs(): List<String>
    fun selectedTabRef(): String?
    fun select(tabRef: String): Boolean
    fun close(tabRef: String): Boolean
    fun back(): Boolean
}

sealed interface ResourceSwitcherRow {
    val tabRef: String
    val kind: ResourceTabKind
    val selected: Boolean
    data class Web(override val tabRef: String, override val selected: Boolean) : ResourceSwitcherRow {
        override val kind = ResourceTabKind.WEB
    }
    data class Local(val resource: LocalResourceSnapshot) : ResourceSwitcherRow {
        override val tabRef get() = resource.tabRef
        override val kind = ResourceTabKind.LOCAL_RESOURCE
        override val selected get() = resource.selected
    }
}

/**
 * Native switcher adapter for local viewers and existing web tabs. Hosts render a local row's
 * OPENING/PAUSED/ERROR/REVOKED state instead of passing its opaque ID to web navigation.
 * It neither persists file permissions nor adds a local source to the Drive workspace.
 */
class ResourceTabSwitcher(val resources: LocalResourceTabs, private val web: WebResourceTabs) : AutoCloseable {
    private val handles = linkedMapOf<String, LocalResourceHandle>()
    private var selectedLocal: String? = null

    fun rows(): List<ResourceSwitcherRow> = web.tabRefs().map {
        ResourceSwitcherRow.Web(it, selectedLocal == null && web.selectedTabRef() == it)
    } + resources.snapshots().map { ResourceSwitcherRow.Local(it) }

    fun openLocal(declaredMimeType: String, viewer: LocalResourceViewer): LocalResourceOpen =
        resources.open(declaredMimeType, viewer).also { result ->
            if (result is LocalResourceOpen.Opened) {
                handles[result.handle.tabRef] = result.handle
                select(result.handle.tabRef)
            }
        }

    fun select(tabRef: String): Boolean {
        val local = handles[tabRef]
        if (local != null) {
            if (!resources.select(local)) return false
            selectedLocal = tabRef
            return true
        }
        if (tabRef !in web.tabRefs()) return false
        val prior = selectedLocal?.let(handles::get)
        resources.selectWeb()
        if (!web.select(tabRef)) {
            prior?.let(resources::select)
            return false
        }
        selectedLocal = null
        return true
    }

    /** Only native selected-local controls can acquire a read binding; a web row receives none. */
    fun bindSelected(): LocalResourceBinding? = selectedLocal?.let(handles::get)?.let(resources::bindSelected)

    fun replaceLocal(tabRef: String, mimeType: String, viewer: LocalResourceViewer): LocalResourceOpen {
        val handle = handles[tabRef]
            ?: return LocalResourceOpen.Refused(org.lemma.browser.core.resources.LocalResourceFailure.STALE_BINDING)
        return resources.replace(handle, mimeType, viewer).also {
            if (it is LocalResourceOpen.Opened) handles[tabRef] = it.handle
        }
    }

    fun revokeLocal(tabRef: String): Boolean = handles[tabRef]?.let(resources::revoke) ?: false

    fun close(tabRef: String): Boolean {
        val handle = handles[tabRef]
        if (handle == null) return tabRef in web.tabRefs() && web.close(tabRef)
        if (!resources.close(handle)) return false
        handles.remove(tabRef)
        if (selectedLocal == tabRef) {
            selectedLocal = null
            val next = handles.keys.firstOrNull { resources.availability(it)?.state !in unavailable }
            if (next != null) select(next)
            else web.selectedTabRef()?.takeIf { it in web.tabRefs() }?.let(web::select)
        }
        return true
    }

    fun back(): Boolean {
        val id = selectedLocal ?: return web.back()
        val handle = handles[id] ?: return false
        return when (resources.back(handle)) {
            LocalBackResult.NAVIGATED -> true
            LocalBackResult.CLOSE_TAB -> close(id)
            LocalBackResult.UNAVAILABLE -> false
        }
    }

    fun setForeground(value: Boolean) = resources.setForeground(value)

    override fun close() {
        resources.close()
        handles.clear()
        selectedLocal = null
    }

    companion object {
        private val unavailable = setOf(
            org.lemma.browser.core.resources.LocalResourceState.ERROR,
            org.lemma.browser.core.resources.LocalResourceState.REVOKED,
            org.lemma.browser.core.resources.LocalResourceState.CLOSED,
        )
    }
}
