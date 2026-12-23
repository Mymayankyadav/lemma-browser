// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import java.net.URI
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale
import org.lemma.browser.shell.omnibox.BrowserSearchEngine

enum class AddressBarPosition { BOTTOM, TOP }

enum class ToolbarShortcut { FORWARD, NEW_TAB, SHARE, VOICE_SEARCH, TRANSLATE, LISTEN, BOOKMARK, DRAW_TO_ASK, MINI_BROWSER, PERSONAL_OR_PRIVATE }

enum class NewTabShortcuts { MOST_VISITED, MY_SHORTCUTS, HIDE_SHORTCUTS }

enum class LemmaLinkTarget { MINI_BROWSER, FULL_BROWSER, ASK_EACH_TIME }

enum class TabAge(val days: Int?) { DAYS_7(7), DAYS_14(14), DAYS_21(21), DAYS_30(30), NEVER(null) }

enum class SafeBrowsingMode { STANDARD, OFF }

enum class TrackingProtectionMode { STANDARD, STRICT }

enum class ThirdPartyCookieMode { ALLOW, BLOCK }

enum class AutoplayMode { BLOCK_AUDIBLE, ALLOW, BLOCK_ALL }

enum class PdfViewer { LEMMA_READER, ANDROID_VIEWER }

internal fun effectivePdfViewer(preferred: PdfViewer, readerAvailable: Boolean): PdfViewer =
    if (preferred == PdfViewer.LEMMA_READER && readerAvailable) PdfViewer.LEMMA_READER else PdfViewer.ANDROID_VIEWER

enum class TranslationMode { OFFER, ALWAYS, NEVER }

enum class AskChat { CLAUDE, CHATGPT }

enum class AskSharing { NOTHING, SELECTION, VISIBLE_TEXT, PAGE_MAP }

enum class SitePermission {
    LOCATION, CAMERA, MICROPHONE, NOTIFICATIONS, POP_UPS, SOUND, AUTOPLAY, PROTECTED_CONTENT, CLIPBOARD,
    JAVASCRIPT, STORAGE,
}

enum class PermissionState { ON, OFF, ASK }

enum class BuiltInSearchEngine(val template: String) {
    GOOGLE("https://www.google.com/search?q=%s"),
    DUCKDUCKGO("https://duckduckgo.com/?q=%s"),
    BING("https://www.bing.com/search?q=%s"),
    BRAVE("https://search.brave.com/search?q=%s"),
    ECOSIA("https://www.ecosia.org/search?q=%s"),
    STARTPAGE("https://www.startpage.com/sp/search?query=%s"),
}

sealed interface SearchEngine {
    data class BuiltIn(val engine: BuiltInSearchEngine) : SearchEngine

    class Custom private constructor(val template: String) : SearchEngine {
        override fun equals(other: Any?): Boolean = other is Custom && other.template == template
        override fun hashCode(): Int = template.hashCode()

        companion object {
            fun parse(input: String): Custom? {
                val template = input.trim()
                if (!BrowserSearchEngine.isValidCustomSearchUrl(template)) return null
                val placeholder = template.indexOf("%s")
                if (placeholder < 0 || template.indexOf("%s", placeholder + 2) != -1) return null
                val test = template.replace("%s", "lemma-search-placeholder")
                val uri = runCatching { URI(test) }.getOrNull() ?: return null
                if (BrowserOrigin.parse(test) == null) return null
                val authorityEnd = template.indexOfFirstFrom(template.indexOf("://") + 3, '/', '?', '#')
                val fragment = template.indexOf('#')
                if (authorityEnd < 0 || placeholder <= authorityEnd || (fragment >= 0 && placeholder > fragment) ||
                    uri.rawAuthority?.contains("lemma-search-placeholder") == true
                ) return null
                return Custom(template)
            }
        }
    }

    fun searchUrl(query: String): String {
        val template = when (this) {
            is BuiltIn -> engine.template
            is Custom -> this.template
        }
        return template.replace("%s", URLEncoder.encode(query, Charsets.UTF_8.name()))
    }
}

private fun String.indexOfFirstFrom(start: Int, vararg characters: Char): Int = indexOfAny(characters, start)

sealed interface Homepage {
    object LemmaNewTab : Homepage
    object Blank : Homepage

    class Url private constructor(val value: String) : Homepage {
        override fun equals(other: Any?): Boolean = other is Url && other.value == value
        override fun hashCode(): Int = value.hashCode()

        companion object {
            fun parse(input: String): Url? = input.trim().takeIf { BrowserOrigin.parse(it) != null }?.let(::Url)
        }
    }
}

sealed interface SecureDnsMode {
    object Off : SecureDnsMode
    object Automatic : SecureDnsMode

    class Provider private constructor(val endpoint: String) : SecureDnsMode {
        override fun equals(other: Any?): Boolean = other is Provider && other.endpoint == endpoint
        override fun hashCode(): Int = endpoint.hashCode()

        companion object {
            fun parse(input: String): Provider? = input.trim().takeIf {
                BrowserOrigin.parse(it)?.scheme == "https" && '#' !in it
            }?.let(::Provider)
        }
    }
}

class SitePermissionExceptions private constructor(entries: Map<BrowserOrigin, PermissionState>) {
    val entries: Map<BrowserOrigin, PermissionState> = Collections.unmodifiableMap(entries)

    fun set(origin: BrowserOrigin, state: PermissionState): SitePermissionExceptions =
        SitePermissionExceptions(entries + (origin to state))

    fun remove(origin: BrowserOrigin): SitePermissionExceptions = SitePermissionExceptions(entries - origin)

    override fun equals(other: Any?): Boolean = other is SitePermissionExceptions && entries == other.entries
    override fun hashCode(): Int = entries.hashCode()

    companion object {
        val EMPTY = SitePermissionExceptions(emptyMap())

        internal fun read(values: Iterable<*>): SitePermissionExceptions = SitePermissionExceptions(buildMap {
            values.filterIsInstance<String>().forEach { entry ->
                val origin = BrowserOrigin.parse(entry.substringBefore('\t')) ?: return@forEach
                val state = enumValue<PermissionState>(entry.substringAfter('\t', "")) ?: return@forEach
                put(origin, state)
            }
        })
    }
}

fun browserLanguageTag(raw: String): String? {
    val tag = raw.trim()
    if (tag.isEmpty()) return null
    val locale = runCatching { Locale.Builder().setLanguageTag(tag).build() }.getOrNull() ?: return null
    return locale.toLanguageTag().takeUnless { locale.language.isEmpty() || it == "und" }
}

internal inline fun <reified T : Enum<T>> enumValue(raw: Any?): T? {
    val name = (raw as? String)?.trim()?.replace('-', '_')?.replace(' ', '_') ?: return null
    return enumValues<T>().firstOrNull { it.name.equals(name, ignoreCase = true) }
}
