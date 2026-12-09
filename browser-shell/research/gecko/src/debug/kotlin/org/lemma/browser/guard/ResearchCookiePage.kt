// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

/** Gecko's location, load and title delegates are independent; advance once after all agree. */
internal class ResearchCookiePage(val url: String, private val expectedTitle: String) {
    var started = false
        private set
    private var exactLocation = false
    private var loaded = false
    private var title = ""
    private var consumed = false

    fun start(value: String) { if (value == url) started = true }
    fun location(value: String?) { exactLocation = value == url }
    fun title(value: String?) { title = value.orEmpty() }
    fun stopped(success: Boolean) { if (started) loaded = success }

    fun takeReady(): Boolean {
        if (consumed || !started || !exactLocation || !loaded || title != expectedTitle) return false
        consumed = true
        return true
    }

    fun evidence(): String = "started=$started location=$exactLocation loaded=$loaded expected=$expectedTitle " +
        "observed=${title.filter { it in ' '..'~' }.take(80)}"
}
