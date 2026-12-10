// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

class SuggestionEngineTest {
    private val scheduler = Scheduler()
    private val engine = SuggestionEngine({ it() }, scheduler::post, now = { NOW })
    private val personal = SuggestionPolicy(privateMode = false, online = true, webSuggestions = true)

    @Test fun providersRunConcurrentlyAndAppendSectionsInFixedOrder() {
        val clipboard = TestProvider(SuggestionScope.CLIPBOARD)
        val tabs = TestProvider(SuggestionScope.TABS)
        val bookmarks = TestProvider(SuggestionScope.BOOKMARKS)
        val history = TestProvider(SuggestionScope.HISTORY)
        val lemma = TestProvider(SuggestionScope.LEMMA)
        val money = TestProvider(SuggestionScope.MONEY)
        val web = TestProvider(SuggestionScope.WEB)
        val answers = TestProvider(SuggestionScope.ANSWERS)
        val ask = TestProvider(SuggestionScope.ASK)
        val providers = listOf(clipboard, tabs, bookmarks, history, lemma, money, web, answers, ask)
        val updates = mutableListOf<List<SuggestionSection>>()

        engine.query(omniboxQuery("orchid"), personal, providers.reversed(), updates::add)
        scheduler.advance(120)
        assertTrue(providers.all { it.calls == listOf("orchid" to 6) })

        ask.answer(row("ask"))
        answers.answer(row("answer"))
        web.answer(row("web"))
        money.answer(row("money"))
        lemma.answer(row("lemma"))
        history.answer(row("history"))
        tabs.answer(row("tab"))
        assertEquals(listOf(emptyList<SuggestionSection>()), updates)

        val link = row("clipboard")
        clipboard.answer(link)
        assertEquals(listOf(SuggestionGroup.CLIPBOARD, SuggestionGroup.TABS), updates.last().map { it.group })
        bookmarks.answer(row("bookmark"))
        assertEquals(listOf(SuggestionGroup.CLIPBOARD, SuggestionGroup.TABS, SuggestionGroup.LIBRARY, SuggestionGroup.LEMMA,
            SuggestionGroup.MONEY, SuggestionGroup.WEB, SuggestionGroup.ANSWERS, SuggestionGroup.ASK), updates.last().map { it.group })
        assertSame(updates[1][0], updates.last()[0])
        assertSame(link, updates.last()[0].rows.single())
        assertEquals(listOf("bookmark", "history"), updates.last()[2].rows.map(Suggestion::id))
    }

    @Test fun rankingUsesExactMatchAndRecencyWhileDeduplicatingLibraryAddresses() {
        val history = TestProvider(SuggestionScope.HISTORY)
        val bookmark = TestProvider(SuggestionScope.BOOKMARKS)
        val lemma = TestProvider(SuggestionScope.LEMMA)
        var visible = emptyList<SuggestionSection>()
        engine.query(omniboxQuery("orchid"), personal, listOf(history, bookmark, lemma)) { visible = it }

        val recent = row("recent", score = 0.7, updated = NOW)
        history.answer(row("old", score = 0.75, updated = 0L), recent)
        bookmark.answer(recent.copy(id = "duplicate", score = 0.6), row("unrelated", score = Double.NaN))
        lemma.answer(row("generic", score = 0.8), row("exact", title = "Orchid", score = 0.6))

        assertEquals(listOf("recent", "old", "unrelated"), visible[0].rows.map(Suggestion::id))
        assertEquals(listOf("exact", "generic"), visible[1].rows.map(Suggestion::id))
    }

    @Test fun staleResultsAndDebouncedRequestsAreDiscardedWhenTypingOrClosing() {
        val tabs = TestProvider(SuggestionScope.TABS)
        val web = TestProvider(SuggestionScope.WEB)
        val updates = mutableListOf<List<SuggestionSection>>()
        engine.query(omniboxQuery("or"), personal, listOf(tabs, web), updates::add)
        engine.query(omniboxQuery("orchid"), personal, listOf(tabs, web), updates::add)
        tabs.answer(row("stale"))
        scheduler.advance(120)
        assertEquals(listOf("orchid" to 6), web.calls)
        assertTrue(updates.last().isEmpty())

        tabs.answer(row("current"))
        assertEquals(listOf("current"), updates.last().flatMap { it.rows }.map(Suggestion::id))
        engine.cancel()
        val count = updates.size
        web.answer(row("closed"))
        assertEquals(count, updates.size)
    }

