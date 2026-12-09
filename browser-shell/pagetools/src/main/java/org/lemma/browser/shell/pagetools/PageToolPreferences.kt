// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.content.Context

/** SharedPreferences contract for Settings › Browser. Model values are "BCP-47 code=bytes". */
object PageToolPreferences {
    const val FILE = "lemma_browser_page_tools"
    const val OFFER_TRANSLATION = "translate_offer"
    const val ALWAYS_TRANSLATE = "translate_always_languages"
    const val NEVER_TRANSLATE_LANGUAGES = "translate_never_languages"
    const val NEVER_TRANSLATE_SITES = "translate_never_sites"
    const val DOWNLOADED_MODELS = "translate_downloaded_models"
    const val DEFAULT_ZOOM = "accessibility_text_size_percent"
    const val FORCE_ZOOM = "accessibility_force_zoom"
    const val SUGGEST_READER_VIEW = "accessibility_suggest_reader"
    internal const val ALLOWED_PAIRS = "translate_owner_requested_pairs"
    internal const val SITE_ZOOM = "zoom_site:"
}

internal class PageToolSettings(context: Context, private val privateMode: Boolean) {
    private val prefs = context.getSharedPreferences(PageToolPreferences.FILE, Context.MODE_PRIVATE)
    private val sessionSets = mutableMapOf<String, Set<String>>()
    private val privateZoom = mutableMapOf<String, Int>()
    val shareablePreferences get() = prefs
    val offerTranslation get() = prefs.getBoolean(PageToolPreferences.OFFER_TRANSLATION, true)
    val forceZoom get() = prefs.getBoolean(PageToolPreferences.FORCE_ZOOM, false)
    val suggestReader get() = prefs.getBoolean(PageToolPreferences.SUGGEST_READER_VIEW, true)

    val zoom = SiteZoom(
        read = { site ->
            if (privateMode) privateZoom[site] else {
                val key = PageToolPreferences.SITE_ZOOM + site
                prefs.getInt(key, 0).takeIf { it != 0 }
            }
        },
        write = { site, percent ->
            if (privateMode) privateZoom[site] = percent
            else prefs.edit().putInt(PageToolPreferences.SITE_ZOOM + site, percent).apply()
        },
        default = { prefs.getInt(PageToolPreferences.DEFAULT_ZOOM, 100) },
    )

    fun values(key: String): Set<String> =
        sessionSets[key] ?: if (privateMode && key == PageToolPreferences.ALLOWED_PAIRS) emptySet()
        else prefs.getStringSet(key, emptySet()).orEmpty()

    fun add(key: String, value: String) = store(key, values(key) + value)

    fun store(key: String, values: Set<String>) {
        if (privateMode) sessionSets[key] = values
        else prefs.edit().putStringSet(key, values).apply()
    }
}
