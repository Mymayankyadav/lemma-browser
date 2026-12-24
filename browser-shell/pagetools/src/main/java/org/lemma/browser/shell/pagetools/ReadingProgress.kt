// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.lemma.browser.approvals.look.LineHost
import org.lemma.browser.approvals.look.PageEvents
import org.lemma.browser.approvals.look.PageRef
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.historyAddress
import org.lemma.browser.shell.history.writePersonalReading

internal fun mayReadProgress(privateWindow: Boolean, privateSession: Boolean, current: Boolean, loaded: Boolean): Boolean =
    current && loaded && !privateWindow && !privateSession

/** The selected document can supply reading text only for an existing Personal visit. */
internal class ReadingProgress(
    private val host: LineHost,
    private val history: HistoryStore,
    private val selected: () -> PageTools.Document?,
    private val clock: () -> Long = System::currentTimeMillis,
) : PageEvents.Listener, AutoCloseable {
    private class Current(val page: PageRef, val address: String, val document: PageTools.Document, val first: Long) {
        val generation = document.generation
        var visit: String? = null
        var words = 0
        var furthest = 0
        var scrolled: Boolean? = null
        fun same(other: PageRef?) = other != null && !other.isPrivate && page.id == other.id &&
            page.session === other.session && page.address == other.address && document.generation == generation
    }

    private var active: Current? = null
    private val article = mutableMapOf<String, String>()

    init { host.pages.add(this) }

    override fun shown(page: PageRef) = refresh()

    override fun loaded(page: PageRef) {
        if (page.isPrivate) return
        if (active?.page?.id == page.id) finish()
        article.remove(page.id)
        if (page.id == host.page?.id) refresh()
    }

    override fun hidden(page: PageRef) {
        if (active?.page?.id == page.id) finish()
    }

    override fun closed(page: PageRef) {
        hidden(page)
        article.remove(page.id)
    }

    fun refresh() {
        val page = host.page
        val document = selected()
        if (active?.same(page) == true && document === active?.document && document?.loaded == true) return
        finish()
        if (page == null || document == null || !mayReadProgress(page.isPrivate, document.session.settings.usePrivateMode,
                page.session === document.session, document.loaded)) return
        val address = historyAddress(page.address) ?: return
        if (document.url?.let(::historyAddress) != address) return
        val now = Current(page, address, document, clock())
        active = now
        history.query({ visitForReading(address) }) { answer ->
            if (active !== now || !now.same(host.page) || selected() !== document) return@query
            now.visit = answer.getOrNull() ?: return@query
            document.source.watchReading { text, percent, scrolled ->
                if (active !== now || !now.same(host.page) || selected() !== document) return@watchReading
                if (text != null) {
                    article[page.id] = text
                    now.words = words.findAll(text).count()
                }
                now.furthest = maxOf(now.furthest, percent)
                if (now.scrolled != true) now.scrolled = scrolled
            }
        }
    }

    fun mentions(id: String, word: String, savedCopy: String? = null): Int =
        mentionsIn(article[id] ?: savedCopy.orEmpty(), word)

    private fun finish() {
        val last = active ?: return
        active = null
        last.document.source.watchReading(null)
        val visit = last.visit ?: return
        if (last.words <= 0) return
        writePersonalReading(last.page.isPrivate, last.document.session.settings.usePrivateMode) {
            history.writeReading(last.address, last.words, last.furthest, last.first, clock(), visit, last.scrolled)
        }
    }

    override fun close() {
        host.pages.remove(this)
        finish()
        article.clear()
    }

    companion object {
        private val words = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}'’]*""")
        fun mentionsIn(text: String, word: String): Int {
            val prefix = word.trim()
            if (prefix.isEmpty()) return 0
            return words.findAll(text).count { it.value.startsWith(prefix, ignoreCase = true) }
        }
    }
}
