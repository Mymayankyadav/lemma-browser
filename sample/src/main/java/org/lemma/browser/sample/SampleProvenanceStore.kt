// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.RestrictionsManager
import android.os.Bundle
import android.os.UserManager
import java.util.UUID
import org.json.JSONObject
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.lookups.ProvenancePublisherPolicy
import org.lemma.browser.sample.CanaryProvenanceRules.words
import org.lemma.browser.shell.provenance.ProvenanceNote

/** The sample is the owner of its provenance notes and redacted network audit. */
internal class SampleProvenanceStore(private val activity: MainActivity) {
    private val notes = activity.getSharedPreferences("sample-provenance-notes", Context.MODE_PRIVATE)
    private val app = activity.applicationContext

    /** Re-read the device/profile owner's app restrictions at every rule decision, including final admission. */
    fun ownerRules(): ProvenancePublisherPolicy? = runCatching {
        val manager = app.getSystemService(RestrictionsManager::class.java) ?: return null
        val (owner, phone) = installationIdentity()
        CanaryProvenanceRules.bind(owner, phone, UUID.randomUUID().toString()) {
            runCatching { manager.applicationRestrictions?.let(::readOwnerPolicy) }.getOrNull()
        }
    }.getOrNull()

    @Suppress("DEPRECATION") // The typed getParcelableArray overload starts at API 33.
    internal fun readOwnerPolicy(settings: Bundle): CanarySitePolicy? = with(settings) {
        if (getBoolean(UserManager.KEY_RESTRICTIONS_PENDING)) return@with null
        val namedPhone = if (containsKey(ENROLLMENT)) checkNotNull(getBundle(ENROLLMENT)) else null
        val enrolled = namedPhone?.run {
            CanaryPhoneEnrollment(requiredText("owner_id"), requiredText("phone_id"), requiredText("session_id"),
                requiredText("rules_key_id"), requiredText("rules_spki_base64"),
                requiredText("approval_key_id"), requiredText("approval_spki_base64"))
        }
        val proofs = if (containsKey(GRANTS)) checkNotNull(getParcelableArray(GRANTS)).map {
            val entry = it as Bundle
            CanarySiteProof(entry.requiredText("statement_base64"), entry.requiredText("rules_signature_base64"),
                entry.requiredText("approval_signature_base64"))
        } else emptyList()
        CanarySitePolicy(optionalText(BLOCKED_SITES), enrolled, proofs, optionalText(REVOKED_IDS).words().toSet())
    }

    private fun Bundle.requiredText(key: String) = checkNotNull(getString(key))
    private fun Bundle.optionalText(key: String) = if (containsKey(key)) requiredText(key) else ""

    @SuppressLint("ApplySharedPref")
    private fun installationIdentity(): Pair<String, String> {
        val install = app.getSharedPreferences("sample-provenance-owner", Context.MODE_PRIVATE)
        return synchronized(IDENTITY_LOCK) {
            val savedOwner = install.getString("owner", null)
            val savedPhone = install.getString("phone", null)
            if (savedOwner == null && savedPhone == null) {
                val owner = UUID.randomUUID().toString()
                val phone = UUID.randomUUID().toString()
                check(install.edit().putString("owner", owner).putString("phone", phone).commit())
                owner to phone
            } else checkNotNull(savedOwner) to checkNotNull(savedPhone)
        }
    }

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
        val IDENTITY_LOCK = Any()
        const val BLOCKED_SITES = "image_provenance_blocked_origins"
        const val ENROLLMENT = "image_provenance_phone_enrollment"
        const val GRANTS = "image_provenance_site_grants"
        const val REVOKED_IDS = "image_provenance_revoked_grant_ids"
    }
}
