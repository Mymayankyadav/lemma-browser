// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import java.time.Instant

internal data class PendingHandOff(val code: String, val page: CompanionTab, val expiresAt: Instant)

/** The local address needed to pin a committed Hand-off answer after the browser is recreated. */
internal class CompanionHandOffStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "lemma-companion-handoff.v1.json"))

    fun remember(turn: CompanionWire.Turn, page: CompanionTab, localLabel: PageLabel, now: Instant) = synchronized(disk) {
        val current = checkNotNull(webUri(page.address))
        val labelled = webUri(localLabel.url)?.takeIf {
            it.host.equals(current.host, ignoreCase = true) && it.port == current.port && it.scheme.equals(current.scheme, ignoreCase = true)
        }
        val address = labelled?.let(::localPageAddress)
            ?: URI(current.scheme, null, current.host, current.port, "/", null, null).toASCIIString()
        val saved = PendingHandOff(turn.code, page.copy(address = address, title = localLabel.title), turn.expiresAt)
        val otherTurns = read().filter { it.expiresAt > now && (it.page.group != page.group || it.code != turn.code) }
        write(otherTurns + saved)
    }

    fun find(group: String, code: String, now: Instant): PendingHandOff? = synchronized(disk) {
        read().firstOrNull { it.page.group == group && it.code == code && it.expiresAt > now }
    }

    fun remove(turn: PendingHandOff, now: Instant): Unit = synchronized(disk) {
        val before = read()
        val remaining = before.filter { it != turn && it.expiresAt > now }
        if (remaining != before) write(remaining)
    }

    private fun read(): List<PendingHandOff> {
        val rows = try { JSONArray(String(file.readFully(), Charsets.UTF_8)) }
        catch (_: FileNotFoundException) { return emptyList() }
        return (0 until rows.length()).map { index ->
            val value = rows.getJSONObject(index)
            PendingHandOff(value.getString("code"), CompanionTab(value.getString("tab"), value.getString("group"),
                value.getString("page"), value.getString("title")), Instant.parse(value.getString("expires")))
        }
    }

    private fun write(turns: List<PendingHandOff>) {
        val data = JSONArray(turns.map { turn ->
            JSONObject().put("code", turn.code).put("tab", turn.page.id).put("group", turn.page.group)
                .put("page", turn.page.address).put("title", turn.page.title).put("expires", turn.expiresAt.toString())
        })
        val output = file.startWrite()
        try {
            output.write(data.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    companion object {
        private val disk = Any()
    }
}
