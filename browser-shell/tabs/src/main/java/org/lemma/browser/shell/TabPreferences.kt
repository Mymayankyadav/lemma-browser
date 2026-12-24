// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.KeyguardManager
import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties

/** Browser tab preferences shared by the Personal and dedicated Private processes. */
class TabPreferences(context: Context) {
    private val app = context.applicationContext
    private val file = TabPreferenceFile(File(app.noBackupFilesDir, "tab-preferences"))

    /** A null value hides the inactivity section regardless of a tab's age. */
    var inactiveTabsDays: Int?
        get() = file.read().inactiveTabsDays
        set(days) {
            require(days == null || days in INACTIVE_TABS_DAYS_OPTIONS)
            file.set(INACTIVE_TABS_DAYS, days?.toString() ?: NEVER)
        }

    internal var forgottenSince: Long?
        get() = file.read().forgottenSince
        set(value) {
            if (value != forgottenSince) file.set(FORGOTTEN_SINCE, value?.toString().orEmpty())
        }

    /** Reserved for the host's close-tabs setting. Null represents Never. */
    var closeTabsAfter: Int?
        get() = file.read().closeTabsAfter
        set(days) {
            require(days == null || days > 0)
            file.set(CLOSE_TABS_AFTER, days?.toString() ?: NEVER)
        }

    var tabGroupsEnabled: Boolean
        get() = file.read().tabGroupsEnabled
        set(enabled) = file.set(TAB_GROUPS_ENABLED, enabled.toString())

    val lockPrivateTabs: Boolean
        get() = isDeviceSecure() && file.read().lockPrivateTabs

    val lockPrivateTabsUnavailableReason: String?
        get() = if (isDeviceSecure()) null else app.getString(R.string.private_tab_lock_needs_screen_lock)

    /** Returns false if enabling needs a screen lock or the preference could not be saved. */
    fun setLockPrivateTabs(enabled: Boolean): Boolean {
        if (enabled && !isDeviceSecure()) return false
        return try {
            file.set(LOCK_PRIVATE_TABS, enabled.toString())
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun isDeviceSecure(): Boolean = app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    companion object {
        internal const val FORGOTTEN_SINCE = "forgotten_since"
        const val INACTIVE_TABS_DAYS = "inactiveTabsDays"
        const val CLOSE_TABS_AFTER = "closeTabsAfter"
        const val LOCK_PRIVATE_TABS = "lockPrivateTabs"
        const val TAB_GROUPS_ENABLED = "tabGroupsEnabled"
        val INACTIVE_TABS_DAYS_OPTIONS: Set<Int> = setOf(7, 14, 21, 30)
        internal const val NEVER = "never"
    }
}

internal class TabPreferenceValues(private val properties: Properties) {
    val forgottenSince: Long?
        get() = properties.getProperty(TabPreferences.FORGOTTEN_SINCE)?.toLongOrNull()?.takeIf { it >= 0 }

    val inactiveTabsDays: Int?
        get() {
            val value = properties.getProperty(TabPreferences.INACTIVE_TABS_DAYS)
            if (value == TabPreferences.NEVER) return null
            return value?.toIntOrNull()?.takeIf { it in TabPreferences.INACTIVE_TABS_DAYS_OPTIONS } ?: 14
        }

    val closeTabsAfter: Int?
        get() = properties.getProperty(TabPreferences.CLOSE_TABS_AFTER)?.toIntOrNull()?.takeIf { it > 0 }

    val lockPrivateTabs: Boolean
        get() = properties.getProperty(TabPreferences.LOCK_PRIVATE_TABS) != "false"

    val tabGroupsEnabled: Boolean
        get() = properties.getProperty(TabPreferences.TAB_GROUPS_ENABLED) != "false"
}

// Atomic replacement permits fresh reads in both processes. The lock serializes read-modify-write.
internal class TabPreferenceFile(private val file: File) {
    fun read(): TabPreferenceValues = TabPreferenceValues(readProperties())

    fun set(key: String, value: String) {
        synchronized(writeLock) {
            val parent = checkNotNull(file.parentFile)
            RandomAccessFile(File(parent, "${file.name}.lock"), "rw").use { lockFile ->
                lockFile.channel.lock().use {
                    val properties = readProperties().apply { setProperty(key, value) }
                    val pending = File.createTempFile(file.name, ".pending", parent)
                    try {
                        FileOutputStream(pending).use { output ->
                            properties.store(output, null)
                            output.fd.sync()
                        }
                        Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                    } finally {
                        pending.delete()
                    }
                }
            }
        }
    }

    private fun readProperties(): Properties = try {
        Properties().apply { file.inputStream().use(::load) }
    } catch (_: IOException) {
        Properties()
    } catch (_: IllegalArgumentException) {
        Properties()
    }

    private companion object {
        val writeLock = Any()
    }
}
