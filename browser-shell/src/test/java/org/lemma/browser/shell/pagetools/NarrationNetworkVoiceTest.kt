// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class NarrationNetworkVoiceTest {
    private val local = NarrationVoiceOption("local", Locale.US, false, true, 100)
    private val network = NarrationVoiceOption("network", Locale.US, true, true, 500)
    private val sample = "A fixed sentence from Lemma."
    private val page = "Synthetic page words that must never be a network sample."
    private fun session(privateMode: Boolean = false, preferred: String? = null,
        voices: List<NarrationVoiceOption> = listOf(local, network)) =
        NarrationVoiceSession(NarrationVoices(voices, Locale.US, privateMode), preferred, sample)
    private fun spoken(request: NarrationVoiceRequest) = request as NarrationVoiceRequest.Speak

    @Test fun networkPreviewSendsOnlyTheFixedSentenceAndDoesNotChooseTheArticleVoice() {
        val session = session()
        val preview = spoken(session.preview("network", page, true))
        assertEquals(network, preview.voice)
        assertEquals(sample, preview.text)
        assertTrue(preview.preview)
        assertFalse(preview.text.contains(page))
        assertEquals(local, session.selected)
        assertEquals(local, spoken(session.article(page, true)).voice)
        assertEquals(network, session.candidate)
    }

    @Test fun onlyTheSeparateMatchingArticleChoiceAuthorizesPageWords() {
        val session = session(voices = listOf(network))
        assertEquals(NarrationVoiceRequest.Unavailable, session.article(page, true))
        assertFalse(session.useForArticle("network"))
        assertEquals(sample, spoken(session.preview("network", page, true)).text)
        assertEquals(NarrationVoiceRequest.Unavailable, session.article(page, true))
        assertFalse(session.useForArticle("made-up-voice"))
        assertTrue(session.useForArticle("network"))
        val article = spoken(session.article(page, true))
        assertEquals(network, article.voice)
        assertEquals(page, article.text)
        assertFalse(article.preview)
    }

    @Test fun privatePagesCannotListPreviewOrAcceptNetworkEvenWithAPersonalSavedName() {
        val catalog = NarrationVoices(listOf(local, network), Locale.US, true)
        assertEquals(listOf(local), catalog.choices)
        val session = session(true, "network")
        assertEquals(NarrationVoiceRequest.Unavailable, session.preview("network", page, true))
        assertFalse(session.useForArticle("network"))
        assertEquals(local, spoken(session.article(page, true)).voice)
        assertNull(session(true, "network", listOf(network)).selected)
    }

    @Test fun noConnectionBlocksSampleOrArticleWithoutSwitchingVoices() {
        val session = session()
        assertEquals(NarrationVoiceRequest.NeedsInternet, session.preview("network", page, false))
        assertEquals(local, session.selected)
        assertTrue(session.useForArticle("network"))
        assertEquals(NarrationVoiceRequest.NeedsInternet, session.article(page, false))
        assertEquals(network, session.selected)
        assertEquals(network, spoken(session.article(page, true)).voice)
    }

    @Test fun consentDoesNotCarryIntoAnotherArticleOrBecomeTheSavedDefault() {
        val first = session()
        first.preview("network", page, true)
        assertTrue(first.useForArticle("network"))
        assertEquals(network, first.selected)
        assertEquals(local, session(preferred = "network").selected)
        assertEquals(local, session().selected)
        assertNull(session(preferred = "network", voices = listOf(network)).selected)
    }

    @Test fun anExplicitOfflineSelectionRevokesNetworkChoiceAndStillPreviewsThePage() {
        val session = session()
        session.preview("network", page, true)
        assertTrue(session.useForArticle("network"))
        val preview = spoken(session.preview("local", page, false))
        assertEquals(page, preview.text)
        assertEquals(local, preview.voice)
        assertTrue(preview.preview)
        assertNull(session.candidate)
        assertFalse(session.useForArticle("network"))
        assertEquals(local, spoken(session.article(page, false)).voice)
    }

    @Test fun dismissingTheSampleCannotBeReusedAsAnArticleChoice() {
        val session = session()
        session.preview("network", page, true)
        session.dismissPreview()
        assertFalse(session.useForArticle("network"))
        assertEquals(local, spoken(session.article(page, true)).voice)
    }

    @Test fun anUnknownOrUnavailableVoiceNeverPicksAnotherNetworkVoice() {
        val session = session(voices = listOf(network.copy(installed = false)))
        assertEquals(NarrationVoiceRequest.Unavailable, session.preview("network", page, true))
        assertEquals(NarrationVoiceRequest.Unavailable, session.preview("unknown", page, true))
        assertEquals(NarrationVoiceRequest.Unavailable, session.article(page, true))
        assertFalse(session.useForArticle("network"))
    }
}
