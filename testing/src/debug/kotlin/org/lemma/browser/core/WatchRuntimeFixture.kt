// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import org.lemma.browser.agent.watch.FilterEffect
import org.lemma.browser.agent.watch.FilterField
import org.lemma.browser.agent.watch.ResultsSite
import org.lemma.browser.agent.watch.SavedWatchFilter
import org.lemma.browser.agent.watch.WatchSession

object WatchRuntimeFixture {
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
