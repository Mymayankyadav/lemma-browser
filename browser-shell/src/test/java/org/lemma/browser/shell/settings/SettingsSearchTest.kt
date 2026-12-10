// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    @Test
    fun titleGroupCurrentValueAndAvailableChoicesAreSearchable() {
        fun result(query: String) = SettingsSearch(query).matches("Address bar", "Basics", "Bottom", listOf("Top", "omnibox"))
        assertTrue(result("address bar"))
        assertTrue(result("ADDRESS bot"))
        assertTrue(result("basics top"))
        assertTrue(result("  Omni "))
        assertFalse(result("address on"))
        assertFalse(result("reading list"))
    }

    @Test
    fun multiwordSearchMatchesAllTermsRegardlessOfOrderAndPunctuation() {
        fun result(query: String) = SettingsSearch(query).matches("HTTPS-Only mode", "Privacy and security", "On", listOf("insecure HTTP"))
        assertTrue(result("sec https-only"))
        assertTrue(result("MODE HTTP"))
        assertFalse(result("HTTPS bookmarks"))
        assertFalse(result("http camera"))
    }

    @Test
    fun searchFoldsDiacriticsAndUsesCurrentSecondaryText() {
        val search = SettingsSearch("SAO camera")
        assertTrue(search.matches("Camera", "Site settings", "São Paulo"))
        assertFalse(search.matches("Camera", "Site settings", "Off"))
        assertTrue(SettingsSearch("   ").matches("Camera", "Site settings", "Off"))
    }
}