    @Test fun unresponsiveHostDoesNotBlockWebResultsOrInsertRowsAfterTheBudget() {
        val lemma = TestProvider(SuggestionScope.LEMMA)
        val web = TestProvider(SuggestionScope.WEB)
        var visible = emptyList<SuggestionSection>()
        engine.query(omniboxQuery("orchid"), personal, listOf(lemma, web)) { visible = it }
        scheduler.advance(120)
        web.answer(row("web"))
        assertTrue(visible.isEmpty())
        scheduler.advance(180)
        assertEquals(listOf(SuggestionGroup.WEB), visible.map { it.group })
        lemma.answer(row("late"))
        assertEquals(listOf(SuggestionGroup.WEB), visible.map { it.group })
    }

    @Test fun privateQueriesOnlyInvokeClipboardAndTabsAndNeverContactHostProviders() {
        val providers = SuggestionScope.entries.filter { it != SuggestionScope.ALL }.map(::TestProvider)
        val policy = personal.copy(privateMode = true)
        engine.query(omniboxQuery("orchid"), policy, providers) { }
        scheduler.advance(120)
        assertEquals(listOf(SuggestionScope.CLIPBOARD, SuggestionScope.TABS), providers.filter { it.calls.isNotEmpty() }.map { it.scope })
        engine.query(omniboxQuery("@bookmarks orchid"), policy, providers) { }
        engine.query(omniboxQuery("@lemma orchid"), policy, providers) { }
        engine.query(omniboxQuery("@money orchid"), policy, providers) { }
        scheduler.advance(300)
        assertEquals(2, providers.sumOf { it.calls.size })
    }

    @Test fun offlineQueriesStillSearchPersonalTabsBookmarksAndHistory() {
        val tabs = TestProvider(SuggestionScope.TABS)
        val bookmarks = TestProvider(SuggestionScope.BOOKMARKS)
        val history = TestProvider(SuggestionScope.HISTORY)
        val web = TestProvider(SuggestionScope.WEB)
        var visible = emptyList<SuggestionSection>()
        engine.query(omniboxQuery("orchid"), personal.copy(online = false), listOf(tabs, bookmarks, history, web)) { visible = it }
        tabs.answer(row("tab"))
        bookmarks.answer(row("bookmark"))
        history.answer(row("visit"))
        scheduler.advance(400)
        assertEquals(listOf("tab", "bookmark", "visit"), visible.flatMap { it.rows }.map(Suggestion::id))
        assertEquals(SuggestionSection(SuggestionGroup.WEB, offline = true), visible.last())
        assertTrue(web.calls.isEmpty())
    }

    @Test fun webSuggestionsRespectOptInAndDoNotSendSecretsOrScopedQueries() {
        val web = TestProvider(SuggestionScope.WEB)
        val money = TestProvider(SuggestionScope.MONEY)
        engine.query(omniboxQuery("orchid"), personal.copy(webSuggestions = false), listOf(web)) { }
        scheduler.advance(120)
        listOf("saved sign in code 123456", "code 00 00 00 00 00 00 0", "https://credential:example@fixture.invalid", "@money groceries").forEach {
            engine.query(omniboxQuery(it), personal, listOf(web, money)) { }
            scheduler.advance(120)
        }
        assertTrue(web.calls.isEmpty())
        assertTrue(money.calls.contains("groceries" to 6))
        assertFalse(maySendWebSuggestion("https://fixture.invalid/personal-dashboard"))
        assertTrue(maySendWebSuggestion("orchid flowers"))
    }

    @Test fun builtInTabsNeverCrossProfilesAndMatchByTitleAndAddress() {
        val fixtures = listOf(
            OmniboxTab("personal-title", "https://flower.invalid", "Orchid"),
            OmniboxTab("personal-host", "https://orchids.invalid"),
            OmniboxTab("private", "https://orchids-private.invalid", "Private Orchid", privateMode = true),
            OmniboxTab("invalid", "file:///orchids"),
        )
        val personal = runImmediate { TabSuggestions(fixtures, false).suggest("orchid", 6) }
        val private = runImmediate { TabSuggestions(fixtures, true).suggest("orchid", 6) }
        assertEquals(listOf("personal-title", "personal-host"), personal.map(Suggestion::id))
        assertEquals(SuggestionAction.SwitchTab("private", "https://orchids-private.invalid"), private.single().action)
    }

