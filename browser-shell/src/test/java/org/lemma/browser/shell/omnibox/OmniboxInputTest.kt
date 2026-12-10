// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OmniboxInputTest {
    @Test fun prefixesChooseScopesAndStripOnlyTheirOwnPrefix() {
        val examples = mapOf(
            "@tabs orchard" to SuggestionScope.TABS,
            "  @BOOKMARKS  orchard" to SuggestionScope.BOOKMARKS,
            "@history\torchard" to SuggestionScope.HISTORY,
            "@lemma orchard" to SuggestionScope.LEMMA,
            "@money orchard" to SuggestionScope.MONEY,
            "@ask orchard" to SuggestionScope.ASK,
        )
        for ((raw, scope) in examples) {
            assertEquals(OmniboxQuery("orchard", scope, scopedByPrefix = true), omniboxQuery(raw))
        }
        assertEquals(OmniboxQuery("/task orchard", SuggestionScope.COMMANDS, scopedByPrefix = true), omniboxQuery("/task orchard"))
        assertEquals(OmniboxQuery("@tabs-extra orchard", SuggestionScope.ALL, scopedByPrefix = false), omniboxQuery("@tabs-extra orchard"))
        assertEquals(OmniboxQuery("orchard", SuggestionScope.BOOKMARKS, scopedByPrefix = false), omniboxQuery("orchard", SuggestionScope.BOOKMARKS))
        assertEquals(OmniboxQuery("orchard", SuggestionScope.TABS, scopedByPrefix = true), omniboxQuery("@tabs orchard", SuggestionScope.HISTORY))
    }

    @Test fun inlineDomainAndVisitedPathHaveASelectedRemainder() {
        val address = "https://orchids.invalid/Notes/April"
        val sections = listOf(library(address))
        val prefix = "OrChi"
        val domain = completeInline(prefix, omniboxQuery(prefix), sections)!!
        assertEquals(InlineCompletion("OrChids.invalid", 5, "https://orchids.invalid"), domain)
        assertEquals(prefix, removeInlineRemainder(domain, domain.text, 5, domain.text.length))
        assertNull(removeInlineRemainder(domain, domain.text, 3, domain.text.length))
        assertNull(removeInlineRemainder(domain, "unrelated", 5, domain.text.length))

        val pathPrefix = "https://orchids.invalid/Notes/A"
        val path = completeInline(pathPrefix, omniboxQuery(pathPrefix), sections)
        assertEquals(InlineCompletion(address, pathPrefix.length, address), path)
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Navigate(address)), submitOmnibox(omniboxQuery(pathPrefix), path))
        assertNull(completeInline("orchids.invalid/notes", omniboxQuery("orchids.invalid/notes"), sections))
    }

    @Test fun inlineCompletionDoesNotUseClipboardOrReplaceScopeText() {
        val row = Suggestion("clip", "Copied link", SuggestionAction.Navigate("https://orchids.invalid"))
        val clipboard = SuggestionSection(SuggestionGroup.CLIPBOARD, listOf(row))
        assertNull(completeInline("orch", omniboxQuery("orch"), listOf(clipboard)))
        assertNull(completeInline("orch", omniboxQuery("orch", SuggestionScope.HISTORY), listOf(library("https://orchids.invalid"))))
        assertNull(completeInline("orch ", omniboxQuery("orch "), listOf(library("https://orchids.invalid"))))
    }

    @Test fun enterUsesInlineThenTopResultThenHostOrSearch() {
        val searchResult = SuggestionSection(SuggestionGroup.WEB, listOf(Suggestion("web", "Orchid garden", SuggestionAction.Search("orchid garden"))))
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Navigate("https://intranet")), submitOmnibox(omniboxQuery("intranet"), groups = listOf(searchResult)))
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Navigate("http://127.0.0.1:8765/")), submitOmnibox(omniboxQuery("http://127.0.0.1:8765/")))
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Search("when do orchids bloom?")), submitOmnibox(omniboxQuery("when do orchids bloom?")))
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Search("orchid garden")), submitOmnibox(omniboxQuery("orchid gar"), groups = listOf(searchResult)))

        val switch = SuggestionAction.SwitchTab("open", "https://orchids.invalid/")
        val groups = listOf(SuggestionSection(SuggestionGroup.TABS, listOf(Suggestion("tab", "Orchid Facts", switch))), searchResult)
        assertEquals(OmniboxSubmission.Open(switch), submitOmnibox(omniboxQuery("orchid facts"), groups = groups))
        val inline = InlineCompletion("orchids.invalid", 4, "https://orchids.invalid")
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Navigate(inline.address)), submitOmnibox(omniboxQuery("orch"), inline, groups))
        assertEquals(OmniboxSubmission.Ignore, submitOmnibox(omniboxQuery(""), groups = groups))
    }

    @Test fun riskyAddressesCannotVisitSearchOrAskEvenWhenResultsExist() {
        val examples = listOf(
            "https://fixture-user:sample-password@orchids.invalid/",
            "fixture-user%3asample-password@orchids.invalid",
            "Look at https://fixture-user@orchids.invalid/",
            "https://",
            "file:///example.txt",
        )
        for (raw in examples) {
            val rows = listOf(library("https://orchids.invalid/"))
            assertEquals(OmniboxSubmission.Invalid, submitOmnibox(omniboxQuery(raw), groups = rows))
            assertEquals(OmniboxSubmission.Invalid, submitOmnibox(omniboxQuery("@ask $raw"), allowPrefixedAsk = true))
        }
    }

    @Test fun explicitAddressesSwitchToAnotherExactTabAndRetainCurrentTabNavigation() {
        val address = "https://orchids.invalid/"
        for (id in listOf("current-tab", "another-tab")) {
            val switch = SuggestionAction.SwitchTab(id, address)
            val groups = listOf(SuggestionSection(SuggestionGroup.TABS,
                listOf(Suggestion(id, "Orchids", switch))))
            val expected = if (id == "current-tab") SuggestionAction.Navigate(address) else switch
            assertEquals(OmniboxSubmission.Open(expected),
                submitOmnibox(omniboxQuery(address), groups = groups, currentTabId = "current-tab"))
            assertEquals(OmniboxSubmission.Open(expected),
                submitOmnibox(omniboxQuery("orchids.invalid/"), groups = groups, currentTabId = "current-tab"))
            if (id != "current-tab") assertEquals(OmniboxSubmission.Open(switch),
                submitOmnibox(omniboxQuery("https://ORCHIDS.invalid/"), groups = groups, currentTabId = "current-tab"))
            assertEquals(OmniboxSubmission.Open(switch),
                submitOmnibox(omniboxQuery("@tabs $address"), groups = groups, currentTabId = "current-tab"))
        }
    }

    @Test fun rootAddressesMatchWithOrWithoutSlashAndDefaultPort() {
        for ((scheme, port) in listOf("https" to 443, "http" to 80)) {
            val addresses = listOf("$scheme://orchids.invalid", "$scheme://orchids.invalid/",
                "$scheme://orchids.invalid:$port", "$scheme://orchids.invalid:$port/")
            for (open in addresses) for (typed in addresses) {
                val action = SuggestionAction.SwitchTab("another-tab", open)
                val groups = listOf(SuggestionSection(SuggestionGroup.TABS, listOf(Suggestion("tab", "Orchids", action))))
                assertEquals("$typed should select $open", OmniboxSubmission.Open(action),
                    submitOmnibox(omniboxQuery(typed), groups = groups, currentTabId = "current-tab"))
            }
        }
    }

    @Test fun exactTabMatchSkipsTheCurrentTabEvenWhenItRanksFirst() {
        val address = "https://orchids.invalid/"
        val current = Suggestion("current", "Orchids", SuggestionAction.SwitchTab("current", address))
        val other = Suggestion("other", "Orchids", SuggestionAction.SwitchTab("other", address))
        val groups = listOf(SuggestionSection(SuggestionGroup.TABS, listOf(current, other)))
        assertEquals(OmniboxSubmission.Open(other.action),
            submitOmnibox(omniboxQuery(address), groups = groups, currentTabId = "current"))
        assertEquals(OmniboxSubmission.Open(current.action),
            submitOmnibox(omniboxQuery(address), groups = groups, currentTabId = "other"))
    }

    @Test fun explicitAddressOnlySwitchesToTheSameAddressAndKeepsInlinePriority() {
        val address = "https://orchids.invalid/Notes?month=April#care"
        val differentAddresses = listOf(
            "https://orchids.invalid/notes?month=April#care",
            "https://orchids.invalid/Notes?month=May#care",
            "https://orchids.invalid/Notes?month=April#other",
            "http://orchids.invalid/Notes?month=April#care",
            "https://orchids.invalid:8443/Notes?month=April#care",
            null,
        )
        val tabs = differentAddresses.mapIndexed { index, other ->
            Suggestion("tab-$index", "Orchids", SuggestionAction.SwitchTab("tab-$index", other))
        }
        val groups = listOf(library("https://different.invalid/"), SuggestionSection(SuggestionGroup.TABS, tabs))
        val query = omniboxQuery(address)
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Navigate(address)), submitOmnibox(query, groups = groups))
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Navigate(address)), submitOmnibox(query))

        val exact = SuggestionAction.SwitchTab("exact", address)
        val matching = groups + SuggestionSection(SuggestionGroup.TABS, listOf(Suggestion("exact", "Orchids", exact)))
        assertEquals(OmniboxSubmission.Open(exact), submitOmnibox(query, groups = matching))
        val inline = InlineCompletion("orchids.invalid/Notes", 4, "https://orchids.invalid/Notes")
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Navigate(inline.address)),
            submitOmnibox(omniboxQuery("orch"), inline, matching))
        assertEquals(OmniboxSubmission.Ignore, submitOmnibox(omniboxQuery("@money $address"), groups = emptyList()))
    }

    @Test fun hostnameAndUrlLeadingPhrasesSearchWithoutChangingLegacyAskRouting() {
        for (phrase in listOf("example.org documentation", "https://example.org documentation",
            "example.org/Team Notes", "https://example.org/Team Notes")) {
            assertEquals(OmniboxSubmission.Open(SuggestionAction.Search(phrase)),
                submitOmnibox(omniboxQuery(phrase)))
        }
        assertEquals(OmniboxSubmission.Invalid,
            submitOmnibox(omniboxQuery("https://fixture:password@example.org documentation")))
    }

    @Test fun askIsExplicitAndUnregisteredHostScopesAreNoOps() {
        val phrase = "when do orchids bloom?"
        val ask = SuggestionSection(SuggestionGroup.ASK, listOf(Suggestion("ask", "Ask", SuggestionAction.Ask(phrase))))
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Search(phrase)), submitOmnibox(omniboxQuery(phrase), groups = listOf(ask), allowPrefixedAsk = true))
        assertEquals(OmniboxSubmission.Ignore, submitOmnibox(omniboxQuery(phrase, SuggestionScope.ASK), allowPrefixedAsk = true))
        assertEquals(OmniboxSubmission.Ignore, submitOmnibox(omniboxQuery("@ask $phrase")))
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Ask(phrase)), submitOmnibox(omniboxQuery("@ask $phrase"), allowPrefixedAsk = true))
        for (query in listOf("@lemma orchid", "@money orchid", "/task orchid")) {
            assertEquals(OmniboxSubmission.Ignore, submitOmnibox(omniboxQuery(query)))
        }
    }

    private fun library(address: String) = SuggestionSection(SuggestionGroup.LIBRARY, listOf(
        Suggestion("visit", "Orchid April", SuggestionAction.Navigate(address)),
    ))
}
