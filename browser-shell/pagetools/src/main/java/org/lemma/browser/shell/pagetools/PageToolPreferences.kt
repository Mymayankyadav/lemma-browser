// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.content.Context
import org.lemma.browser.shell.history.AppearanceClear
import org.mozilla.geckoview.GeckoRuntime

/** SharedPreferences contract for Settings › Browser. Model entries are "language=bytes" or "source:target=bytes". */
object PageToolPreferences {
    const val FILE = "browser_preferences"
    const val TRANSLATE_PAGES = "browser.preference.translatePages"
    const val ALWAYS_TRANSLATE = "translateAlwaysLanguages"
    const val NEVER_TRANSLATE_LANGUAGES = "translateNeverLanguages"
    const val NEVER_TRANSLATE_SITES = "translateNeverSites"
    const val DOWNLOADED_MODELS = "translationDownloadedModels"
    const val DEFAULT_ZOOM = "browser.preference.textSizePercent"
    const val FORCE_ZOOM = "browser.preference.forceEnableZoom"
    const val SUGGEST_READER_VIEW = "browser.preference.readerViewSuggestion"
    internal const val ALLOWED_PAIRS = "translateOwnerRequestedPairs"
    internal const val SITE_ZOOM = "zoomSite:"
}

internal class PageToolSettings(context: Context, private val privateMode: Boolean) {
    private val prefs = context.getSharedPreferences(PageToolPreferences.FILE, Context.MODE_PRIVATE)
    private val sessionSets = mutableMapOf<String, Set<String>>()
    private val privateZoom = mutableMapOf<String, Int>()
    val shareablePreferences get() = prefs
    private val translationMode get() = readBrowserPreference(prefs.all, PageToolPreferences.TRANSLATE_PAGES, "OFFER")
    val offerTranslation get() = translationMode != "NEVER"
    fun autoLanguages(pair: LanguagePair?): Set<String> = when (translationMode) {
        "NEVER" -> emptySet()
        "ALWAYS" -> values(PageToolPreferences.ALWAYS_TRANSLATE) + listOfNotNull(pair?.from)
        else -> values(PageToolPreferences.ALWAYS_TRANSLATE)
    }
    val forceZoom get() = readBrowserPreference(prefs.all, PageToolPreferences.FORCE_ZOOM, false)
    val suggestReader get() = readBrowserPreference(prefs.all, PageToolPreferences.SUGGEST_READER_VIEW, true)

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
        default = { readBrowserPreference(prefs.all, PageToolPreferences.DEFAULT_ZOOM, 100) },
    )

    fun documentStyle(sessionPrivate: Boolean) = DocumentStyle(privateMode || sessionPrivate, zoom::at,
        read = { site -> prefs.all[AppearanceClear.STYLE + site] as? String },
        write = { site, value -> prefs.edit().putString(AppearanceClear.STYLE + site, value).apply() },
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

internal fun applyPageZoom(runtime: GeckoRuntime, context: Context, settings: PageToolSettings, url: String?, percent: Int = settings.zoom.at(url)) {
    val engine = runtime.settings
    val factor = percent / 100f * context.resources.configuration.fontScale
    if (engine.automaticFontSizeAdjustment) engine.setAutomaticFontSizeAdjustment(false)
    if (engine.fontSizeFactor != factor) engine.setFontSizeFactor(factor)
    if (engine.forceUserScalableEnabled != settings.forceZoom) engine.setForceUserScalableEnabled(settings.forceZoom)
}
