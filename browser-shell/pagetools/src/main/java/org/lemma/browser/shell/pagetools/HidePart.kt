// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.animation.ValueAnimator
import android.app.Activity
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.approvals.look.lineHost
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HiddenPart
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** The current page owns both the chooser and its one-shot response. Private never opens Room. */
internal class HidePart(
    private val activity: Activity,
    private val document: PageTools.Document,
    private val privateMode: Boolean,
    private val enabled: () -> Boolean,
) : AutoCloseable {
    private class Target(val address: String, val scope: PartScope, val generation: Long, val peer: Any) {
        var count: Int? = null
    }

    private val memory = if (privateMode) PageParts() else null
    private val source get() = document.source
    private var target: Target? = null
    private var chooser: HideChooser? = null
    private var changes: AutoCloseable? = null
    private var closed = false
    val active get() = target != null
    val ready get() = target?.let { current(it) && it.count != null } == true

    private fun mayUse() = !closed && enabled() && document.view.isShown &&
        document.session.settings.usePrivateMode == privateMode

    private fun current(page: Target) = target === page && mayUse() && source.partPort === page.peer &&
        page.generation == document.generation && page.address == document.url

    fun refresh() {
        if (target?.let(::current) == true) return
        suspendPage()
        if (!mayUse()) return
        val address = document.url ?: return
        val page = Target(address, PartScope.at(address) ?: return, document.generation, source.partPort ?: return)
        target = page
        changes = BrowserChromePreferences(activity).observeChromeChanges { if (!enabled()) suspendPage() }
        val scope = page.scope
        fun apply(paths: List<String>, count: Int) {
            if (!current(page)) return
            page.count = count
            if (paths.isNotEmpty()) send(page, "apply", JSONObject().put("paths", JSONArray(paths)))
        }
        if (memory != null) {
            apply(memory.onPage(scope), memory.count(scope.site))
        } else HistoryStore.personal(activity).query({
            val paths = hiddenParts(scope.site, scope.folder).map { it.path }.filter { PartScope.valid(it) }
            paths to hiddenPartsOnSite(scope.site)
        }) { answer ->
            answer.getOrNull()?.let { (paths, count) -> apply(paths, count) }
        }
    }

    private fun send(page: Target, command: String, data: JSONObject = JSONObject(),
                     reply: ((JSONObject) -> Unit)? = null): Boolean {
        if (!current(page)) return false
        data.put("part", command).put("motion", ValueAnimator.areAnimatorsEnabled())
        return source.sendPart(page.peer, data, reply)
    }

    fun choose() {
        refresh()
        val page = target?.takeIf { ready } ?: return
        cancel()
        lateinit var panel: HideChooser
        fun valid() = chooser === panel && current(page) && panel.isShowing
        panel = HideChooser(activity, document.view, privateMode, checkNotNull(page.count),
            select = { command, x, y ->
                if (valid()) send(page, command, JSONObject().put("x", x).put("y", y)) { response ->
                    if (valid()) panel.mark(box(response))
                }
            },
            confirm = { selected ->
                if (valid()) send(page, "hide", JSONObject().put("path", selected.path)) { response ->
                    if (valid()) {
                        if (response.opt("type") != "partHidden" || response.opt("ok") != true) panel.mark(null)
                        else store(page, selected.path)
                    }
                }
            },
            revealAll = { if (valid()) reveal(page, null) },
        )
        chooser = panel
        panel.setOnDismissListener {
            if (chooser === panel) {
                chooser = null
                send(page, "cancel")
            }
        }
        panel.show()
    }

    private fun box(data: JSONObject): HiddenBox? {
        if (data.opt("type") != "partBox") return null
        val bounds = data.optJSONArray("box")?.takeIf { it.length() == 4 } ?: return null
        fun edge(i: Int) = (bounds.opt(i) as? Number)?.toFloat() ?: Float.NaN
        return HiddenBox(data.opt("path") as? String ?: return null, edge(0), edge(1), edge(2), edge(3),
            data.opt("more") == true, data.opt("less") == true).takeIf(HiddenBox::valid)
    }

    private fun store(page: Target, path: String) {
        val scope = page.scope
        fun saved(total: Int?) {
            if (!current(page)) return
            if (total == null) {
                send(page, "reveal", JSONObject().put("path", path))
                cancel()
                document.view.lineHost()?.note(activity.getString(R.string.history_unavailable))
                return
            }
            page.count = total
            chooser?.finishChoice()
            val message = if (privateMode) R.string.part_hidden_private else R.string.part_hidden
            document.view.lineHost()?.note(activity.getString(message), activity.getString(R.string.part_return)) {
                if (current(page)) reveal(page, path)
            }
        }
        if (memory != null) {
            memory.set(scope, path, true)
            saved(memory.count(scope.site))
        } else HistoryStore.personal(activity).query({
            writePart(HiddenPart(scope.site, scope.folder, path, System.currentTimeMillis() / 86_400_000L))
            hiddenPartsOnSite(scope.site)
        }) { result -> saved(result.getOrNull()) }
    }

    private fun reveal(page: Target, path: String?) {
        val scope = page.scope
        fun restored(total: Int?) {
            if (!current(page)) return
            if (total == null) {
                cancel()
                document.view.lineHost()?.note(activity.getString(R.string.history_unavailable))
                return
            }
            page.count = total
            if (path == null) send(page, "all") else send(page, "reveal", JSONObject().put("path", path))
            cancel()
        }
        if (memory != null) {
            if (path == null) memory.bringBack(scope.site) else memory.set(scope, path, false)
            restored(memory.count(scope.site))
        } else HistoryStore.personal(activity).query({
            if (path == null) revealPartsOnSite(scope.site) else revealPart(scope.site, scope.folder, path)
            hiddenPartsOnSite(scope.site)
        }) { result -> restored(result.getOrNull()) }
    }

    fun cancel() {
        val old = chooser ?: return
        chooser = null
        old.dismiss()
        target?.let { send(it, "cancel") }
    }

    fun suspendPage() {
        cancel()
        changes?.close()
        changes = null
        val last = target ?: return
        target = null
        source.sendPart(last.peer, JSONObject().put("part", "clear"))
    }

    override fun close() {
        suspendPage()
        memory?.close()
        closed = true
    }
}
