// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.content.SharedPreferences
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Locale
import java.util.Properties
import org.lemma.browser.shell.newtab.NewTabPreferences
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** Each shared key has one backing value, also used by the older toolbar and tab accessors. */
internal class SharedBrowserPreferenceStorage(
    private val browser: BrowserPreferenceStorage,
    private val chrome: BrowserPreferenceStorage,
    private val tabs: SharedTabPreferenceFile,
    private val deviceIsSecure: () -> Boolean,
    private val lineLook: () -> Boolean = {
        chrome.readValue(BrowserChromePreferences.KEY_V12_LOOK) == true &&
            chrome.readValue(BrowserChromePreferences.KEY_LINE_LOOK) == true
    },
) : BrowserPreferenceStorage {
    override val privateTabLockAvailable: Boolean get() = deviceIsSecure()

    override fun read(): Map<String, Any?> = buildMap {
        putAll(browser.read())
        val chromeValues = chrome.read()
        val tabValues = tabs.read()
        for ((name, keys) in chromeKeys) {
            remove(name)
            if (keys.first() in chromeValues) put(name, decodeChrome(name, chromeValues))
        }
        for ((name, property) in tabKeys) {
            remove(name)
            if (tabValues.containsKey(property)) put(name, tabValues.getProperty(property))
        }
    }

    /** Seed missing backings from the old separate B32 store. Active chrome and tab choices win. */
    fun previousSharedValues(): Map<String, Any?> {
        val previous = browser.read()
        return sharedKeys.associate { key -> key.id to previous[key.storageId] }.filterValues { it != null }
    }

    private fun effectiveTab(name: String, raw: String?): String? =
        if (raw == null && name == BrowserPreferences.InactiveTabsDays.storageId && lineLook()) "21" else raw

    override fun readValue(name: String): Any? = when {
        name in chromeKeys -> decodeChrome(name, chrome.read())
        name in tabKeys -> effectiveTab(name, tabs.read().getProperty(tabKeys.getValue(name)))
        else -> browser.readValue(name)
    }

    override fun write(values: Map<String, Any?>) {
        val chromeValues = chrome.read()
        val chromeChanges = buildMap {
            for ((name, keys) in chromeKeys) {
                val value = values[name] ?: continue
                if (keys.first() !in chromeValues) putAll(encodeChrome(name, value))
            }
        }
        if (chromeChanges.isNotEmpty()) chrome.write(chromeChanges)

        val tabChanges = values.filterKeys(tabKeys::containsKey)
        if (tabChanges.isNotEmpty()) tabs.change { saved ->
            var changed = false
            for ((name, value) in tabChanges) {
                val property = tabKeys.getValue(name)
                if (value == null || saved.containsKey(property)) continue
                if (name == lockName && value == true && !privateTabLockAvailable) continue
                saved.setProperty(property, encodeTab(name, value))
                changed = true
            }
            changed
        }

        // Commit the schema marker last so a failed backing write can be retried on next launch.
        browser.write(values.filterKeys { it !in chromeKeys && it !in tabKeys })
    }

    override fun changeValue(name: String, replacement: (Any?) -> Any?): BrowserPreferenceChange? = when {
        name in chromeKeys -> changeChrome(name, replacement)
        name in tabKeys -> changeTab(name, replacement)
        else -> browser.changeValue(name, replacement)
    }

    private fun changeChrome(name: String, replacement: (Any?) -> Any?): BrowserPreferenceChange? {
        val keys = chromeKeys.getValue(name)
        val saved = chrome.read()
        val before = keys.associateWith { saved[it] }
        val value = replacement(decodeChrome(name, saved)) ?: return null
        val changes = encodeChrome(name, value)
        val expected = before + changes
        chrome.write(changes)
        return BrowserPreferenceChange {
            val current = chrome.read()
            if (keys.any { current[it] != expected[it] }) return@BrowserPreferenceChange false
            chrome.write(before)
            true
        }
    }

    private fun changeTab(name: String, replacement: (Any?) -> Any?): BrowserPreferenceChange? {
        val property = tabKeys.getValue(name)
        var before: String? = null
        var expected: String? = null
        val changed = tabs.change { saved ->
            before = saved.getProperty(property)
            val value = replacement(effectiveTab(name, before)) ?: return@change false
            if (name == lockName && value == true && !privateTabLockAvailable) {
                throw IOException("Private tab locking requires an Android screen lock")
            }
            val next = encodeTab(name, value)
            saved.setProperty(property, next)
            expected = next
            true
        }
        if (!changed) return null
        return BrowserPreferenceChange {
            tabs.change { saved ->
                if (saved.getProperty(property) != expected) return@change false
                if (name == lockName && before != "false" && !privateTabLockAvailable) return@change false
                val previous = before
                if (previous == null) saved.remove(property) else saved.setProperty(property, previous)
                true
            }
        }
    }

    private companion object {
        val searchName = BrowserPreferences.SearchEngine.storageId
        val shortcutsName = BrowserPreferences.NewTabShortcuts.storageId
        val lockName = BrowserPreferences.LockPrivateTabs.storageId
        const val engine = BrowserChromePreferences.KEY_SEARCH_ENGINE
        const val template = BrowserChromePreferences.KEY_CUSTOM_SEARCH_URL
        val chromeKeys = mapOf(
            BrowserPreferences.AddressBar.storageId to listOf(BrowserChromePreferences.KEY_ADDRESS_BAR_POSITION),
            BrowserPreferences.ToolbarShortcut.storageId to listOf(BrowserChromePreferences.KEY_TOOLBAR_SHORTCUT),
            BrowserPreferences.LineToolbarShortcut.storageId to listOf(BrowserChromePreferences.KEY_LINE_TOOLBAR_SHORTCUT),
            BrowserPreferences.SearchSuggestions.storageId to listOf(BrowserChromePreferences.KEY_SEARCH_SUGGESTIONS),
            searchName to listOf(engine, template),
            shortcutsName to listOf(NewTabPreferences.SHORTCUTS_KEY),
        )
        val tabKeys = listOf(BrowserPreferences.TabGroupsEnabled, BrowserPreferences.InactiveTabsDays,
            BrowserPreferences.CloseTabsAfter, BrowserPreferences.LockPrivateTabs).associate { it.storageId to it.id }
        val sharedKeys = BrowserPreferences.allKeys.filter { it.storageId in chromeKeys || it.storageId in tabKeys }

        fun decodeChrome(name: String, values: Map<String, Any?>): Any? {
            val value = values[chromeKeys.getValue(name).first()]
            return when {
                name == BrowserPreferences.AddressBar.storageId && value == null &&
                    values[BrowserChromePreferences.KEY_V12_LOOK] == true -> "top"
                name == searchName && value == "custom" -> values[template]
                name == shortcutsName && value == "hide" -> NewTabShortcuts.HIDE_SHORTCUTS.name
                else -> value
            }
        }

        fun encodeChrome(name: String, value: Any): Map<String, Any?> {
            val key = chromeKeys.getValue(name).first()
            if (name == searchName && value is String && value.startsWith("custom:")) {
                return mapOf(engine to "custom", template to value.removePrefix("custom:"))
            }
            val previousFormat = when {
                name == shortcutsName && value == NewTabShortcuts.HIDE_SHORTCUTS.name -> "hide"
                value is String -> value.lowercase(Locale.ROOT)
                else -> value
            }
            return mapOf(key to previousFormat)
        }

        fun encodeTab(name: String, value: Any): String = when (name) {
            BrowserPreferences.InactiveTabsDays.storageId, BrowserPreferences.CloseTabsAfter.storageId ->
                requireNotNull(enumValue<TabAge>(value)).days?.toString() ?: "never"
            else -> (value as Boolean).toString()
        }
    }
}

