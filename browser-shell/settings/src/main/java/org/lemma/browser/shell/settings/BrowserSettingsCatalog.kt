// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.lemma.browser.shell.chrome.LineAddressChoice
import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.app.Activity
import org.lemma.browser.approvals.look.*
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.autofill.AutofillManager
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.BuildConfig as GeckoBuild
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal class BrowserSettingsCatalog(
    private val activity: Activity,
    private val preferences: BrowserPreferences,
    private val host: BrowserSettingsHost,
    private val editors: SettingsEditors,
    private val safeBrowsingStatus: () -> SafeBrowsingStatus? = { host.safeBrowsing },
) {
    fun groups(): List<SettingGroup> = if (host.privateMode) privateGroups() else listOf(
        group(R.string.b32_settings_basics, basics()),
        group(R.string.b32_settings_tabs, tabs()),
        group(R.string.b32_settings_privacy, privacy()),
        group(R.string.b32_settings_site_settings, sitePermissions()),
        group(R.string.b32_settings_passwords, passwords()),
        group(R.string.b32_settings_downloads, downloads()),
        group(R.string.b32_settings_accessibility, accessibility()),
        group(R.string.b32_settings_languages, languages()),
        group(R.string.b32_settings_media, media()),
        group(R.string.b32_settings_ai, assistant()),
        group(R.string.b32_settings_about, about()),
    ).filter { it.rows.isNotEmpty() }

    private fun privateGroups(): List<SettingGroup> = listOf(
        group(R.string.b32_settings_privacy, listOf(
            row(R.string.b32_settings_https_only, { str(R.string.b32_settings_https_private) }),
            row(R.string.b32_settings_tracking, { str(R.string.b32_settings_tracking_private) }),
            row(R.string.b32_settings_third_party_cookies, { str(R.string.b32_settings_third_party_private) }),
        )),
        group(R.string.b32_settings_about, about()),
    )

    private fun basics(): List<SettingRow> = buildList {
        add(engine())
        add(toggle(R.string.b32_settings_search_suggestions, BrowserPreferences.SearchSuggestions,
            additional = R.string.b32_settings_suggestions_private))
        if (BrowserChromePreferences(activity).v12Look) {
            add(choice(R.string.b46_address_row, BrowserPreferences.AddressBar, options(
                AddressBarPosition.TOP to R.string.b32_settings_top, AddressBarPosition.BOTTOM to R.string.b32_settings_bottom,
            ), keywords = listOf("omnibox", "toolbar position")))
            if (BrowserChromePreferences(activity).lineLook) {
                val profiles = ToolbarShortcut.PERSONAL_OR_PRIVATE to str(R.string.line_address_profiles)
                val choices = LineAddressChoice.entries.map { it.shortcut to str(it.label) }
                add(choice(R.string.line_address_button, BrowserPreferences.LineToolbarShortcut, listOf(profiles) + choices))
            }
        } else {
            add(choice(R.string.b32_settings_address_bar, BrowserPreferences.AddressBar, options(
                AddressBarPosition.BOTTOM to R.string.b32_settings_bottom, AddressBarPosition.TOP to R.string.b32_settings_top,
            ), keywords = listOf("omnibox", "toolbar position")))
            add(choice(R.string.b32_settings_toolbar_shortcut, BrowserPreferences.ToolbarShortcut, toolbarOptions(),
                fallback = ToolbarShortcut.FORWARD))
        }
        add(homepage())
        if (host.newTabShortcutsAvailable) add(choice(R.string.b32_settings_new_tab_shortcuts, BrowserPreferences.NewTabShortcuts,
            options(NewTabShortcuts.MOST_VISITED to R.string.b32_settings_most_visited,
                NewTabShortcuts.MY_SHORTCUTS to R.string.b32_settings_my_shortcuts,
                NewTabShortcuts.HIDE_SHORTCUTS to R.string.b32_settings_hide_shortcuts)))
        add(row(R.string.b32_settings_default_browser, ::defaultBrowser, listOf("Android", "browser role"), ::openBrowserRole))
        if (host.linkTargets.isNotEmpty()) add(choice(R.string.b32_settings_open_links, BrowserPreferences.OpenLemmaLinksIn,
            options(LemmaLinkTarget.MINI_BROWSER to R.string.b32_settings_mini_browser,
                LemmaLinkTarget.FULL_BROWSER to R.string.b32_settings_full_browser,
                LemmaLinkTarget.ASK_EACH_TIME to R.string.b32_settings_ask_each_time).filter { it.first in host.linkTargets },
            fallback = LemmaLinkTarget.FULL_BROWSER))
        link(R.string.b32_settings_qr, host.qrCodes)?.let(::add)
    }

    private fun tabs(): List<SettingRow> = buildList {
        if (TabSetting.GROUPS in host.tabSettings) add(toggle(R.string.b32_settings_tab_groups, BrowserPreferences.TabGroupsEnabled))
        val ages = TabAge.entries.map { age -> age to (age.days?.let { str(R.string.b32_settings_days, it) }
            ?: str(R.string.b32_settings_never)) }
        if (TabSetting.INACTIVE in host.tabSettings) add(choice(R.string.b32_settings_inactive_tabs, BrowserPreferences.InactiveTabsDays, ages))
        if (TabSetting.CLOSE_AFTER in host.tabSettings) add(choice(R.string.b32_settings_close_tabs, BrowserPreferences.CloseTabsAfter, ages))
        if (TabSetting.PRIVATE_LOCK in host.tabSettings) {
            val title = str(R.string.b32_settings_lock_private_tabs)
            val key = BrowserPreferences.LockPrivateTabs
            val checked = { preferences.privateTabLockAvailable && preferences[key] }
            add(SettingRow(title, summary = {
                if (preferences.privateTabLockAvailable) onOff(checked())
                else str(R.string.private_tab_lock_needs_screen_lock)
            }, keywords = listOf("biometric", "fingerprint", "PIN", "incognito"), checked = checked,
                open = { editors.save(key, !checked(), title) }, canOpen = { preferences.privateTabLockAvailable }))
        }
    }

    private fun privacy(): List<SettingRow> = buildList {
        link(R.string.b32_settings_delete_data, host.deleteBrowsingData, listOf("clear history", "cache", "cookies"))?.let(::add)
        if (host.deleteDataOnExitAvailable) add(toggle(R.string.b32_settings_delete_on_exit, BrowserPreferences.DeleteDataOnExit))
        add(safeBrowsing())
        add(toggle(R.string.b32_settings_https_only, BrowserPreferences.HttpsOnly, additional = R.string.b32_settings_https_private,
            keywords = listOf("secure connections", "insecure http")))
        add(originExceptions(R.string.b32_settings_https_exceptions, BrowserPreferences.HttpsOnlyExceptions, true))
        add(choice(R.string.b32_settings_tracking, BrowserPreferences.TrackingProtection, trackingOptions(),
            additional = R.string.b32_settings_tracking_private, keywords = listOf("tracking protection", "ETP")))
        add(originExceptions(R.string.b32_settings_tracking_exceptions, BrowserPreferences.TrackingExceptions, false))
        add(choice(R.string.b32_settings_third_party_cookies, BrowserPreferences.ThirdPartyCookies, options(
            ThirdPartyCookieMode.ALLOW to R.string.b32_settings_allow, ThirdPartyCookieMode.BLOCK to R.string.b32_settings_block,
        ), additional = R.string.b32_settings_third_party_private))
        add(toggle(R.string.b32_settings_gpc, BrowserPreferences.GlobalPrivacyControl,
            keywords = listOf("Global Privacy Control", "GPC", "do not sell")))
        add(secureDns())
    }

    private fun sitePermissions(): List<SettingRow> = buildList {
        for ((permission, label) in options(
            SitePermission.LOCATION to R.string.b32_settings_permission_location,
            SitePermission.CAMERA to R.string.b32_settings_permission_camera,
            SitePermission.MICROPHONE to R.string.b32_settings_permission_microphone,
            SitePermission.NOTIFICATIONS to R.string.b32_settings_permission_notifications,
            SitePermission.POP_UPS to R.string.b32_settings_permission_pop_ups,
            SitePermission.SOUND to R.string.b32_settings_permission_sound,
            SitePermission.AUTOPLAY to R.string.b32_settings_permission_autoplay,
            SitePermission.PROTECTED_CONTENT to R.string.b32_settings_permission_protected_content,
            SitePermission.CLIPBOARD to R.string.b32_settings_permission_clipboard,
            SitePermission.JAVASCRIPT to R.string.b32_settings_permission_javascript,
            SitePermission.STORAGE to R.string.b32_settings_permission_storage,
        )) {
            val notices = BrowserChromePreferences(activity).lineLook && permission == SitePermission.NOTIFICATIONS
            if (!notices && permission == SitePermission.NOTIFICATIONS) {
                add(SettingRow(label, { str(R.string.b32_settings_notifications_unsupported) }, listOf("website push")))
                continue
            }
            val shown = if (notices) str(R.string.line_notice_while_open) else label
            val key = if (notices) BrowserPreferences.LineNoticeDefault else BrowserPreferences.permissionDefault(permission)
            val states = when (permission) {
                SitePermission.JAVASCRIPT -> listOf(PermissionState.ON, PermissionState.OFF)
                SitePermission.NOTIFICATIONS -> listOf(PermissionState.ASK, PermissionState.OFF)
                else -> PermissionState.entries
            }.map { it to permissionStateLabel(activity, it) }
            val defaultValue = {
                if (permission == SitePermission.AUTOPLAY) autoplayLabel(preferences[BrowserPreferences.Autoplay])
                else permissionStateLabel(activity, preferences[key])
            }
            add(SettingRow(shown,
                summary = defaultValue,
                keywords = listOf("permissions", "defaults", "exceptions"),
                open = {
                    editors.permission(shown, permission, defaultValue(), changeDefault = {
                        if (permission == SitePermission.AUTOPLAY) editors.choose(label, BrowserPreferences.Autoplay, autoplayOptions())
                        else editors.choose(shown, key, states)
                    }, states = states)
                },
            ))
        }
        add(row(R.string.b32_settings_ads, {
            str(R.string.b32_settings_ads_summary, trackingLabel(preferences[BrowserPreferences.TrackingProtection]))
        }, listOf("advertising", "ad blocker")) {
            editors.choose(str(R.string.b32_settings_tracking), BrowserPreferences.TrackingProtection, trackingOptions())
        })
    }

    private fun passwords(): List<SettingRow> = listOf(
        row(R.string.b32_settings_password_manager, ::autofillSummary, listOf("Android Autofill", "passwords", "passkeys"), ::openAutofill),
        row(R.string.b32_settings_autofill_addresses, { str(R.string.b32_settings_autofill_addresses_summary) }),
        row(R.string.b32_settings_saved_passwords, { str(R.string.b32_settings_saved_passwords_summary) }),
    )

    private fun downloads(): List<SettingRow> = buildList {
        val downloads = host.downloads
        val chooseLocation = downloads?.chooseLocation?.let { picker ->
            { picker { location -> activity.runOnUiThread {
                if (location.isNotBlank()) editors.save(BrowserPreferences.DownloadLocation, location,
                    str(R.string.b32_settings_download_location))
            } } }
        }
        add(row(R.string.b32_settings_download_location, {
            val location = preferences[BrowserPreferences.DownloadLocation]
            downloads?.locationLabel?.invoke(location) ?: location
        }, open = chooseLocation))
        if (downloads?.askWhereToSaveAvailable == true) add(toggle(R.string.b32_settings_save_downloads, BrowserPreferences.AskWhereToSave))
        if (downloads != null && downloads.pdfViewers.isNotEmpty()) add(choice(R.string.b32_settings_open_pdfs, BrowserPreferences.OpenPdfsIn,
            options(PdfViewer.LEMMA_READER to R.string.b32_settings_lemma_reader,
                PdfViewer.ANDROID_VIEWER to R.string.b32_settings_android_viewer).filter { it.first in downloads.pdfViewers },
            fallback = PdfViewer.ANDROID_VIEWER))
    }

    private fun accessibility(): List<SettingRow> = buildList {
        add(row(R.string.b32_settings_text_size, { str(R.string.b32_settings_percent, preferences[BrowserPreferences.TextSizePercent]) },
            listOf("font size", "scaling", "magnify")) { editors.textSize(str(R.string.b32_settings_text_size)) })
        add(toggle(R.string.b32_settings_force_zoom, BrowserPreferences.ForceEnableZoom, keywords = listOf("pinch zoom")))
        if (host.reader?.suggestionAvailable == true) add(toggle(R.string.b32_settings_reader_suggestion, BrowserPreferences.ReaderViewSuggestion))
        add(toggle(R.string.b32_settings_captions, BrowserPreferences.ShowCaptions,
            keywords = listOf("subtitles", "closed captions", "WebVTT")))
    }

    private fun languages(): List<SettingRow> = buildList {
        host.translations?.let { translations ->
            add(choice(R.string.b32_settings_translate_pages, BrowserPreferences.TranslatePages, options(
                TranslationMode.OFFER to R.string.b32_settings_offer_translation,
                TranslationMode.ALWAYS to R.string.b32_settings_always_translate,
                TranslationMode.NEVER to R.string.b32_settings_never,
            )))
            add(row(R.string.b32_settings_downloaded_models, translations.downloadedModels.currentValue,
                listOf("offline translation"), translations.downloadedModels.open))
        }
        add(row(R.string.b32_settings_reading_languages, {
            preferences[BrowserPreferences.ReadingLanguages].sorted().joinToString(", ", transform = ::languageLabel)
                .ifEmpty { str(R.string.b32_settings_device_languages) }
        }, listOf("Accept-Language", "languages")) { editors.languages(str(R.string.b32_settings_reading_languages)) })
    }

    private fun media(): List<SettingRow> = buildList {
        add(choice(R.string.b32_settings_permission_autoplay, BrowserPreferences.Autoplay, autoplayOptions()))
        if (host.backgroundPlayAvailable) add(toggle(R.string.b32_settings_background_play, BrowserPreferences.BackgroundPlay))
        if (host.pictureInPictureAvailable) add(toggle(R.string.b32_settings_picture_in_picture, BrowserPreferences.PictureInPictureOnLeave,
            keywords = listOf("PiP", "floating video")))
    }

    private fun assistant(): List<SettingRow> = buildList {
        if (host.defaultChatChoices.isNotEmpty()) add(choice(R.string.b32_settings_default_chat, BrowserPreferences.DefaultChat,
            options(AskChat.CLAUDE to R.string.b32_settings_claude, AskChat.CHATGPT to R.string.b32_settings_chatgpt)
                .filter { it.first in host.defaultChatChoices }))
        if (host.askSharingAvailable) add(choice(R.string.b32_settings_ask_shares, BrowserPreferences.AskShares, options(
            AskSharing.NOTHING to R.string.b32_settings_share_nothing, AskSharing.SELECTION to R.string.b32_settings_share_selection,
            AskSharing.VISIBLE_TEXT to R.string.b32_settings_share_visible_text, AskSharing.PAGE_MAP to R.string.b32_settings_share_page_map,
        ), keywords = listOf("page context")))
        if (host.askScreenshotsAvailable) add(toggle(R.string.b32_settings_ask_screenshots, BrowserPreferences.ScreenshotsInAsk,
            additional = R.string.b32_settings_blurred_fields))
        link(R.string.b32_settings_watch_filters, host.watchFilters)?.let(::add)
        link(R.string.b32_settings_browser_safety, host.browserSafety)?.let(::add)
        link(R.string.b32_settings_site_access, host.siteAccess, listOf("Claude permissions", "revoke"))?.let(::add)
        link(R.string.b32_settings_media_save_rules, host.mediaSaveRules)?.let(::add)
    }

    private fun about(): List<SettingRow> = listOf(
        row(R.string.b32_settings_gecko_version, {
            str(R.string.b32_settings_engine_version_format, GeckoBuild.MOZ_APP_VERSION, GeckoBuild.MOZ_APP_BUILDID)
        }, listOf("engine", "Firefox")),
        row(R.string.b32_settings_gecko_build, { describeDate(GeckoBuild.MOZ_APP_BUILDID.take(8), DateTimeFormatter.BASIC_ISO_DATE) }),
        row(R.string.b32_settings_security_patch, {
            // Mozilla's published security advisory for the engine release shipped in this artifact.
            // https://www.mozilla.org/en-US/security/advisories/mfsa2025-87/
            if (GeckoBuild.MOZ_APP_BUILDID == "20251124145406") describeDate("2025-11-11") else str(R.string.b32_settings_unknown)
        }),
        row(R.string.b32_settings_android_security_patch, { describeDate(Build.VERSION.SECURITY_PATCH) }),
        row(R.string.b32_settings_licences, { str(R.string.b32_settings_licence_summary) }, listOf("licenses", "open source")) {
            editors.actions(str(R.string.b32_settings_licences), listOf(
                str(R.string.b32_settings_licence_lemma) to { openWeb("https://github.com/Mymayankyadav/lemma-browser/blob/main/LICENSE") },
                str(R.string.b32_settings_licence_mozilla) to { openWeb("https://searchfox.org/mozilla-release/source/toolkit/content/license.html") },
                str(R.string.b32_settings_licence_androidx) to { openWeb("https://www.apache.org/licenses/LICENSE-2.0") },
            ))
        },
    )

    private fun engine(): SettingRow {
        val title = str(R.string.b32_settings_search_engine)
        val options = options(BuiltInSearchEngine.GOOGLE to R.string.b32_settings_google,
            BuiltInSearchEngine.DUCKDUCKGO to R.string.b32_settings_duckduckgo, BuiltInSearchEngine.BING to R.string.b32_settings_bing,
            BuiltInSearchEngine.BRAVE to R.string.b32_settings_brave, BuiltInSearchEngine.ECOSIA to R.string.b32_settings_ecosia,
            BuiltInSearchEngine.STARTPAGE to R.string.b32_settings_startpage)
        val labels = options.toMap()
        val custom = str(R.string.b32_settings_custom_engine)
        val key = BrowserPreferences.SearchEngine
        return SettingRow(title, summary = {
            when (val value = preferences[key]) {
                is SearchEngine.BuiltIn -> labels.getValue(value.engine)
                is SearchEngine.Custom -> pair(custom, value.template)
            }
        }, keywords = labels.values.toList() + custom, open = {
            val current = preferences[key]
            editors.choose(title, options.map { (engine, label) ->
                val value = SearchEngine.BuiltIn(engine)
                SettingsEditors.Choice(label, value == current) { editors.save(key, value, title) }
            } + SettingsEditors.Choice(custom, current is SearchEngine.Custom) {
                editors.entry(custom, R.string.b32_settings_search_template, (current as? SearchEngine.Custom)?.template.orEmpty(),
                    R.string.b32_settings_invalid_template) { input ->
                    val value = SearchEngine.Custom.parse(input) ?: return@entry false
                    editors.save(key, value, title)
                    true
                }
            })
        })
    }

    private fun homepage(): SettingRow {
        val title = str(R.string.b32_settings_homepage)
        val lemma = str(R.string.b32_settings_lemma_new_tab)
        val custom = str(R.string.b32_settings_custom_url)
        val blank = str(R.string.b32_settings_blank)
        val key = BrowserPreferences.Homepage
        return SettingRow(title, summary = {
            when (val value = preferences[key]) {
                Homepage.LemmaNewTab -> lemma
                Homepage.Blank -> blank
                is Homepage.Url -> value.value
            }
        }, keywords = listOf(lemma, custom, blank, "home page", "startup"), open = {
            val current = preferences[key]
            editors.choose(title, listOf(
                SettingsEditors.Choice(lemma, current == Homepage.LemmaNewTab) { editors.save(key, Homepage.LemmaNewTab, title) },
                SettingsEditors.Choice(custom, current is Homepage.Url) {
                    editors.entry(custom, R.string.b32_settings_web_address, (current as? Homepage.Url)?.value.orEmpty(),
                        R.string.b32_settings_invalid_url) { input ->
                        val value = Homepage.Url.parse(input) ?: return@entry false
                        editors.save(key, value, title)
                        true
                    }
                },
                SettingsEditors.Choice(blank, current == Homepage.Blank) { editors.save(key, Homepage.Blank, title) },
            ))
        })
    }

    private fun safeBrowsing(): SettingRow {
        val title = str(R.string.b32_settings_safe_browsing)
        val key = BrowserPreferences.SafeBrowsing
        val options = options(SafeBrowsingMode.STANDARD to R.string.b32_settings_standard,
            SafeBrowsingMode.OFF to R.string.b32_settings_off)
        val labels = options.toMap()
        return SettingRow(title, summary = {
            when (val status = safeBrowsingStatus()) {
                is SafeBrowsingStatus.Available -> pair(labels.getValue(preferences[key]), status.provider)
                is SafeBrowsingStatus.Unavailable -> pair(onOff(false), status.reason)
                null -> pair(onOff(false), str(R.string.b32_settings_safe_browsing_unavailable))
            }
        }, keywords = listOf("phishing", "malware") + labels.values,
            open = { editors.choose(title, key, options) },
            canOpen = { safeBrowsingStatus() is SafeBrowsingStatus.Available })
    }

    private fun secureDns(): SettingRow {
        val title = str(R.string.b32_settings_secure_dns)
        val automatic = str(R.string.b32_settings_automatic)
        val custom = str(R.string.b32_settings_provider)
        val off = onOff(false)
        val key = BrowserPreferences.SecureDns
        return SettingRow(title, summary = {
            when (val value = preferences[key]) {
                SecureDnsMode.Off -> off
                SecureDnsMode.Automatic -> automatic
                is SecureDnsMode.Provider -> value.endpoint
            }
        }, keywords = listOf("DNS over HTTPS", "DoH", automatic, custom, off), open = {
            val current = preferences[key]
            editors.choose(title, listOf(
                SettingsEditors.Choice(off, current == SecureDnsMode.Off) { editors.save(key, SecureDnsMode.Off, title) },
                SettingsEditors.Choice(automatic, current == SecureDnsMode.Automatic) { editors.save(key, SecureDnsMode.Automatic, title) },
                SettingsEditors.Choice(custom, current is SecureDnsMode.Provider) {
                    editors.entry(custom, R.string.b32_settings_dns_endpoint, (current as? SecureDnsMode.Provider)?.endpoint.orEmpty(),
                        R.string.b32_settings_dns_invalid) { input ->
                        val value = SecureDnsMode.Provider.parse(input) ?: return@entry false
                        editors.save(key, value, title)
                        true
                    }
                },
            ))
        })
    }

    private fun defaultBrowser(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roles = activity.getSystemService(RoleManager::class.java)
            if (roles?.isRoleHeld(RoleManager.ROLE_BROWSER) == true) return str(R.string.b32_settings_default_browser_yes)
        }
        if (!canHandleWebLinks()) return str(R.string.b32_settings_default_browser_unavailable)
        val handler = activity.packageManager.resolveActivity(webIntent(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        if (handler == activity.packageName) return str(R.string.b32_settings_default_browser_yes)
        return str(if (handler == null || handler == "android") R.string.b32_settings_default_browser_none else R.string.b32_settings_default_browser_no)
    }

    private fun openBrowserRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canHandleWebLinks()) {
            val roles = activity.getSystemService(RoleManager::class.java)
            if (roles?.isRoleAvailable(RoleManager.ROLE_BROWSER) == true && !roles.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                if (start(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER), BrowserRoleRequest)) return
            }
        }
        openAndroidSettings(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
    }

    private fun canHandleWebLinks(): Boolean = listOf("http", "https").all { scheme ->
        activity.packageManager.queryIntentActivities(webIntent(scheme).setPackage(activity.packageName),
            PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
    }

    private fun webIntent(scheme: String = "https"): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://example.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE)

    private fun autofillSummary(): String {
        val manager = activity.getSystemService(AutofillManager::class.java)
        if (manager?.isAutofillSupported != true) return str(R.string.b32_settings_autofill_unavailable)
        if (!manager.isEnabled) return str(R.string.b32_settings_autofill_off)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val component = manager.autofillServiceComponentName
            if (component != null) {
                val label = runCatching {
                    @Suppress("DEPRECATION")
                    activity.packageManager.getServiceInfo(component, 0).loadLabel(activity.packageManager).toString()
                }.getOrNull()
                if (!label.isNullOrBlank()) return label
            }
        }
        return str(R.string.b32_settings_autofill_on)
    }

    private fun openAutofill() {
        if (BrowserChromePreferences(activity).lineLook) {
            lateinit var sheet: LineSheet
            val body = android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(activity.lineWords(activity.getText(R.string.b32_settings_autofill_how), LineTypes.read))
                val go = LineButtons.button(activity, activity.getText(R.string.b32_settings_open_android_settings)) {
                    if (sheet.acceptingInput) {
                        sheet.dismiss()
                        openAndroidSettings(Settings.ACTION_SETTINGS)
                    }
                }
                addView(go, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.lineDp(18) })
            }
            sheet = LineSheet(activity, activity.getText(R.string.b32_settings_password_manager), body)
            sheet.show()
            return
        }
        V12AlertBuilder(activity).setTitle(R.string.b32_settings_password_manager)
            .setMessage(R.string.b32_settings_autofill_how).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.b32_settings_open_android_settings) { _, _ -> openAndroidSettings(Settings.ACTION_SETTINGS) }
            .show()
    }

    private fun openAndroidSettings(action: String) {
        if (!start(Intent(action)) && action != Settings.ACTION_SETTINGS) start(Intent(Settings.ACTION_SETTINGS))
    }

    private fun openWeb(url: String) {
        start(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    @Suppress("DEPRECATION")
    private fun start(intent: Intent, requestCode: Int? = null): Boolean = try {
        if (requestCode == null) activity.startActivity(intent) else activity.startActivityForResult(intent, requestCode)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun toolbarOptions() = options(ToolbarShortcut.FORWARD to R.string.b32_settings_forward,
        ToolbarShortcut.NEW_TAB to R.string.b32_settings_new_tab, ToolbarShortcut.SHARE to R.string.b32_settings_share,
        ToolbarShortcut.VOICE_SEARCH to R.string.b32_settings_voice_search, ToolbarShortcut.TRANSLATE to R.string.b32_settings_translate,
        ToolbarShortcut.LISTEN to R.string.b32_settings_listen, ToolbarShortcut.BOOKMARK to R.string.b32_settings_bookmark,
        ToolbarShortcut.DRAW_TO_ASK to R.string.b32_settings_draw, ToolbarShortcut.MINI_BROWSER to R.string.b32_settings_mini_shortcut,
    ).filter { it.first == ToolbarShortcut.FORWARD || it.first in host.toolbarShortcuts }

    private fun trackingOptions() = options(TrackingProtectionMode.STANDARD to R.string.b32_settings_standard,
        TrackingProtectionMode.STRICT to R.string.b32_settings_strict)
    private fun trackingLabel(value: TrackingProtectionMode) = trackingOptions().toMap().getValue(value)

    private fun autoplayOptions() = options(AutoplayMode.BLOCK_AUDIBLE to R.string.b32_settings_block_audible,
        AutoplayMode.ALLOW to R.string.b32_settings_allow, AutoplayMode.BLOCK_ALL to R.string.b32_settings_block_all)
    private fun autoplayLabel(value: AutoplayMode) = autoplayOptions().toMap().getValue(value)

    private fun originExceptions(id: Int, key: BrowserPreferenceKey<OriginExceptions>, httpOnly: Boolean): SettingRow =
        row(id, { exceptionCount(preferences[key].origins.size) }, listOf("web address", "site exceptions")) {
            editors.origins(str(id), key, httpOnly)
        }

    private fun <T : Any> choice(
        id: Int,
        key: BrowserPreferenceKey<T>,
        options: List<Pair<T, String>>,
        keywords: List<String> = emptyList(),
        additional: Int? = null,
        fallback: T? = null,
        extra: String? = null,
    ): SettingRow {
        val labels = options.toMap()
        fun value(): T = preferences[key].takeIf(labels::containsKey) ?: fallback?.takeIf(labels::containsKey) ?: options.first().first
        val title = str(id)
        return SettingRow(title, summary = {
            summarize(labels.getValue(value()), additional?.let(::str) ?: extra)
        }, keywords = keywords + labels.values, open = if (options.size == 1) null else {
            {
                val current = value()
                editors.choose(title, options.map { (option, label) ->
                    SettingsEditors.Choice(label, option == current) { editors.save(key, option, title) }
                })
            }
        })
    }

    private fun toggle(id: Int, key: BrowserPreferenceKey<Boolean>, additional: Int? = null, keywords: List<String> = emptyList()): SettingRow {
        val title = str(id)
        return SettingRow(title, summary = { summarize(onOff(preferences[key]), additional?.let(::str)) },
            keywords = keywords + listOf(onOff(true), onOff(false)), checked = { preferences[key] },
            open = { editors.save(key, !preferences[key], title) })
    }

    private fun link(id: Int, target: BrowserSettingsLink?, keywords: List<String> = emptyList()): SettingRow? =
        target?.let { row(id, it.currentValue, keywords, it.open) }

    private fun row(id: Int, summary: () -> String, keywords: List<String> = emptyList(), open: (() -> Unit)? = null) =
        SettingRow(str(id), summary, keywords, open = open)

    private fun group(id: Int, rows: List<SettingRow>) = SettingGroup(str(id), rows)
    private fun <T> options(vararg choices: Pair<T, Int>): List<Pair<T, String>> = choices.map { (value, id) -> value to str(id) }
    private fun onOff(on: Boolean) = str(if (on) R.string.b32_settings_on else R.string.b32_settings_off)
    private fun summarize(value: String, other: String?) = if (other == null) value else pair(value, other)
    private fun pair(first: String, second: String) = str(R.string.b32_settings_summary_pair, first, second)
    private fun str(id: Int, vararg arguments: Any): String =
        if (arguments.isEmpty()) activity.getString(id) else activity.getString(id, *arguments)
    private fun exceptionCount(count: Int) = if (count == 0) str(R.string.b32_settings_no_exceptions)
        else activity.resources.getQuantityString(R.plurals.b32_settings_exception_count, count, count)

    private fun describeDate(raw: String, input: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE): String = runCatching {
        LocalDate.parse(raw, input).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }.getOrElse { str(R.string.b32_settings_unknown) }

    private companion object {
        const val BrowserRoleRequest = 0x4B32
    }
}
