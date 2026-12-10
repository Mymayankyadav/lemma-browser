// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.os.Bundle
import android.os.UserManager

internal object B37CanaryRulesFixture {
    @JvmStatic
    fun verify(activity: MainActivity) {
        val store = SampleProvenanceStore(activity)
        checkNotNull(store.ownerRules()) { "The ordinary installed canary needs an owner policy" }
        val phone = Bundle().apply {
            putString("owner_id", "owner")
            putString("phone_id", "phone")
            putString("session_id", "session")
            putString("rules_key_id", "rules")
            putString("rules_spki_base64", "fixture-rules-spki")
            putString("approval_key_id", "approval")
            putString("approval_spki_base64", "fixture-approval-spki")
        }
        val proof = Bundle().apply {
            putString("statement_base64", "fixture-statement")
            putString("rules_signature_base64", "fixture-rules-signature")
            putString("approval_signature_base64", "fixture-approval-signature")
        }
        val settings = Bundle().apply {
            putBundle("image_provenance_phone_enrollment", phone)
            putParcelableArray("image_provenance_site_grants", arrayOf(proof))
            putString("image_provenance_revoked_grant_ids", "grant-one grant-two")
            putString("image_provenance_blocked_origins", "https://news.example.com")
        }
        val managed = checkNotNull(store.readOwnerPolicy(settings))
        check(managed.enrollment == CanaryPhoneEnrollment("owner", "phone", "session", "rules",
            "fixture-rules-spki", "approval", "fixture-approval-spki"))
        check(managed.grants == listOf(CanarySiteProof("fixture-statement", "fixture-rules-signature",
            "fixture-approval-signature")))
        check(managed.revokedIds == setOf("grant-one", "grant-two") && managed.blockedOrigins == "https://news.example.com")
        settings.putBoolean(UserManager.KEY_RESTRICTIONS_PENDING, true)
        check(store.readOwnerPolicy(settings) == null)
    }
}