/** Uses the same lock file and atomic replacement protocol as the existing Private process. */
internal class SharedTabPreferenceFile(private val file: File) {
    fun read(): Properties = try {
        load()
    } catch (_: IOException) {
        Properties()
    }

    fun change(update: (Properties) -> Boolean): Boolean {
        val parent = checkNotNull(file.parentFile)
        val lockFile = File(parent, "${file.name}.lock")
        return RandomAccessFile(lockFile, "rw").use { handle ->
            val lock = try {
                handle.channel.tryLock()
            } catch (error: OverlappingFileLockException) {
                throw IOException("Tab preferences are being changed", error)
            } ?: throw IOException("Tab preferences are being changed")
            lock.use locked@{
                val values = load()
                if (!update(values)) return@locked false
                val pending = File.createTempFile(file.name, ".pending", parent)
                try {
                    FileOutputStream(pending).use { stream ->
                        values.store(stream, null)
                        stream.fd.sync()
                    }
                    Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } finally {
                    pending.delete()
                }
                true
            }
        }
    }

    private fun load(): Properties = try {
        Properties().apply { file.inputStream().use(::load) }
    } catch (error: FileNotFoundException) {
        if (file.exists()) throw error
        Properties()
    } catch (error: IllegalArgumentException) {
        throw IOException("Could not read tab preferences", error)
    }
}

internal class AndroidPreferenceStorage(private val preferences: SharedPreferences) : BrowserPreferenceStorage {
    override fun read(): Map<String, Any?> = preferences.all

    override fun write(values: Map<String, Any?>) {
        if (values.isEmpty()) return
        val editor = preferences.edit()
        for ((name, value) in values) {
            when (value) {
                null -> editor.remove(name)
                is Boolean -> editor.putBoolean(name, value)
                is Int -> editor.putInt(name, value)
                is String -> editor.putString(name, value)
                is Set<*> -> editor.putStringSet(name, value.filterIsInstance<String>().toSet())
                else -> error("Unsupported preference value for $name")
            }
        }
        editor.apply()
    }
}
