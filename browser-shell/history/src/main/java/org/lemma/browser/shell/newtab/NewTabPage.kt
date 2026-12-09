// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryStore
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

internal class NewTabPage(
    private val activity: Activity,
    private val privateMode: Boolean,
    private val history: HistoryStore?,
    private val onSearch: () -> Unit,
    private val onOpen: (address: String, destination: NewTabDestination) -> Unit,
) : ScrollView(activity) {
    private val settings = if (privateMode) null else activity.getSharedPreferences(
        NewTabPreferences.FILE_NAME, Context.MODE_PRIVATE,
    )
    private val store = if (privateMode) null else NewTabShortcutStore(
        File(activity.noBackupFilesDir, "lemma-new-tab-shortcuts.v1"),
    )
    private var hooks = NewTabHooks()
    private var request = 0L
    private var ranked = emptyList<NewTabShortcut>()
    private var dialog: AlertDialog? = null
    private val settingsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == NewTabPreferences.SHORTCUTS_KEY) refreshShortcuts()
    }
    private val shortcutSection = stack().apply { id = R.id.new_tab_shortcuts }
    private val continueSection = stack().apply { id = R.id.new_tab_continue }
    private val lockSlot = stack()
    private val voice = ImageButton(activity).apply {
        setBackgroundResource(selectableBackground())
        setImageResource(R.drawable.new_tab_microphone)
        imageTintList = ColorStateList.valueOf(color(R.color.new_tab_secondary))
        contentDescription = resources.getString(R.string.new_tab_voice_search)
        visibility = GONE
        setOnClickListener { hooks.voiceSearch?.invoke() }
    }

    init {
        id = R.id.new_tab_layout
        isFillViewport = true
        setBackgroundColor(color(if (privateMode) R.color.new_tab_private_page else R.color.new_tab_page))
        val content = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(MeasureSpec.getSize(widthMeasureSpec), dp(560))
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(40), dp(16), dp(20))
            if (privateMode) {
                addView(privateHome())
                addView(searchField())
                addView(lockSlot, sectionSpace(18))
            } else {
                addView(wordmark())
                addView(searchField(), sectionSpace(20))
                addView(shortcutSection, sectionSpace(18))
                addView(continueSection, sectionSpace(16))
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
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        settings?.registerOnSharedPreferenceChangeListener(settingsChanged)
        refresh()
    }

    override fun onDetachedFromWindow() {
        settings?.unregisterOnSharedPreferenceChangeListener(settingsChanged)
        request++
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

    private fun searchField() = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = surface(if (privateMode) R.color.new_tab_private_surface else R.color.new_tab_sunk, 24)
        addView(actionButton(R.string.new_tab_search_hint, onSearch).apply {
            id = R.id.new_tab_search
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.new_tab_search_icon, 0, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(color(R.color.new_tab_secondary))
            compoundDrawablePadding = dp(9)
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

    private fun showHostControls() {
        voice.visibility = if (hooks.voiceSearch == null) GONE else VISIBLE
        if (privateMode) {
            lockSlot.removeAllViews()
            hooks.privateTabLock?.let { preference ->
                lockSlot.addView(Switch(activity).apply {
                    id = R.id.new_tab_private_lock_switch
                    setText(R.string.new_tab_private_lock)
                    setTextColor(color(R.color.new_tab_private_ink))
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        })
        continueSection.addView(stack().apply {
            background = surface(R.color.new_tab_card, 16, bordered = true)
            rows.forEachIndexed { index, row ->
                if (index != 0) addView(View(activity).apply {
                    setBackgroundColor(color(R.color.new_tab_border))
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
                addView(continueButton(row))
            }
        }, sectionSpace(6))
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

    private fun continueButton(row: NewTabRow) = NewTabAction(activity).apply {
        minimumHeight = dp(56)
        gravity = Gravity.CENTER_VERTICAL
        contentDescription = listOfNotNull(row.title, row.subtitle).joinToString(". ")
        setPadding(dp(14), dp(8), dp(16), dp(8))
        setBackgroundResource(selectableBackground())
        setOnClickListener { row.open() }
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

    private fun renderShortcuts() {
        val store = store ?: return
        val mode = NewTabPreferences.shortcutMode(activity)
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
        val columns = minOf(if (configuration.fontScale > 1.5f) 2 else 4,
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
                    addView(cell, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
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
        addView(shortcutIcon(shortcut, pinned), LinearLayout.LayoutParams(dp(52), dp(52)))
        addView(TextView(activity).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(color(R.color.new_tab_secondary))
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
        background = surface(if (shortcut == null) R.color.new_tab_sunk else R.color.new_tab_card, 16, bordered = true)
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
        showDialog(AlertDialog.Builder(activity).setTitle(shortcut.name)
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
        val editor = AlertDialog.Builder(activity)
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
        if (bordered) setStroke(dp(1), color(R.color.new_tab_border))
    }

    private fun selectableBackground(): Int = TypedValue().also {
        activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
    }.resourceId

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun color(id: Int) = resources.getColor(id, activity.theme)

    private class NewTabAction(context: Context) : LinearLayout(context) {
        init { isFocusable = true }
        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    }

    private companion object {
        val SHORTCUT_TINTS = listOf("#2E7358", "#AF3832", "#305D9F", "#555555", "#98522E", "#6E43A6", "#0D707F")
    }
}