    @Test fun rootAddressesMatchThroughTheProviderWithOrWithoutSlashAndDefaultPort() {
        for ((scheme, port) in listOf("https" to 443, "http" to 80)) {
            val addresses = listOf("$scheme://orchids.invalid", "$scheme://orchids.invalid/",
                "$scheme://orchids.invalid:$port", "$scheme://orchids.invalid:$port/")
            for (open in addresses) for (typed in addresses) {
                val provider = TabSuggestions(listOf(
                    OmniboxTab("private-tab", open, "Orchids", privateMode = true),
                    OmniboxTab("current-tab", "https://elsewhere.invalid/", "Current"),
                    OmniboxTab("another-tab", open, "Orchids"),
                ), privateMode = false)
                val rows = runImmediate { provider.suggest(typed, 6) }
                assertEquals("$typed must offer the matching personal tab", listOf("another-tab"), rows.map(Suggestion::id))
                val groups = listOf(SuggestionSection(SuggestionGroup.TABS, rows))
                assertEquals("$typed should select $open", OmniboxSubmission.Open(SuggestionAction.SwitchTab("another-tab", open)),
                    submitOmnibox(omniboxQuery(typed), groups = groups, currentTabId = "current-tab"))
            }
        }
    }

    @Test fun exactOpenTabSuppressesInlineFromLongerAddressesButPartialInputsStillComplete() {
        for (open in listOf("https://orchids.invalid/", "https://orchids.invalid:443/")) {
            val provider = TabSuggestions(listOf(
                OmniboxTab("another-tab", open, "Orchids"),
                OmniboxTab("current-tab", "https://orchids.invalid/book", "Book"),
            ), privateMode = false)
            for (typed in listOf("https://orchids.invalid/", "https://orchids.invalid", "orchids.invalid", "https://orchids.invalid:443/")) {
                val query = omniboxQuery(typed)
                val rows = runImmediate { provider.suggest(typed, 6) }
                val groups = listOf(SuggestionSection(SuggestionGroup.TABS, rows))
                val inline = completeInline(typed, query, groups, currentTabId = "current-tab")
                assertNull("$typed already matches another tab; a longer row must not replace it", inline)
                assertEquals(OmniboxSubmission.Open(SuggestionAction.SwitchTab("another-tab", open)),
                    submitOmnibox(query, inline, groups, currentTabId = "current-tab"))
            }
        }
        val intranet = TabSuggestions(listOf(
            OmniboxTab("another-tab", "https://intranet/", "Intranet"),
            OmniboxTab("current-tab", "https://intranet-tools/", "Tools"),
        ), false)
        val intranetQuery = omniboxQuery("intranet")
        val intranetGroups = listOf(SuggestionSection(SuggestionGroup.TABS, runImmediate { intranet.suggest("intranet", 6) }))
        val intranetInline = completeInline("intranet", intranetQuery, intranetGroups, currentTabId = "current-tab")
        assertNull("A complete single-label host must not expand to another host", intranetInline)
        assertEquals(OmniboxSubmission.Open(SuggestionAction.SwitchTab("another-tab", "https://intranet/")),
            submitOmnibox(intranetQuery, intranetInline, intranetGroups, currentTabId = "current-tab"))

        val provider = TabSuggestions(listOf(OmniboxTab("another-tab", "https://orchids.invalid/", "Orchids")), false)
        val query = omniboxQuery("orch")
        val groups = listOf(SuggestionSection(SuggestionGroup.TABS, runImmediate { provider.suggest(query.text, 6) }))
        val inline = completeInline(query.text, query, groups, currentTabId = "current-tab")
        assertEquals(InlineCompletion("orchids.invalid", 4, "https://orchids.invalid"), inline)
        assertEquals(OmniboxSubmission.Open(SuggestionAction.Navigate("https://orchids.invalid")),
            submitOmnibox(query, inline, groups, currentTabId = "current-tab"))
    }

    @Test fun groupedVerificationCodesNeverReachTheWebProvider() {
        val web = TestProvider(SuggestionScope.WEB)
        for (query in listOf("verification code 12 34 56", "pin 1-2-3-4", "code १२ ३४ ५६",
            "code 12\u00a034\u00a056", "card 12 34 56 78 90 12 3")) {
            assertFalse(maySendWebSuggestion(query))
            engine.query(omniboxQuery(query), personal, listOf(web)) { }
            scheduler.advance(500)
        }
        assertTrue(web.calls.isEmpty())
    }

