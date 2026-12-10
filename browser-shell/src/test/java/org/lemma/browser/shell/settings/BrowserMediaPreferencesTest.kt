// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserMediaPreferencesTest {
    @Test fun readingLanguagesPersistCanonicalTagsAndSupportUndoWithoutTranslations() {
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        val edit = checkNotNull(preferences.set(BrowserPreferences.ReadingLanguages, setOf("hi-in", "en-US")))
        assertEquals(setOf("hi-IN", "en-US"), BrowserPreferences(storage)[BrowserPreferences.ReadingLanguages])
        assertTrue(edit.undo())
        assertTrue(BrowserPreferences(storage)[BrowserPreferences.ReadingLanguages].isEmpty())
    }

    @Test fun captionChangesPersistAndUndoRestoresThePreviousChoice() {
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        assertFalse(preferences[BrowserPreferences.ShowCaptions])
        val change = checkNotNull(preferences.set(BrowserPreferences.ShowCaptions, true))
        assertTrue(BrowserPreferences(storage)[BrowserPreferences.ShowCaptions])
        assertTrue(change.undo())
        assertFalse(BrowserPreferences(storage)[BrowserPreferences.ShowCaptions])
    }

    @Test fun readerSelectionRequiresRegistrationAndAndroidRemainsAvailable() {
        assertEquals(PdfViewer.ANDROID_VIEWER, effectivePdfViewer(PdfViewer.LEMMA_READER, false))
        assertEquals(PdfViewer.LEMMA_READER, effectivePdfViewer(PdfViewer.LEMMA_READER, true))
        assertEquals(PdfViewer.ANDROID_VIEWER, effectivePdfViewer(PdfViewer.ANDROID_VIEWER, true))
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        val change = checkNotNull(preferences.set(BrowserPreferences.OpenPdfsIn, PdfViewer.ANDROID_VIEWER))
        assertEquals(PdfViewer.ANDROID_VIEWER, BrowserPreferences(storage)[BrowserPreferences.OpenPdfsIn])
        assertTrue(change.undo())
        assertEquals(PdfViewer.LEMMA_READER, BrowserPreferences(storage)[BrowserPreferences.OpenPdfsIn])
    }
}
