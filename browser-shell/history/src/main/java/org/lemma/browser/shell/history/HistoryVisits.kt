// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

/** Tracks visits for one Gecko session on the UI thread. */
internal class HistoryVisits(
    private val addVisit: (address: String, title: String) -> String?,
    private val updateTitle: (id: String, title: String) -> Unit,
) {
    constructor(store: HistoryStore, failed: () -> Unit) : this(
        { address, title -> store.visit(address, title, failed) },
        store::title,
    )

    private data class Load(var address: String?, var hasLocation: Boolean = false, var title: String = "")

    private var loading: Load? = null
    private var currentAddress: String? = null
    private var currentVisit: String? = null

    /** A restore hint names only a successful visit to this exact page, never a redirect target. */
    fun visitFor(address: String?): String? = currentVisit?.takeIf { address == currentAddress }

    fun onPageStart(location: String) {
        loading = Load(historyAddress(location))
    }

    fun onLocation(location: String?) {
        val address = location?.let(::historyAddress)
        val load = loading
        if (load != null) {
            if (load.address != address) load.title = ""
            load.address = address
            load.hasLocation = true
        } else if (currentAddress != address) {
            // Same-document changes can arrive without page start and stop callbacks.
            record(address, "")
        }
    }

    fun onTitle(title: String) {
        val load = loading
        if (load == null) currentVisit?.let { updateTitle(it, title) }
        else if (load.hasLocation) load.title = title
    }

    fun onPageStop(success: Boolean) {
        val load = loading ?: return
        loading = null
        if (success) record(load.address, load.title)
        else if (load.hasLocation) {
            currentAddress = load.address
            currentVisit = null
        }
    }

    private fun record(address: String?, title: String) {
        currentAddress = address
        currentVisit = address?.let { addVisit(it, title) }
    }
}

/** Private windows do not even construct a personal writer or subscribe to its queries. */
internal inline fun <T> personalHistory(privateMode: Boolean, create: () -> T): T? =
    if (privateMode) null else create()