    @Test fun labelledAlphanumericSecretsNeverReachTheWebProvider() {
        val web = TestProvider(SuggestionScope.WEB)
        for (query in listOf("one time code A7F3Q9", "OTP abcdef", "verification code aBcDeF",
            "one-time password qRsTuV", "login code Q7Z2R9", "backup code Az7pqR")) {
            assertFalse(maySendWebSuggestion(query))
            engine.query(omniboxQuery(query), personal, listOf(web)) { }
            scheduler.advance(500)
        }
        assertTrue(web.calls.isEmpty())
        assertTrue(maySendWebSuggestion("orchid growing advice"))
    }

    @Test fun nativeHomesSwitchByTitleWithoutExposingTheRestoreMarker() {
        val tabs = TabSuggestions(listOf(
            OmniboxTab("live-home", null, "New tab"),
            OmniboxTab("restored-home", "https://new-tab.lemma.invalid/", "New tab"),
            OmniboxTab("real", "https://orchids.invalid/", "Orchids"),
            OmniboxTab("private-home", null, "New private tab", privateMode = true),
        ), privateMode = false)
        val homes = runImmediate { tabs.suggest("new", 6) }
        assertEquals(listOf("live-home", "restored-home"), homes.map(Suggestion::id))
        assertEquals(listOf(SuggestionAction.SwitchTab("live-home", null), SuggestionAction.SwitchTab("restored-home", null)),
            homes.map(Suggestion::action))
        assertTrue(homes.all { it.title == "New tab" && it.subtitle == null })
        assertTrue(runImmediate { tabs.suggest("new-tab.lemma.invalid", 6) }.isEmpty())
        assertEquals(null, completeInline("new", omniboxQuery("new"),
            listOf(SuggestionSection(SuggestionGroup.TABS, homes))))
        assertEquals(listOf("live-home", "restored-home", "real"), runImmediate { tabs.suggest("", 6) }.map(Suggestion::id))
    }

    @Test fun tabsWithoutACommittedAddressCanSwitchByTheirDisplayedTitle() {
        val provider = TabSuggestions(listOf(
            OmniboxTab("failed", null, "Blocked by a rule"),
            OmniboxTab("loading", null, "Loading page"),
        ), privateMode = false)

        for ((query, id) in listOf("blocked" to "failed", "loading" to "loading")) {
            val result = runImmediate { provider.suggest(query, 6) }.single()
            assertEquals(SuggestionAction.SwitchTab(id, null), result.action)
            assertEquals(null, result.subtitle)
        }
    }

    @Test fun finalActionsWaitForAllProvidersEvenWhenTheFinalResponseIsEmpty() {
        val history = TestProvider(SuggestionScope.HISTORY)
        val later = TestProvider(SuggestionScope.MONEY)
        val published = mutableListOf<Pair<List<SuggestionSection>, Boolean>>()
        engine.query(omniboxQuery("orchid facts"), personal, listOf(history, later)) {
            published.add(it to engine.isComplete)
        }
        assertFalse(engine.isComplete)
        history.answer(Suggestion("history", "Orchid facts", SuggestionAction.Navigate("https://orchids.invalid/")))
        assertFalse(engine.isComplete)
        assertTrue(published.last().first.isNotEmpty())
        assertFalse(published.last().second)
        later.answer()
        assertTrue(engine.isComplete)
        assertTrue(published.last().second)
        assertEquals(published[published.lastIndex - 1].first, published.last().first)
    }

    @Test fun clipboardSuggestionsAreRelatedAndCredentialFree() {
        val text = ClipboardSuggestions(OmniboxClipboard.Text("orchid notes"), "Link", "Text", "Image")
        assertEquals(SuggestionAction.Search("orchid notes"), runImmediate { text.suggest("orch", 2) }.single().action)
        assertTrue(runImmediate { text.suggest("intranet", 2) }.isEmpty())
        val link = ClipboardSuggestions(OmniboxClipboard.Text("https://orchids.invalid"), "Link", "Text", "Image")
        assertEquals(SuggestionAction.Navigate("https://orchids.invalid"), runImmediate { link.suggest("", 2) }.single().action)
        val credential = ClipboardSuggestions(OmniboxClipboard.Text("https://user:sample@orchids.invalid"), "Link", "Text", "Image")
        assertTrue(runImmediate { credential.suggest("", 2) }.isEmpty())
        val image = ClipboardSuggestions(OmniboxClipboard.Image, "Link", "Text", null)
        assertTrue(runImmediate { image.suggest("", 2) }.isEmpty())
    }

