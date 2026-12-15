// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.shell.features.geckoWebAddress
import java.net.URI

class AskRoutingTest {
    @Test fun ordinaryQuestionsKeepBothProviderDraftsWithoutCompanionTransport() {
        val input = AddressBarInput.Ask("Which plan costs less?")
        assertEquals(AskAction.PROVIDERS, askAction(input, attached = false, installed = false, canSend = false))
        assertEquals(AskAction.PROVIDERS, askAction(input, attached = false, installed = true, canSend = false))
        assertEquals(AskAction.ATTACHED, askAction(input, attached = true, installed = true, canSend = true))
        assertEquals(AskAction.COMPANION, askAction(input, attached = false, installed = true, canSend = true))
        val explicit = input.copy(companion = true)
        assertEquals(AskAction.COMPANION, askAction(explicit, attached = false, installed = true, canSend = false))
        assertNull(askAction(explicit, attached = false, installed = false, canSend = false))
    }

    @Test fun companionProviderChoiceIsOnlyForEligibleOwnerQuestions() {
        val question = "Which orchid works in indirect light?"
        assertEquals(question, providerQuestion(" $question ", attached = false, canSend = false))
        assertNull(providerQuestion(question, attached = true, canSend = false))
        assertNull(providerQuestion(question, attached = false, canSend = true))
        for (input in listOf("", "@ask $question", "https://example.invalid/", "name:secret@example.invalid", "x".repeat(2001))) {
            assertNull(providerQuestion(input, attached = false, canSend = false))
        }
    }

    @Test fun explicitAtAskIsReservedForTheCompanion() {
        val question = "@ask What does this say?"
        val route = AddressBarInput.Ask(question, companion = true)
        assertEquals(route, addressBarInput(question))
        assertEquals(route, addressBarSubmission(question))
        assertEquals(AddressBarInput.Ask("@ask", companion = true), addressBarSubmission("@ask"))
        assertNull(ownerMessage("synthetic-watch", route))
    }

    @Test fun webAddressesAndLocalDevHostsNavigate() {
        assertEquals(AddressBarInput.Web("https://example.invalid/a"), addressBarInput(" example.invalid/a "))
        assertEquals(AddressBarInput.Web("http://intranet"), addressBarInput("http://intranet"))
        assertEquals(AddressBarInput.Web("https://localhost:8765"), addressBarInput("localhost:8765"))
        assertEquals(AddressBarInput.Web("https://[::1]:8765"), addressBarInput("[::1]:8765"))
    }

    @Test fun bareIntranetAddressesNavigateWithoutSendingAnOwnerMessage() {
        for (location in listOf("intranet.", "intranet/manual", "intranet?view=mobile", "intranet#top")) {
            val route = addressBarInput(location)
            assertEquals(AddressBarInput.Web("https://$location"), route)
            assertNull(ownerMessage("fixture-chat", route))
        }
    }

    @Test fun internationalizedAddressesNavigateWithoutSendingAnOwnerMessage() {
        val canonicalize: (String) -> URI? = { address ->
            geckoWebAddress(address) { host ->
                assertEquals("bücher.example.invalid", host)
                "xn--bcher-kva.example.invalid"
            }
        }
        val raw = "bücher.example.invalid:8443/books%20for%20spring"
        val expected = AddressBarInput.Web("https://xn--bcher-kva.example.invalid:8443/books%20for%20spring")
        val go = addressBarInput(raw, navigateSingleLabel = true, canonicalize = canonicalize)
        assertEquals(expected, go)
        assertNull(ownerMessage("fixture-chat", go))
        assertEquals(expected, addressBarInput("https://$raw", canonicalize = canonicalize))
    }

    @Test fun goNavigatesSingleLabelHostsWhileExplicitAskCanSendTheSameText() {
        for (text in listOf("intranet", "Orchids?")) {
            val submission = addressBarSubmission(text)
            assertEquals(AddressBarInput.Web("https://$text"), submission)
            assertNull(ownerMessage("fixture-chat", submission))

            val explicitAsk = addressBarInput(text)
            assertEquals(AddressBarInput.Ask(text), explicitAsk)
            assertEquals(OwnerMessagePayload(text), ownerMessage("fixture-chat", explicitAsk)?.payload)
        }
    }

