// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import java.util.UUID
import org.json.JSONObject
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.shell.provenance.ProvenanceNote

/** The sample is the owner of its provenance notes and redacted network audit. */
internal class SampleProvenanceStore(private val activity: MainActivity) {
    private val notes = activity.getSharedPreferences("sample-provenance-notes", Context.MODE_PRIVATE)
    private val app = activity.applicationContext

    val audit = AuditDestination("sample-image-provenance", NetworkAudit { event ->
        val line = JSONObject().put("id", event.requestId).put("phase", event.phase.name)
            .put("origin", event.destination).put("method", event.method).put("reason", event.reason).toString()
        synchronized(AUDIT_LOCK) {
            app.openFileOutput("provenance-audit.jsonl", Context.MODE_APPEND).use { file ->
                file.write((line + "\n").toByteArray(Charsets.UTF_8))
                file.fd.sync()
            }
        }
    })

    @SuppressLint("ApplySharedPref")
    fun save(note: ProvenanceNote): Boolean {
        val payload = JSONObject().put("title", note.title).put("body", note.body).toString()
        return runCatching { notes.edit().putString("${System.currentTimeMillis()}-${UUID.randomUUID()}", payload).commit() }
            .getOrDefault(false)
    }

    fun showNotes() {
        val saved = notes.all.entries.sortedByDescending { it.key }.mapNotNull { entry ->
            runCatching { JSONObject(entry.value as String) }.getOrNull()
        }
        val list = AlertDialog.Builder(activity).setTitle(R.string.provenance_notes)
            .setNegativeButton(android.R.string.cancel, null)
        if (saved.isEmpty()) list.setMessage(R.string.provenance_no_notes)
        else list.setItems(saved.map { it.getString("title") }.toTypedArray()) { _, index ->
            val note = saved[index]
            AlertDialog.Builder(activity).setTitle(note.getString("title")).setMessage(note.getString("body"))
                .setPositiveButton(android.R.string.ok, null).show()
        }
        list.show()
    }

    private companion object {
        val AUDIT_LOCK = Any()
    }
}