    @Test fun builtInWebProviderPicksTheEngineFiltersTheResponseAndHonorsLimit() {
        var address = ""
        val provider = SearchEngineSuggestions(BrowserSearchEngine.STARTPAGE, enabled = { true }) { url, limit ->
            address = url
            assertEquals(2, limit)
            listOf("orchid garden", "orchid garden", "https://user:sample@orchids.invalid", "orchid care", "orchid seed")
        }
        val rows = runProvider { provider.suggest("orchid & garden", 2) }
        assertEquals("https://www.startpage.com/osuggestions?q=orchid%20%26%20garden", address)
        assertEquals(listOf(SuggestionAction.Search("orchid garden"), SuggestionAction.Search("orchid care")), rows.map(Suggestion::action))
        assertTrue(runImmediate { provider.suggest("123456", 2) }.isEmpty())
    }

    @Test fun optingOutBeforeTheDebouncePreventsTheFetchEvenWithAnOlderPolicySnapshot() {
        var enabled = true
        var requests = 0
        val web = SearchEngineSuggestions(BrowserSearchEngine.GOOGLE, enabled = { enabled }) { _, _ ->
            requests++
            listOf("orchid flowers")
        }
        engine.query(omniboxQuery("orchid flowers"), personal, listOf(web)) { }
        enabled = false
        scheduler.advance(500)
        assertEquals(0, requests)
        assertTrue(engine.isComplete)
        enabled = true
        assertEquals(1, runProvider { web.suggest("orchid flowers", 6) }.size)
        assertEquals(1, requests)
    }

    @Test fun wifiWithoutValidatedInternetKeepsLocalResultsAndShowsOffline() {
        val wifiWithoutWan = setOf(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val online = hasValidatedInternet(wifiWithoutWan::contains)
        assertFalse(online)
        assertFalse(hasValidatedInternet(emptySet<Int>()::contains))
        assertFalse(hasValidatedInternet(setOf(NetworkCapabilities.NET_CAPABILITY_VALIDATED)::contains))
        assertTrue(hasValidatedInternet(setOf(NetworkCapabilities.NET_CAPABILITY_INTERNET,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED)::contains))
        val history = TestProvider(SuggestionScope.HISTORY)
        val web = TestProvider(SuggestionScope.WEB)
        var groups = emptyList<SuggestionSection>()
        engine.query(omniboxQuery("orchid flowers"), personal.copy(online = online), listOf(history, web)) { groups = it }
        history.answer(Suggestion("local", "Orchid flowers", SuggestionAction.Navigate("https://orchids.invalid/")))
        scheduler.advance(500)
        assertTrue(web.calls.isEmpty())
        assertTrue(groups.any { it.group == SuggestionGroup.LIBRARY && it.rows.single().id == "local" })
        assertTrue(groups.any { it.group == SuggestionGroup.WEB && it.offline })
    }

    private class TestProvider(override val scope: SuggestionScope) : SuggestionProvider {
        override val id = scope.name
        val calls = mutableListOf<Pair<String, Int>>()
        private val pending = ArrayDeque<Continuation<List<Suggestion>>>()

        override suspend fun suggest(query: String, limit: Int): List<Suggestion> = suspendCoroutine {
            calls.add(query to limit)
            pending.add(it)
        }

        fun answer(vararg rows: Suggestion) = pending.removeFirst().resume(rows.toList())
    }

    private class Scheduler {
        private class Callback(val at: Long, val run: () -> Unit)
        private val callbacks = mutableListOf<Callback>()
        private var time = 0L

        fun post(delay: Long, run: () -> Unit): () -> Unit {
            val callback = Callback(time + delay, run)
            callbacks.add(callback)
            return { callbacks.remove(callback) }
        }

        fun advance(millis: Long) {
            val until = time + millis
            while (true) {
                val current = callbacks.filter { it.at <= until }.minByOrNull { it.at } ?: break
                callbacks.remove(current)
                time = current.at
                current.run()
            }
            time = until
        }
    }

    private fun <T> runImmediate(load: suspend () -> T): T {
        var output: Result<T>? = null
        load.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { output = result }
        })
        return checkNotNull(output).getOrThrow()
    }

    private fun <T> runProvider(load: suspend () -> T): T {
        val finished = CountDownLatch(1)
        var output: Result<T>? = null
        load.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) {
                output = result
                finished.countDown()
            }
        })
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        return checkNotNull(output).getOrThrow()
    }

    private fun row(id: String, title: String = id, score: Double = 0.0, updated: Long? = null) =
        Suggestion(id, title, SuggestionAction.Navigate("https://fixture.invalid/$id"), score = score, updatedAtMillis = updated)

    private companion object { const val NOW = 90L * 24 * 60 * 60 * 1000 }
}
