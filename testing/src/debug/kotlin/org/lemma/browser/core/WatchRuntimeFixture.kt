// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.view.Window
import org.lemma.browser.agent.watch.FilterEffect
import org.lemma.browser.agent.watch.FilterField
import org.lemma.browser.agent.watch.ResultsSite
import org.lemma.browser.agent.watch.SavedWatchFilter
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchGeckoView
import org.lemma.browser.agent.watch.WatchSession
import org.lemma.browser.agent.watch.WatchPolicy
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.rules.Origin
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.net.URI

object WatchRuntimeFixture {
    const val PAGE = "http://127.0.0.1:8765/bf4-watch.html"

    fun install(runtime: GeckoRuntime, audit: NetworkAudit = NetworkAudit { }) = WatchSession.install(
        runtime, listOf(
            SavedWatchFilter(ResultsSite.AMAZON, FilterField.TITLE, "  Saved   fixture exclusion ", FilterEffect.HIDE),
            SavedWatchFilter(ResultsSite.AMAZON, FilterField.TITLE, "Fixture link", FilterEffect.DIM),
        ),
        "resource://android/assets/lemma-view-fixture/", audit,
    )

    fun attach(
        view: WatchGeckoView, extension: WebExtension, isWatching: () -> Boolean,
        policy: WatchPolicy = WatchPolicy { _, _ -> true }, audit: WatchAudit,
    ) = WatchSession(view, extension, isWatching, audit, policy, ::fixtureOrigin)

    fun attachLive(
        view: GeckoView, ownerWindow: Window, extension: WebExtension, isListening: () -> Boolean,
        policy: WatchPolicy, audit: WatchAudit,
    ) = WatchSession(view, extension, isListening, audit, policy, ::fixtureOrigin, ownerWindow)

    private fun fixtureOrigin(uri: URI): Origin? {
        val page = URI(PAGE)
        return Origin.parse("https://watch.fixture.invalid").takeIf {
            uri.scheme == page.scheme && uri.rawAuthority == page.rawAuthority && uri.rawPath == page.rawPath
        }
    }

    @JvmStatic
    fun verifySettingsReply() {
        val filters = listOf(
            SavedWatchFilter(ResultsSite.YOUTUBE, FilterField.KIND, "short", FilterEffect.HIDE),
            SavedWatchFilter(ResultsSite.AMAZON, FilterField.SOURCE, "fixture seller", FilterEffect.DIM),
        )
        val message = WatchSession.settingsReply(filters)
        val wireFilters = checkNotNull(message.getBundleArray("filters"))
        check(wireFilters.map {
            listOf(it.getString("site"), it.getString("field"), it.getString("contains"), it.getString("effect"))
        } == listOf(listOf("youtube", "kind", "short", "hide"), listOf("amazon", "source", "fixture seller", "dim")))
        check(checkNotNull(WatchSession.settingsReply(emptyList()).getBundleArray("filters")).isEmpty())
    }
}
