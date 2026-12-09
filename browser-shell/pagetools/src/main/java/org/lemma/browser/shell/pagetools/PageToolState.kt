// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.lemma.browser.shell.webAddress
import java.net.URI
import java.util.Locale

internal fun toolUrl(value: String?): URI? = value?.let(::webAddress)

internal fun siteKey(url: String?): String? = toolUrl(url)?.host?.trimEnd('.')?.lowercase(Locale.ROOT)

internal fun sameOrigin(first: URI, second: URI): Boolean =
    first.scheme.equals(second.scheme, ignoreCase = true) &&
        first.host.equals(second.host, ignoreCase = true) &&
        first.effectivePort() == second.effectivePort()

private fun URI.effectivePort() = port.takeIf { it != -1 } ?: if (scheme.equals("https", true)) 443 else 80

internal data class LanguagePair(val from: String, val to: String) {
    val key get() = "$from:$to"

    companion object {
        fun detected(from: String?, to: String?): LanguagePair? {
            val source = from?.let(::languageCode) ?: return null
            val target = to?.let(::languageCode) ?: return null
            return LanguagePair(source, target).takeUnless { source == target }
        }

        private fun languageCode(code: String): String? {
            val locale = Locale.forLanguageTag(code)
            val language = locale.language.takeIf { it.length in 2..3 && it != "und" } ?: return null
            return if (locale.script.isEmpty()) language else "$language-${locale.script}"
        }
    }
}

internal enum class TranslationOffer(val showRow: Boolean, val showBar: Boolean) {
    HIDDEN(false, false),
    MANUAL(true, false),
    OFFER(true, true),
    AUTOMATIC(true, false),
}

internal fun translationOffer(
    supported: Boolean,
    pair: LanguagePair?,
    site: String?,
    offer: Boolean,
    always: Set<String>,
    neverLanguages: Set<String>,
    neverSites: Set<String>,
    allowedPairs: Set<String>,
    privateMode: Boolean = false,
): TranslationOffer = when {
    // Gecko 145 writes the most recent target language to its profile even in Private.
    privateMode || !supported || pair == null || site == null -> TranslationOffer.HIDDEN
    site in neverSites || pair.from in neverLanguages -> TranslationOffer.MANUAL
    pair.from in always && pair.key in allowedPairs -> TranslationOffer.AUTOMATIC
    offer -> TranslationOffer.OFFER
    else -> TranslationOffer.MANUAL
}

internal enum class CachedTranslation { STARTED, NEEDS_MODEL, STALE }

/** Only a Translate tap can dispatch an engine request that allows downloading. */
internal class TranslationDispatch(
    private val downloadSize: (LanguagePair, (Long?) -> Unit) -> Unit,
    private val start: (LanguagePair, Boolean) -> Unit,
) {
    fun tapped(offer: TranslationOffer, pair: LanguagePair) {
        if (offer.showRow) start(pair, true)
    }

    fun automatic(
        offer: TranslationOffer,
        pair: LanguagePair,
        current: () -> Boolean,
        checked: (CachedTranslation) -> Unit,
    ) {
        if (offer != TranslationOffer.AUTOMATIC) return
        downloadSize(pair) { bytes ->
            when {
                !current() -> checked(CachedTranslation.STALE)
                bytes != 0L -> checked(CachedTranslation.NEEDS_MODEL)
                else -> {
                    start(pair, false)
                    checked(CachedTranslation.STARTED)
                }
            }
        }
    }
}

internal inline fun <reified T : Any> readBrowserPreference(values: Map<String, *>, key: String, default: T): T =
    values[key] as? T ?: values[key.removePrefix("browser.preference.")] as? T ?: default

internal fun mergeDownloadedModels(
    recorded: Set<String>,
    installedLanguages: Set<String>?,
    pair: LanguagePair? = null,
    pairBytes: Long? = null,
): Set<String> {
    val retained = if (installedLanguages == null) recorded else {
        recorded.filterTo(mutableSetOf()) { ':' in it.substringBefore('=') } + installedLanguages
    }
    if (pair == null || pairBytes == null || pairBytes <= 0) return retained
    return retained.filterNot { it.substringBefore('=') == pair.key }.toSet() + "${pair.key}=$pairBytes"
}

internal class SiteZoom(
    private val read: (String) -> Int?,
    private val write: (String, Int) -> Unit,
    private val default: () -> Int,
) {
    fun at(url: String?): Int = clamp(siteKey(url)?.let(read) ?: default())

    fun change(url: String?, requested: Int): Int? = siteKey(url)?.let { site ->
        clamp(requested).also { write(site, it) }
    }

    companion object {
        const val MIN = 50
        const val MAX = 300
        const val STEP = 10
        fun clamp(percent: Int): Int = ((percent.coerceIn(MIN, MAX) + STEP / 2) / STEP) * STEP
    }
}

internal const val OPEN_SITE_SHORTCUT = "org.lemma.browser.shell.OPEN_SITE_SHORTCUT"
internal const val OPEN_INSTALLED_WEB_APP = "org.lemma.browser.shell.OPEN_INSTALLED_WEB_APP"

internal data class ShortcutTarget(val action: String, val url: String)

internal fun shortcutTarget(url: String?, appStart: String?, privateMode: Boolean): ShortcutTarget? {
    if (privateMode) return null
    val current = toolUrl(url) ?: return null
    val app = toolUrl(appStart)
    if (app != null && (!app.scheme.equals("https", true) || !sameOrigin(current, app))) return null
    if (appStart != null && app == null) return null
    return if (app != null) ShortcutTarget(OPEN_INSTALLED_WEB_APP, app.toASCIIString())
    else ShortcutTarget(OPEN_SITE_SHORTCUT, current.toASCIIString())
}
