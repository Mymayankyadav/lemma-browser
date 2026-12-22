// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveProfileTones
import org.lemma.browser.approvals.driveShape
import org.lemma.browser.approvals.driveText
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.ripple
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12Switch
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

internal class NewTabPage(
    private val activity: Activity,
    private val privateMode: Boolean,
    private val history: HistoryStore?,
    private val onSearch: () -> Unit,
    private val onOpen: (address: String, destination: NewTabDestination) -> Unit,
    private val onPrivateTabs: (() -> Unit)? = null,
    private val onPersonalTabs: (() -> Unit)? = null,
    private val onPrivateSearch: (() -> Unit)? = null,
) : ScrollView(activity) {
    /** B43 VP03: frames v9-b15 and native-private-home while the v12 look is on (read when the page is made). */
    private val v12 = BrowserChromePreferences(activity).v12Look
    private val wideV12 = v12 && resources.configuration.screenWidthDp >= 600
    /** B59: Drive v7, page 2: the blank tab names its profile. Only where the profile switch is offered. */
    private val profileHome = v12 && BrowserChromePreferences(activity).profileRoutingEnabled()
    private val profileTones = if (privateMode) DriveProfileTones.private else DriveProfileTones.personal(V12Sheet.night(activity))
    private val palette = if (privateMode && profileHome) V12Tokens.profilePrivate
        else if (privateMode) V12Tokens.privatePalette(activity) else V12Tokens.palette(activity)
    private val settings = if (privateMode) null else activity.getSharedPreferences(
        NewTabPreferences.FILE_NAME, Context.MODE_PRIVATE,
    )
    private val store = if (privateMode) null else NewTabShortcutStore(
        File(activity.noBackupFilesDir, "lemma-new-tab-shortcuts.v1"),
    )
    private var hooks = NewTabHooks()
    private var request = 0L
    private var recentRequest = 0L
    private var ranked = emptyList<NewTabShortcut>()
    private var dialog: AlertDialog? = null
    private val settingsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == NewTabPreferences.SHORTCUTS_KEY) refreshShortcuts()
    }
    private val shortcutSection = stack().apply { id = R.id.new_tab_shortcuts }
    private val continueSection = stack().apply { id = R.id.new_tab_continue }
    private val recentSection = if (wideV12 && !privateMode) stack().apply {
        id = R.id.b47f_recent_pages
        visibility = GONE
    } else null
    private val shortcutModeButton = if (!privateMode && v12) actionButton(R.string.b32_settings_new_tab_shortcuts) {
        chooseShortcutMode()
    }.apply {
        id = R.id.b46_new_tab_shortcut_mode
        v12Text(palette.muted, 12f)
        background = v12RowBackground(palette)
    } else null
    private val lockSlot = stack()
    private val voice = ImageButton(activity).apply {
        setBackgroundResource(selectableBackground())
        if (v12) {
            setImageDrawable(V12IconDrawable(activity, V12Icon.MIC, if (profileHome) profileTones.ink else palette.muted, dp(20)))
            background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, null)
        } else {
            setImageResource(R.drawable.new_tab_microphone)
            imageTintList = ColorStateList.valueOf(color(R.color.new_tab_secondary))
        }
        contentDescription = resources.getString(R.string.new_tab_voice_search)
        visibility = GONE
        setOnClickListener { hooks.voiceSearch?.invoke() }
    }

    init {
        id = R.id.new_tab_layout
        isFillViewport = true
        setBackgroundColor(if (profileHome) profileTones.ground
            else color(if (privateMode) R.color.new_tab_private_page else R.color.new_tab_page))
        val content = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(MeasureSpec.getSize(widthMeasureSpec), dp(if (v12 && privateMode) 656 else if (wideV12) 864 else 560))
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(if (v12 && !privateMode) 68 else 40), dp(16), dp(20))
            if (profileHome) {
                setPadding(dp(26), 0, dp(26), dp(20))
                addView(ProfileHomeView(activity, privateMode, profileTones, searchField()))
                if (privateMode) {
                    privateTabButtons()?.let { addView(it, sectionSpace(14)) }
                    addView(privateDisclosures(), sectionSpace(10))
                    addView(lockSlot, sectionSpace(6))
                } else {
                    addView(shortcutSection, sectionSpace(22))
                    addView(continueSection, sectionSpace(16))
                    shortcutModeButton?.let { addView(it, sectionSpace(4)) }
                    recentSection?.let { addView(it, sectionSpace(24)) }
                }
            } else if (privateMode && v12) {
                // Frame native-private-home: the card with the search launch, the session note and a hairline.
                setPadding(dp(16), dp(if (wideV12) 32 else 16), dp(16), dp(20))
                addView(v12PrivateHome())
                addView(lockSlot, sectionSpace(6))
            } else if (privateMode) {
                addView(privateHome())
                addView(searchField())
                addView(lockSlot, sectionSpace(18))
            } else {
                if (wideV12) {
                    setPadding(dp(32), dp(32), dp(32), dp(20))
                    addView(v12WideHome())
                } else {
                    addView(wordmark())
                    addView(searchField(), sectionSpace(20))
                }
                addView(shortcutSection, sectionSpace(18))
                addView(continueSection, sectionSpace(16))
                shortcutModeButton?.let { addView(it, sectionSpace(4)) }
                recentSection?.let { addView(it, sectionSpace(24)) }
            }
        }
        addView(FrameLayout(activity).apply {
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun setHooks(hooks: NewTabHooks) {
        this.hooks = hooks
        if (isAttachedToWindow) showHostControls()
    }

    fun refresh() {
        showHostControls()
        refreshShortcuts()
        refreshRecentPages()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        settings?.registerOnSharedPreferenceChangeListener(settingsChanged)
        refresh()
    }

    override fun onDetachedFromWindow() {
        settings?.unregisterOnSharedPreferenceChangeListener(settingsChanged)
        request++
        recentRequest++
        ranked = emptyList()
        dialog?.dismiss()
        super.onDetachedFromWindow()
    }

    private fun wordmark() = TextView(activity).apply {
        val mark = resources.getString(R.string.new_tab_wordmark)
        text = SpannableString(mark).apply {
            setSpan(ForegroundColorSpan(color(R.color.new_tab_rose)), mark.lastIndex, mark.length, 0)
        }
        gravity = Gravity.CENTER
        typeface = Typeface.SERIF
        textSize = 30f
        setTextColor(color(R.color.new_tab_ink))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun v12WideHome() = stack().apply {
        background = surface(R.color.new_tab_card, 16, bordered = true)
        setPadding(dp(32), dp(32), dp(32), dp(32))
        addView(TextView(activity).apply {
            setText(R.string.new_tab)
            textSize = 38f
            typeface = Typeface.SERIF
            setTextColor(palette.text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        })
        addView(TextView(activity).apply {
            setText(R.string.b47f_personal_space)
            v12Text(palette.muted, 14f)
        }, sectionSpace(8))
        addView(searchField(), sectionSpace(24))
    }

    private fun searchField() = object : LinearLayout(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = when {
                !v12 || privateMode || profileHome || resources.configuration.fontScale > 1.3f -> null
                wideV12 -> 536
                else -> 300
            }
            val width = if (cap == null) widthMeasureSpec else MeasureSpec.makeMeasureSpec(
                minOf(MeasureSpec.getSize(widthMeasureSpec), dp(cap)), MeasureSpec.EXACTLY,
            )
            super.onMeasure(width, heightMeasureSpec)
        }
    }.apply {
        gravity = Gravity.CENTER_VERTICAL
        background = if (profileHome) activity.driveShape(if (privateMode) profileTones.box else profileTones.pill, 28, profileTones.line)
        else if (wideV12 && !privateMode) surface(R.color.new_tab_card, 8, bordered = true)
        else surface(if (privateMode) R.color.new_tab_private_surface else R.color.new_tab_sunk, 24)
        addView(actionButton(if (profileHome) R.string.b59_search_or_enter else R.string.new_tab_search_hint,
            if (privateMode && profileHome) onPrivateSearch ?: onSearch else onSearch).apply {
            id = R.id.new_tab_search
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            if (profileHome) {
                val glass = V12IconDrawable(activity, V12Icon.SEARCH, profileTones.ink, dp(22))
                glass.setBounds(0, 0, glass.intrinsicWidth, glass.intrinsicHeight)
                setCompoundDrawablesRelative(glass, null, null, null)
                driveText(profileTones.muted, 16.5f)
                background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, null)
                compoundDrawablePadding = dp(14)
                minHeight = dp(56)
                minimumHeight = dp(56)
                setPaddingRelative(dp(19), dp(6), dp(12), dp(6))
                return@apply
            }
            if (wideV12 && !privateMode) {
                setText(R.string.b47f_wide_search)
                contentDescription = resources.getString(R.string.new_tab_search_hint)
            }
            if (v12) {
                // Frame `.field`: 48 high on the sunken pill, the search icon and the hint in the muted ink.
                val glass = V12IconDrawable(activity, V12Icon.SEARCH, palette.muted, dp(20))
                glass.setBounds(0, 0, glass.intrinsicWidth, glass.intrinsicHeight)
                setCompoundDrawablesRelative(glass, null, null, null)
                v12Text(palette.muted, 16f)
                background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, null)
                compoundDrawablePadding = dp(10)
            } else {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.new_tab_search_icon, 0, 0, 0)
                compoundDrawableTintList = ColorStateList.valueOf(color(R.color.new_tab_secondary))
                compoundDrawablePadding = dp(9)
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(voice, LinearLayout.LayoutParams(dp(48), dp(48)))
    }

    private fun privateHome() = stack().apply {
        id = R.id.new_tab_private_explanation
        addView(TextView(activity).apply {
            setText(R.string.new_tab_private_title)
            typeface = Typeface.SERIF
            textSize = 30f
            setTextColor(color(R.color.new_tab_private_ink))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        })
        listOf(R.string.new_tab_private_history, R.string.new_tab_private_cookies, R.string.new_tab_private_downloads)
            .forEach { line ->
                addView(TextView(activity).apply {
                    setText(line)
                    textSize = 16f
                    setTextColor(color(R.color.new_tab_ink))
                }, sectionSpace(8))
            }
        setPadding(dp(6), 0, dp(6), dp(20))
    }

    /**
     * B43 VP03: frame native-private-home: the kit's three facts in a card with "Search privately" as its launch
     * (the page's search, as before), then the session note under the shield and a hairline.
     */
    private fun v12PrivateHome() = stack().apply {
        id = R.id.new_tab_private_explanation
        addView(stack().apply {
            background = surface(R.color.new_tab_card, 16, bordered = true)
            val padding = dp(if (wideV12) 24 else 18)
            setPadding(padding, padding, padding, padding)
            addView(TextView(activity).apply {
                setText(R.string.b46_private_home_history)
                v12Text(palette.muted, 15f)
                setLineSpacing(0f, 1.15f)
            })
            addView(actionButton(R.string.b43_private_search, onPrivateSearch ?: onSearch).apply {
                id = R.id.new_tab_search
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                v12Text(palette.text, 15f, 600)
                val glass = V12IconDrawable(activity, V12Icon.SEARCH, palette.text, dp(20))
                val arrow = V12IconDrawable(activity, V12Icon.ARROW_RIGHT, palette.accent, dp(18))
                listOf(glass, arrow).forEach { it.setBounds(0, 0, it.intrinsicWidth, it.intrinsicHeight) }
                setCompoundDrawablesRelative(glass, null, arrow, null)
                compoundDrawablePadding = dp(10)
                minHeight = dp(52)
                minimumHeight = dp(52)
                background = RippleDrawable(ColorStateList.valueOf(palette.ripple), GradientDrawable().apply {
                    setColor(palette.accentSoft)
                    setStroke(dp(1), palette.hairline)
                    cornerRadius = dp(12).toFloat()
                }, null)
            }, sectionSpace(16))
        })
        addView(TextView(activity).apply {
            setText(R.string.b43_private_session_note)
            v12Text(palette.muted, 14f)
            setLineSpacing(0f, 1.15f)
            val shield = V12IconDrawable(activity, V12Icon.SHIELD, palette.accent, dp(18))
            shield.setBounds(0, 0, shield.intrinsicWidth, shield.intrinsicHeight)
            setCompoundDrawablesRelative(shield, null, null, null)
            compoundDrawablePadding = dp(10)
            setPaddingRelative(dp(6), 0, dp(6), 0)
        }, sectionSpace(14))
        addView(v12Hairline(activity, palette), LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, dp(1))).apply {
            topMargin = dp(14)
        })
        privateTabButtons()?.let { addView(it, sectionSpace(6)) }
        addView(privateDisclosures(), sectionSpace(10))
    }

    /** Keep the existing lifecycle/download disclosures without crowding the search card. */
    private fun privateDisclosures() = TextView(activity).apply {
        // The profile page has no card for the session note, and websites can still see what is asked of them.
        text = (listOf(R.string.b43_private_session_note).takeIf { profileHome }.orEmpty() +
            listOf(R.string.new_tab_private_cookies, R.string.new_tab_private_downloads))
            .joinToString(" ") { resources.getString(it) }
        v12Text(palette.muted, 13f)
        if (profileHome) driveText(palette.muted, 13.5f)
        setLineSpacing(0f, 1.15f)
    }

    private fun privateTabButtons(): View? {
        if (onPrivateTabs == null || onPersonalTabs == null) return null
        return LinearLayout(activity).apply {
            orientation = if (resources.configuration.fontScale > 1.3f) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            listOf(Triple(R.string.private_tabs, V12Icon.TABS, onPrivateTabs),
                Triple(R.string.personal_tabs, V12Icon.GLOBE, onPersonalTabs)).forEach { (label, icon, open) ->
                addView(actionButton(label, open).apply {
                    id = if (label == R.string.private_tabs) R.id.b46_home_private_tabs else R.id.b46_home_personal_tabs
                    v12Text(palette.text, 14f, 600)
                    if (profileHome) driveText(palette.text, 14.5f, DriveFace.BOLD)
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    background = v12RowBackground(palette)
                    val glyph = V12IconDrawable(activity, icon, palette.accent, dp(18))
                    setCompoundDrawablesRelativeWithIntrinsicBounds(glyph, null, null, null)
                    compoundDrawablePadding = dp(10)
                    setPaddingRelative(dp(6), 0, dp(6), 0)
                    stateListAnimator = null
                }, if (orientation == LinearLayout.HORIZONTAL) LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
    }

    private fun showHostControls() {
        // The v12 Private page has never offered voice search; page 2 draws it, see docs/current/B59.md.
        voice.visibility = if (hooks.voiceSearch == null || (v12 && privateMode)) GONE else VISIBLE
        if (privateMode) {
            lockSlot.removeAllViews()
            hooks.privateTabLock?.let { preference ->
                lockSlot.addView(Switch(activity).apply {
                    id = R.id.new_tab_private_lock_switch
                    setText(R.string.new_tab_private_lock)
                    setTextColor(color(R.color.new_tab_private_ink))
                    if (v12) {
                        v12Switch(palette)
                        v12Text(palette.text, 15f)
                        setPaddingRelative(dp(6), 0, dp(6), 0)
                    }
                    minHeight = dp(48)
                    minWidth = dp(48)
                    isChecked = preference.enabled()
                    val unavailable = preference.unavailableReason()
                    isEnabled = unavailable == null
                    if (unavailable != null) contentDescription = "$text. $unavailable"
                    setOnClickListener {
                        preference.setEnabled(isChecked)
                        isChecked = preference.enabled()
                    }
                })
            }
            return
        }
        val rows = continueRows(false, ::readingListRow, hooks.rowProviders)
        continueSection.removeAllViews()
        continueSection.visibility = if (rows.isEmpty()) GONE else VISIBLE
        if (rows.isEmpty()) return
        continueSection.addView(TextView(activity).apply {
            setText(R.string.new_tab_continue_heading)
            textSize = 14f
            setTextColor(color(R.color.new_tab_secondary))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (v12) {
                // Frame `.glabel`: 11.5/600 capitals in the tertiary ink.
                v12Text(palette.tertiary, 11.5f, 600)
                isAllCaps = true
                letterSpacing = V12Sheet.HEADING_TRACKING
                setPadding(0, dp(4), 0, dp(2))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        })
        continueSection.addView(stack().apply {
            background = surface(R.color.new_tab_card, 16, bordered = true)
            rows.forEachIndexed { index, row ->
                if (index != 0) addView(View(activity).apply {
                    setBackgroundColor(color(R.color.new_tab_border))
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
                addView(continueButton(row, if (index == 0 && hooks.readingList != null &&
                    row.title == resources.getString(R.string.new_tab_reading_list)) V12Icon.READING else V12Icon.ASK))
            }
        }, sectionSpace(6))
    }

    /** The wide Personal home uses real history rows, never a sample page or a Private history query. */
    private fun refreshRecentPages() {
        val section = recentSection ?: return
        val store = history ?: return
        val generation = ++recentRequest
        store.recent(0L, 20) { result ->
            if (generation != recentRequest || !isAttachedToWindow) return@recent
            val entries = result.getOrDefault(emptyList()).distinctBy { it.address }.take(3)
            section.removeAllViews()
            section.visibility = if (entries.isEmpty()) GONE else VISIBLE
            if (entries.isEmpty()) return@recent
            section.addView(TextView(activity).apply {
                setText(R.string.b47f_recent_pages)
                v12Text(palette.text, 18f, 600)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            })
            section.addView(stack().apply {
                background = surface(R.color.new_tab_card, 16, bordered = true)
                entries.forEachIndexed { index, entry ->
                    if (index > 0) addView(v12Hairline(activity, palette))
                    val host = android.net.Uri.parse(entry.address).host ?: entry.address
                    addView(continueButton(NewTabRow(entry.title.ifBlank { host }, host) {
                        onOpen(entry.address, NewTabDestination.CURRENT_TAB)
                    }, V12Icon.GLOBE))
                }
            }, sectionSpace(16))
        }
    }

    private fun readingListRow(): NewTabRow? {
        val readingList = hooks.readingList ?: return null
        val count = readingList.unreadCount()?.coerceAtLeast(0) ?: return null
        return NewTabRow(
            resources.getString(R.string.new_tab_reading_list),
            resources.getQuantityString(R.plurals.new_tab_reading_list_unread, count, count),
            readingList.open,
        )
    }

    private fun continueButton(row: NewTabRow, icon: V12Icon) = NewTabAction(activity).apply {
        minimumHeight = dp(56)
        gravity = Gravity.CENTER_VERTICAL
        contentDescription = listOfNotNull(row.title, row.subtitle).joinToString(". ")
        setPadding(dp(14), dp(8), dp(16), dp(8))
        setBackgroundResource(selectableBackground())
        setOnClickListener { row.open() }
        if (v12) return@apply v12ContinueRow(row, icon)
        addView(stack().apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(TextView(activity).apply {
                text = row.title
                textSize = 16f
                setTextColor(color(R.color.new_tab_ink))
            })
            row.subtitle?.let { detail ->
                addView(TextView(activity).apply {
                    text = detail
                    textSize = 14f
                    setTextColor(color(R.color.new_tab_secondary))
                })
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(TextView(activity).apply {
            text = "›"
            textSize = 22f
            setTextColor(color(R.color.new_tab_secondary))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        })
    }

    /** B43: frame v9-b15's Continue row: the 36 sunken tile with its icon, 15/500 over 13 muted, the chevron. */
    private fun NewTabAction.v12ContinueRow(row: NewTabRow, icon: V12Icon) {
        background = v12RowBackground(palette)
        setPaddingRelative(dp(16), dp(6), dp(14), dp(6))
        addView(ImageView(activity).apply {
            setImageDrawable(V12IconDrawable(activity, icon, palette.muted, dp(18)))
            scaleType = ImageView.ScaleType.CENTER
            background = GradientDrawable().apply {
                setColor(palette.sunken)
                cornerRadius = dp(10).toFloat()
            }
        }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
        addView(stack().apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(TextView(activity).apply {
                text = row.title
                v12Text(palette.text, 15f, 500)
            })
            row.subtitle?.let { detail ->
                addView(TextView(activity).apply {
                    text = detail
                    v12Text(palette.muted, 13f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(ImageView(activity).apply {
            setImageDrawable(V12IconDrawable(activity, V12Icon.CHEVRON_RIGHT, palette.tertiary, dp(18)))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
    }

    private fun refreshShortcuts() {
        val generation = ++request
        renderShortcuts()
        if (privateMode || NewTabPreferences.shortcutMode(activity) != NewTabShortcutMode.MOST_VISITED) return
        history?.query({ rankMostVisited(shortcutVisits()) }) { result ->
            if (generation != request || !isAttachedToWindow) return@query
            ranked = result.getOrDefault(emptyList())
            renderShortcuts()
        }
    }

    private fun shortcutModeLabel(mode: NewTabShortcutMode): Int = when (mode) {
        NewTabShortcutMode.MOST_VISITED -> R.string.b32_settings_most_visited
        NewTabShortcutMode.MY_SHORTCUTS -> R.string.b32_settings_my_shortcuts
        NewTabShortcutMode.HIDE -> R.string.b32_settings_hide_shortcuts
    }

    private fun chooseShortcutMode() {
        val modes = NewTabShortcutMode.entries
        val labels = modes.map { resources.getString(shortcutModeLabel(it)) }.toTypedArray()
        showDialog(V12AlertBuilder(activity).setTitle(R.string.b32_settings_new_tab_shortcuts)
            .setSingleChoiceItems(labels, modes.indexOf(NewTabPreferences.shortcutMode(activity))) { picker, index ->
                NewTabPreferences.setShortcutMode(activity, modes[index])
                picker.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).create())
    }

    private fun renderShortcuts() {
        val store = store ?: return
        val mode = NewTabPreferences.shortcutMode(activity)
        shortcutModeButton?.text = resources.getString(R.string.b46_new_tab_shortcut_mode, resources.getString(shortcutModeLabel(mode)))
        shortcutSection.removeAllViews()
        shortcutSection.visibility = GONE
        if (mode == NewTabShortcutMode.HIDE) return
        val state = try {
            store.load()
        } catch (_: IOException) {
            return
        }
        val tiles = shortcutGrid(false, mode, state, ranked)
        val canAdd = state.saved.size < SHORTCUT_SLOT_COUNT
        val addSlot = if (canAdd) tiles.indexOfFirst { it == null } else -1
        val slots = maxOf(addSlot, tiles.indexOfLast { it != null }) + 1
        val configuration = resources.configuration
        val columns = minOf(if (configuration.fontScale > 1.5f) 2 else if (wideV12) 5 else 4,
            ((configuration.screenWidthDp - 32) / 48).coerceAtLeast(1))

        shortcutSection.visibility = VISIBLE
        for (first in 0 until slots step columns) {
            shortcutSection.addView(LinearLayout(activity).apply {
                for (index in first until first + columns) {
                    val shortcut = tiles.getOrNull(index)
                    val cell = when {
                        shortcut != null -> shortcutCell(shortcut, index)
                        index == addSlot -> shortcutCell(null, index).apply { id = R.id.new_tab_shortcut_add }
                        else -> View(activity).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
                    }
                    addView(cell, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        if (wideV12) {
                            marginStart = dp(4)
                            marginEnd = dp(4)
                            bottomMargin = dp(8)
                        }
                    })
                }
            })
        }
        if (canAdd && addSlot == -1) {
            shortcutSection.addView(actionButton(R.string.new_tab_add_shortcut) { editShortcut(null) }.apply {
                id = R.id.new_tab_shortcut_add
                setTextColor(color(R.color.new_tab_rose))
            }, sectionSpace(4))
        }
    }

    private fun shortcutCell(shortcut: NewTabShortcut?, position: Int) = NewTabAction(activity).apply {
        if (shortcut != null) id = R.id.new_tab_shortcut_tile
        val label = shortcut?.name ?: resources.getString(R.string.new_tab_add_shortcut)
        val pinned = shortcut?.pinnedPosition != null
        contentDescription = label
        if (pinned) {
            val state = resources.getString(R.string.new_tab_shortcut_pinned)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) stateDescription = state
            else contentDescription = resources.getString(R.string.new_tab_shortcut_state, label, state)
        }
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        minimumHeight = dp(76)
        setPadding(dp(2), dp(5), dp(2), dp(6))
        setBackgroundResource(selectableBackground())
        if (v12 && shortcut == null) {
            // Frame v9-b15: Add shortcut is a dashed tile with the plus over its name.
            if (wideV12) minimumHeight = dp(80)
            gravity = Gravity.CENTER
            background = RippleDrawable(ColorStateList.valueOf(palette.ripple), android.graphics.drawable.InsetDrawable(
                GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setStroke(maxOf(1, dp(1)), palette.border, dp(4).toFloat(), dp(3).toFloat())
                }, dp(4), dp(2), dp(4), dp(2)), null)
            addView(ImageView(activity).apply {
                setImageDrawable(V12IconDrawable(activity, V12Icon.PLUS, palette.text, dp(20)))
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(TextView(activity).apply {
                text = label
                v12Text(palette.text, 13f, 600)
                gravity = Gravity.CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, sectionSpace(4))
            setOnClickListener { editShortcut(null) }
            return@apply
        }
        if (wideV12) {
            minimumHeight = dp(80)
            gravity = Gravity.CENTER
            background = RippleDrawable(ColorStateList.valueOf(palette.ripple),
                surface(R.color.new_tab_card, 12, bordered = true), null)
        } else if (v12) background = v12RowBackground(palette)
        val iconSize = dp(if (wideV12) 32 else 52)
        addView(shortcutIcon(shortcut, pinned), LinearLayout.LayoutParams(iconSize, iconSize))
        addView(TextView(activity).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(color(R.color.new_tab_secondary))
            if (v12) v12Text(palette.muted, 12.5f)
            if (resources.configuration.fontScale <= 1.5f) {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, sectionSpace(5))
        setOnClickListener {
            if (shortcut == null) editShortcut(null) else onOpen(shortcut.address, NewTabDestination.CURRENT_TAB)
        }
        if (shortcut != null) {
            setOnLongClickListener { showShortcutMenu(shortcut, position); true }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK.id,
                        resources.getString(R.string.new_tab_shortcut_options),
                    ))
                }
            }
        }
    }

    private fun shortcutIcon(shortcut: NewTabShortcut?, pinned: Boolean) = FrameLayout(activity).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        background = surface(if (shortcut == null) R.color.new_tab_sunk else R.color.new_tab_card, if (v12) 14 else 16,
            bordered = true)
        val size = dp(28)
        val icon = if (shortcut == null) {
            ImageView(activity).apply {
                setImageResource(R.drawable.new_tab_add_icon)
                imageTintList = ColorStateList.valueOf(color(R.color.new_tab_secondary))
                scaleType = ImageView.ScaleType.CENTER
            }
        } else {
            TextView(activity).apply {
                gravity = Gravity.CENTER
                includeFontPadding = false
                val codePoint = shortcut.name.codePointAt(0)
                text = String(Character.toChars(Character.toUpperCase(codePoint)))
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    val tint = SHORTCUT_TINTS[Math.floorMod(shortcut.site.hashCode(), SHORTCUT_TINTS.size)]
                    setColor(Color.parseColor(tint))
                    cornerRadius = dp(8).toFloat()
                }
            }
        }
        addView(icon, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        if (pinned) addView(ImageView(activity).apply {
            setImageResource(R.drawable.new_tab_pushpin)
            imageTintList = ColorStateList.valueOf(color(R.color.new_tab_on_rose))
            scaleType = ImageView.ScaleType.CENTER
            background = surface(R.color.new_tab_rose, 8)
        }, FrameLayout.LayoutParams(dp(17), dp(17), Gravity.TOP or Gravity.END))
    }

    private fun showShortcutMenu(shortcut: NewTabShortcut, position: Int) {
        val pin = shortcut.pinnedPosition == null
        val actions = buildList<Pair<Int, () -> Unit>> {
            add(R.string.new_tab_shortcut_edit to { editShortcut(shortcut) })
            add(R.string.new_tab_shortcut_remove to { updateShortcuts { it.remove(shortcut) } })
            add((if (pin) R.string.new_tab_shortcut_pin else R.string.new_tab_shortcut_unpin) to {
                updateShortcuts { it.save(shortcut.copy(pinnedPosition = position.takeIf { pin }), shortcut) }
            })
            add(R.string.new_tab_shortcut_open_new to { onOpen(shortcut.address, NewTabDestination.NEW_TAB) })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(
                R.string.new_tab_shortcut_open_private to { onOpen(shortcut.address, NewTabDestination.PRIVATE_TAB) },
            )
            hooks.openMiniBrowser?.let { open -> add(R.string.new_tab_shortcut_open_mini to { open(shortcut.address) }) }
        }
        showDialog(V12AlertBuilder(activity).setTitle(shortcut.name)
            .setItems(actions.map { resources.getString(it.first) }.toTypedArray()) { _, index -> actions[index].second() }
            .create())
    }

    private fun editShortcut(existing: NewTabShortcut?) {
        val name = shortcutField(R.string.new_tab_shortcut_name, existing?.name.orEmpty(), false, SHORTCUT_NAME_LIMIT)
        val address = shortcutField(R.string.address_hint, existing?.address.orEmpty(), true, SHORTCUT_ADDRESS_LIMIT)
        val fields = stack().apply {
            setPadding(dp(24), dp(10), dp(24), dp(6))
            addView(name)
            addView(address, sectionSpace(8))
        }
        val editor = V12AlertBuilder(activity)
            .setTitle(if (existing == null) R.string.new_tab_add_shortcut else R.string.new_tab_edit_shortcut)
            .setView(ScrollView(activity).apply { addView(fields) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        showDialog(editor)
        editor.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            if (name.text.isBlank()) {
                name.error = resources.getString(R.string.new_tab_shortcut_name_required)
                return@setOnClickListener
            }
            val shortcut = newShortcut(name.text.toString(), address.text.toString())
            if (shortcut == null) {
                address.error = resources.getString(R.string.invalid_address)
                return@setOnClickListener
            }
            if (updateShortcuts { state ->
                val previous = state.saved.firstOrNull { it.address == existing?.address }
                if (state.saved.any { it.address == shortcut.address && it !== previous }) {
                    address.error = resources.getString(R.string.new_tab_shortcut_duplicate)
                    null
                } else if (previous == null && state.saved.size >= SHORTCUT_SLOT_COUNT) {
                    name.error = resources.getString(R.string.new_tab_shortcuts_full)
                    null
                } else {
                    state.save(shortcut.copy(pinnedPosition = previous?.pinnedPosition), existing)
                }
            }) editor.dismiss()
        }
    }

    private fun shortcutField(label: Int, value: String, uri: Boolean, length: Int) = EditText(activity).apply {
        setHint(label)
        inputType = InputType.TYPE_CLASS_TEXT or
            (if (uri) InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        setSingleLine(true)
        filters = arrayOf(InputFilter.LengthFilter(length))
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        minHeight = dp(48)
        setText(value)
    }

    private fun showDialog(next: AlertDialog) {
        if (!isAttachedToWindow || activity.isFinishing) return
        dialog?.dismiss()
        dialog = next
        next.setOnDismissListener { if (dialog === next) dialog = null }
        next.show()
    }

    private fun updateShortcuts(update: (ShortcutState) -> ShortcutState?): Boolean {
        val store = store ?: return false
        return try {
            store.update(update).also { saved -> if (saved) renderShortcuts() }
        } catch (_: IOException) {
            Toast.makeText(activity, R.string.new_tab_shortcuts_unavailable, Toast.LENGTH_SHORT).show()
            false
        }
    }

    private fun actionButton(label: Int, onClick: () -> Unit) = Button(activity).apply {
        setText(label)
        isAllCaps = false
        minHeight = dp(48)
        if (v12) {
            stateListAnimator = null
            minimumHeight = dp(48)
        }
        textSize = 16f
        setTextColor(color(R.color.new_tab_ink))
        setBackgroundResource(selectableBackground())
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
    }

    private fun stack() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun sectionSpace(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = dp(top)
    }

    private fun surface(fill: Int, radius: Int, bordered: Boolean = false) = GradientDrawable().apply {
        setColor(color(fill))
        cornerRadius = dp(radius).toFloat()
        if (bordered) setStroke(dp(1), if (v12) palette.hairline else color(R.color.new_tab_border))
    }

    private fun selectableBackground(): Int = TypedValue().also {
        activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
    }.resourceId

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun color(id: Int) = if (v12) v12Color(id) else resources.getColor(id, activity.theme)

    /** B43 VP03: the page's colours as the v12 tokens (the private page takes the lavender palette). */
    private fun v12Color(id: Int): Int = when (id) {
        R.color.new_tab_page, R.color.new_tab_private_page -> palette.page
        R.color.new_tab_card -> palette.surface
        R.color.new_tab_sunk, R.color.new_tab_private_surface -> palette.sunken
        R.color.new_tab_border -> palette.hairline
        R.color.new_tab_ink -> palette.text
        R.color.new_tab_secondary -> palette.muted
        R.color.new_tab_rose -> palette.accent
        R.color.new_tab_private_ink -> palette.text
        R.color.new_tab_on_rose -> palette.onAccent
        else -> resources.getColor(id, activity.theme)
    }

    private class NewTabAction(context: Context) : LinearLayout(context) {
        init { isFocusable = true }
        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    }

    private companion object {
        val SHORTCUT_TINTS = listOf("#2E7358", "#AF3832", "#305D9F", "#555555", "#98522E", "#6E43A6", "#0D707F")
    }
}
