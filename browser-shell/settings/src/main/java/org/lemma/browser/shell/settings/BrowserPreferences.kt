// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.app.KeyguardManager
import android.content.Context
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.settings.Homepage as HomepageValue
import org.lemma.browser.shell.settings.NewTabShortcuts as ShortcutTiles
import org.lemma.browser.shell.settings.SearchEngine as SearchEngineValue
import org.lemma.browser.shell.settings.ToolbarShortcut as Shortcut

/** The stable storage name and the value domain for a browser setting. */
class BrowserPreferenceKey<T : Any> internal constructor(
    val id: String,
    val default: T,
    internal val decode: (Any?) -> T?,
    internal val encode: (T) -> Any,
    internal val legacyNames: List<String> = emptyList(),
) {
    internal val storageId = "browser.preference.$id"

    internal fun migrate(raw: Any?): Any? = decode(raw)?.let(encode)
}

fun interface BrowserPreferenceChange {
    /** Reverses the change once if this preference has not changed in the meantime. */
    fun undo(): Boolean
}

internal interface BrowserPreferenceStorage {
    fun read(): Map<String, Any?>
    fun write(values: Map<String, Any?>)

    val privateTabLockAvailable: Boolean get() = true

    fun readValue(name: String): Any? = read()[name]

    fun changeValue(name: String, replacement: (Any?) -> Any?): BrowserPreferenceChange? {
        val before = readValue(name)
        val value = replacement(before) ?: return null
        write(mapOf(name to value))
        return BrowserPreferenceChange {
            if (readValue(name) != value) return@BrowserPreferenceChange false
            write(mapOf(name to before))
            true
        }
    }
}