    @Test fun questionsAreOfferedForWordsAndSentences() {
        assertEquals(AddressBarInput.Ask("Orchids"), addressBarInput("Orchids"))
        assertEquals(AddressBarInput.Ask("When do orchids bloom?"), addressBarInput("When do orchids bloom?"))
        assertEquals(AddressBarInput.Ask("What is on https://example.invalid?"), addressBarInput("What is on https://example.invalid?"))
        val leadingUrl = "https://example.invalid What flowers are shown here?"
        assertEquals(AddressBarInput.Ask(leadingUrl), addressBarInput(leadingUrl))
        val urlWithAtInPath = "What is on https://example.invalid/people//owner@example.invalid?"
        assertEquals(AddressBarInput.Ask(urlWithAtInPath), addressBarInput(urlWithAtInPath))
        assertEquals(AddressBarInput.Ask("What is an alias for owner@example.invalid?"),
            addressBarInput("What is an alias for owner@example.invalid?"))
        assertEquals(AddressBarInput.Empty, addressBarInput(" \t"))
    }

    @Test fun urlsContainingCredentialsCannotBecomeQuestions() {
        val inputs = listOf(
            "sample-user:sample-pass@example.invalid",
            "sample-user%3Asample-pass@example.invalid",
            "sample-user:sample pass@example.invalid",
            "//sample-user:sample-pass@example.invalid",
            "//sample-user:sample pass@example.invalid",
            "https://sample-user:sample-pass@example.invalid/",
            "https://sample-user:sample pass@example.invalid/",
            "What about (https://sample-user:sample-pass@example.invalid/)?",
            "What about https://sample-user@example.invalid/?",
            "What about **https://sample-user:sample-pass@example.invalid/**?",
            "What about [this site](https://sample-user:sample-pass@example.invalid/)?",
            "What about [this site](https://sample-user:sample pass@example.invalid/)?",
            "What about [this site](//sample-user:sample-pass@example.invalid/)?",
        )
        for (input in inputs) {
            val route = addressBarInput(input)
            assertEquals(AddressBarInput.Invalid, route)
            assertEquals(AddressBarInput.Invalid, addressBarSubmission(input))
            assertNull(ownerMessage("fixture-chat", route))
        }
    }

    @Test fun malformedAndUnsafeAddressesAreNotOfferedToAProvider() {
        assertEquals(AddressBarInput.Invalid, addressBarInput("https://"))
        assertEquals(AddressBarInput.Invalid, addressBarInput("https://me:sample@example.invalid/"))
        assertEquals(AddressBarInput.Invalid, addressBarInput("javascript:alert(1)"))
        assertEquals(AddressBarInput.Invalid, addressBarInput("intent://fixture"))
    }

    @Test fun goDoesNotSendAddressesWithUnescapedSpacesToChat() {
        for (location in listOf("https://example.invalid/Team Notes", "example.invalid/Team Notes")) {
            val submission = addressBarSubmission(location)
            assertEquals(AddressBarInput.Invalid, submission)
            assertNull(ownerMessage("fixture-chat", submission))
        }
    }

    @Test fun providerDraftsPercentEncodeAQuestionAsAQueryValue() {
        val prompt = "Mars & Venus? + café #🌿"
        val encoded = "Mars%20%26%20Venus%3F%20%2B%20caf%C3%A9%20%23%F0%9F%8C%BF"
        assertEquals("https://claude.ai/new?q=$encoded", AskProvider.CLAUDE.draft(prompt))
        assertEquals("https://chatgpt.com/?prompt=$encoded", AskProvider.CHATGPT.draft(prompt))
    }

    @Test fun attachedQuestionsBecomeOwnerMessageRows() {
        val question = "Which orchid is blue?"
        val submission = addressBarSubmission(question)
        assertEquals(AddressBarInput.Ask(question), submission)
        val event = ownerMessage("fixture-chat", submission)!!
        assertEquals("fixture-chat", event.sessionId)
        assertEquals("owner_message", event.kind)
        assertEquals(OwnerMessagePayload(question), event.payload)
        assertNull(ownerMessage("fixture-chat", addressBarInput("https://example.invalid")))
    }

    @Test fun sayAnswersCarryDisplayableSourcesWithoutLaunchingUntrustedUris() {
        val answer = cleanAnswer(AskSayAnswer(" Compare the blue cultivars. ", listOf(
            AskSource("Nursery", "https://example.invalid/"),
            AskSource("Favourite flowers"),
            AskSource("Fixture note", "javascript:alert(1)"),
        )))!!
        assertEquals("Compare the blue cultivars.", answer.say)
        assertEquals(listOf(AskSource("Nursery", "https://example.invalid/"), AskSource("Favourite flowers"),
            AskSource("Fixture note")), answer.sources)
        assertNull(cleanAnswer(AskSayAnswer(" ")))
    }
}