/** One store for the personal browser, independent of the view displaying it. */
class BrowserPreferences internal constructor(
    private val storage: BrowserPreferenceStorage,
    legacy: () -> Map<String, Any?> = { emptyMap() },
) {
    private val lock = Any()
    private val listeners = mutableListOf<(BrowserPreferenceKey<*>) -> Unit>()
    private val revisions = mutableMapOf<BrowserPreferenceKey<*>, Long>()
    private var revision = 0L

    init {
        val values = storage.read()
        if ((values[SchemaId] as? Int ?: 0) < SchemaVersion) {
            val previous = legacy() + values
            val changes = buildMap {
                for (key in allKeys) {
                    if (key.storageId in values) continue
                    val oldValue = sequenceOf(key.id).plus(key.legacyNames)
                        .mapNotNull { key.migrate(previous[it]) }.firstOrNull()
                    if (oldValue != null) put(key.storageId, oldValue)
                }
                put(SchemaId, SchemaVersion)
            }
            try {
                storage.write(changes)
            } catch (_: IOException) {
                // A shared tab write can be busy in the Private process. Keep the version for retry.
            }
        }
    }

    operator fun <T : Any> get(key: BrowserPreferenceKey<T>): T = synchronized(lock) { read(key) }

    internal val privateTabLockAvailable: Boolean get() = storage.privateTabLockAvailable

    fun <T : Any> set(key: BrowserPreferenceKey<T>, value: T): BrowserPreferenceChange? = update(key) { value }

    fun <T : Any> update(key: BrowserPreferenceKey<T>, change: (T) -> T): BrowserPreferenceChange? {
        val (restore, savedRevision) = synchronized(lock) {
            val restore = storage.changeValue(key.storageId) { raw ->
                val old = key.decode(raw) ?: key.default
                val next = requireNotNull(key.decode(key.encode(change(old)))) { "Invalid value for ${key.id}" }
                if (old == next) null else key.encode(next)
            } ?: return null
            restore to noteChange(key)
        }
        notifyChanged(key)
        return BrowserPreferenceChange {
            synchronized(lock) {
                if (revisions[key] != savedRevision || !restore.undo()) return@BrowserPreferenceChange false
                noteChange(key)
            }
            notifyChanged(key)
            true
        }
    }

    /** Observers read the new value synchronously on the thread that made the change. */
    fun observe(observer: (BrowserPreferenceKey<*>) -> Unit): AutoCloseable {
        synchronized(lock) { listeners.add(observer) }
        return AutoCloseable { synchronized(lock) { listeners.remove(observer) } }
    }

    private fun <T : Any> read(key: BrowserPreferenceKey<T>): T =
        key.decode(storage.readValue(key.storageId)) ?: key.default

    private fun noteChange(key: BrowserPreferenceKey<*>): Long {
        revision += 1
        revisions[key] = revision
        return revision
    }

    private fun notifyChanged(key: BrowserPreferenceKey<*>) {
        val active = synchronized(lock) { listeners.toList() }
        active.forEach { it(key) }
    }

    companion object {
        internal const val StoreName = "browser_preferences"
        internal const val SchemaId = "browser.preferences.schema"
        internal const val SchemaVersion = 3
        private val instances = WeakHashMap<Context, BrowserPreferences>()

        @JvmStatic
        @Synchronized
        fun from(context: Context): BrowserPreferences {
            val app = context.applicationContext
            return instances.getOrPut(app) {
                val backing = SharedBrowserPreferenceStorage(
                    AndroidPreferenceStorage(app.getSharedPreferences(StoreName, Context.MODE_PRIVATE)),
                    AndroidPreferenceStorage(app.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)),
                    SharedTabPreferenceFile(File(app.noBackupFilesDir, "tab-preferences")),
                    deviceIsSecure = { app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true },
                    lineLook = { BrowserChromePreferences(app).lineLook },
                )
                BrowserPreferences(backing, backing::previousSharedValues)
            }
        }

        val SearchEngine = BrowserPreferenceKey<SearchEngineValue>(
            "searchEngine", SearchEngineValue.BuiltIn(BuiltInSearchEngine.GOOGLE),
            decode = { raw ->
                val value = raw as? String
                enumValue<BuiltInSearchEngine>(value)?.let { SearchEngineValue.BuiltIn(it) }
                    ?: value?.removePrefix("custom:")?.let { SearchEngineValue.Custom.parse(it) }
            },
            encode = { value ->
                when (value) {
                    is SearchEngineValue.BuiltIn -> value.engine.name
                    is SearchEngineValue.Custom -> "custom:${value.template}"
                }
            },
        )
        val SearchSuggestions = boolean("searchSuggestions", false, "suggestionsEnabled")
        val AddressBar = choice("addressBarPosition", AddressBarPosition.BOTTOM, "addressBar")
        val ToolbarShortcut = choice("toolbarShortcut", Shortcut.FORWARD)
        val LineToolbarShortcut = choice("lineToolbarShortcut", Shortcut.PERSONAL_OR_PRIVATE)
        val Homepage = BrowserPreferenceKey<HomepageValue>(
            "homepage", HomepageValue.LemmaNewTab,
            decode = { raw ->
                when (val value = (raw as? String)?.trim()) {
                    "LEMMA_NEW_TAB", "lemma" -> HomepageValue.LemmaNewTab
                    "BLANK", "blank", "about:blank" -> HomepageValue.Blank
                    else -> value?.removePrefix("url:")?.let { HomepageValue.Url.parse(it) }
                }
            },
            encode = { value ->
                when (value) {
                    HomepageValue.LemmaNewTab -> "LEMMA_NEW_TAB"
                    HomepageValue.Blank -> "BLANK"
                    is HomepageValue.Url -> "url:${value.value}"
                }
            },
        )
        val NewTabShortcuts = choice("newTabShortcuts", ShortcutTiles.MOST_VISITED)
        val OpenLemmaLinksIn = choice("openLemmaLinksIn", LemmaLinkTarget.MINI_BROWSER)

        val TabGroupsEnabled = boolean("tabGroupsEnabled", true)
        val InactiveTabsDays = tabAge("inactiveTabsDays", TabAge.DAYS_14)
        val CloseTabsAfter = tabAge("closeTabsAfter", TabAge.NEVER)
        val LockPrivateTabs = boolean("lockPrivateTabs", true)

        val DeleteDataOnExit = boolean("deleteBrowsingDataOnExit", false)
        val SafeBrowsing = choice("safeBrowsing", SafeBrowsingMode.STANDARD)
        val HttpsOnly = boolean("httpsOnly", true, "httpsOnlyMode")
        val HttpsOnlyExceptions = origins("httpsOnlyExceptions", scheme = "http")
        val TrackingProtection = choice("trackingProtection", TrackingProtectionMode.STANDARD)
        val TrackingExceptions = origins("trackingProtectionExceptions")
        val ThirdPartyCookies = choice("thirdPartyCookies", ThirdPartyCookieMode.ALLOW)
        val GlobalPrivacyControl = boolean("globalPrivacyControl", false)
        val SecureDns = BrowserPreferenceKey<SecureDnsMode>("secureDns", SecureDnsMode.Off, decode = { raw ->
            when (val value = raw as? String) {
                "OFF", "off" -> SecureDnsMode.Off
                "AUTOMATIC", "automatic" -> SecureDnsMode.Automatic
                else -> value?.removePrefix("provider:")?.let { SecureDnsMode.Provider.parse(it) }
            }
        }, encode = { value ->
            when (value) {
                SecureDnsMode.Off -> "OFF"
                SecureDnsMode.Automatic -> "AUTOMATIC"
                is SecureDnsMode.Provider -> "provider:${value.endpoint}"
            }
        })

        private val permissionDefaults = SitePermission.entries.associateWith { permission ->
            val default = when (permission) {
                SitePermission.JAVASCRIPT, SitePermission.SOUND, SitePermission.STORAGE -> PermissionState.ON
                SitePermission.POP_UPS, SitePermission.NOTIFICATIONS -> PermissionState.OFF
                else -> PermissionState.ASK
            }
            choice("site.${permission.name.lowercase(Locale.ROOT)}.default", default)
        }
        private val permissionOverrides = SitePermission.entries.associateWith { permission ->
            BrowserPreferenceKey("site.${permission.name.lowercase(Locale.ROOT)}.exceptions", SitePermissionExceptions.EMPTY,
                decode = { raw -> readList(raw)?.let(SitePermissionExceptions::read) },
                encode = { value -> value.entries.mapTo(linkedSetOf()) { (origin, state) -> "${origin.value}\t${state.name}" } },
            )
        }

        fun permissionDefault(permission: SitePermission): BrowserPreferenceKey<PermissionState> =
            permissionDefaults.getValue(permission)

        /** Same storage key as the old settings page. Only an absent value defaults to Ask. */
        internal val LineNoticeDefault = permissionDefault(SitePermission.NOTIFICATIONS).let { prior ->
            BrowserPreferenceKey(prior.id, PermissionState.ASK, decode = { raw ->
                if (raw == null) PermissionState.ASK else prior.decode(raw) ?: PermissionState.OFF
            }, encode = prior.encode)
        }

        fun permissionExceptions(permission: SitePermission): BrowserPreferenceKey<SitePermissionExceptions> =
            permissionOverrides.getValue(permission)

        val DownloadLocation = BrowserPreferenceKey("downloadLocation", "Downloads",
            decode = { raw -> (raw as? String)?.trim()?.takeUnless(String::isEmpty) }, encode = { it })
        val AskWhereToSave = boolean("askWhereToSave", false)
        val OpenPdfsIn = choice("openPdfsIn", PdfViewer.LEMMA_READER)

        val TextSizePercent = BrowserPreferenceKey("textSizePercent", 100,
            decode = { raw -> asInt(raw)?.takeIf { it in 50..300 && it % 10 == 0 } }, encode = { it })
        val ForceEnableZoom = boolean("forceEnableZoom", false)
        val ReaderViewSuggestion = boolean("readerViewSuggestion", true)
        val ShowCaptions = boolean("showCaptions", false)

        val TranslatePages = choice("translatePages", TranslationMode.OFFER)
        val ReadingLanguages = BrowserPreferenceKey<Set<String>>("readingLanguages", emptySet(),
            decode = { raw -> readList(raw)?.mapNotNullTo(linkedSetOf()) { (it as? String)?.let(::browserLanguageTag) }
                ?.let(Collections::unmodifiableSet) }, encode = { it.toSet() })

        val Autoplay = choice("autoplay", AutoplayMode.BLOCK_AUDIBLE)
        val BackgroundPlay = boolean("backgroundPlay", true)
        val PictureInPictureOnLeave = boolean("pictureInPictureOnLeave", true)

        val DefaultChat = choice("defaultChat", AskChat.CLAUDE)
        val AskShares = choice("askSharesByDefault", AskSharing.NOTHING)
        val ScreenshotsInAsk = boolean("screenshotsInAsk", false)

        internal val allKeys: List<BrowserPreferenceKey<*>> = listOf(
            SearchEngine, SearchSuggestions, AddressBar, ToolbarShortcut, LineToolbarShortcut, Homepage, NewTabShortcuts, OpenLemmaLinksIn,
            TabGroupsEnabled, InactiveTabsDays, CloseTabsAfter, LockPrivateTabs, DeleteDataOnExit, SafeBrowsing, HttpsOnly,
            HttpsOnlyExceptions, TrackingProtection, TrackingExceptions, ThirdPartyCookies, GlobalPrivacyControl, SecureDns,
            DownloadLocation, AskWhereToSave, OpenPdfsIn, TextSizePercent, ForceEnableZoom, ReaderViewSuggestion, ShowCaptions,
            TranslatePages, ReadingLanguages, Autoplay, BackgroundPlay, PictureInPictureOnLeave, DefaultChat, AskShares,
            ScreenshotsInAsk,
        ) + permissionDefaults.values + permissionOverrides.values
    }
}

private fun boolean(id: String, default: Boolean, vararg legacy: String) = BrowserPreferenceKey(id, default,
    decode = { raw ->
        when (raw) {
            is Boolean -> raw
            0, "0", "off", "false" -> false
            1, "1", "on", "true" -> true
            else -> null
        }
    }, encode = { it }, legacyNames = legacy.toList(),
)

private inline fun <reified T : Enum<T>> choice(id: String, default: T, vararg legacy: String) =
    BrowserPreferenceKey(id, default, ::enumValue, { it.name }, legacy.toList())

private fun tabAge(id: String, default: TabAge) = BrowserPreferenceKey(id, default,
    decode = { raw ->
        enumValue<TabAge>(raw) ?: asInt(raw)?.let { days ->
            if (days == 0) TabAge.NEVER else TabAge.entries.firstOrNull { it.days == days }
        }
    }, encode = { it.name },
)

private fun origins(id: String, scheme: String? = null) = BrowserPreferenceKey(id, OriginExceptions.EMPTY,
    decode = { raw -> readList(raw)?.let { OriginExceptions.read(it, scheme) } },
    encode = { value -> value.origins.mapTo(linkedSetOf(), BrowserOrigin::value) },
)

private fun asInt(raw: Any?): Int? = when (raw) {
    is Int -> raw
    is String -> raw.trim().toIntOrNull()
    else -> null
}

private fun readList(raw: Any?): Iterable<*>? = when (raw) {
    is Iterable<*> -> raw
    is String -> raw.lineSequence().asIterable()
    else -> null
}
