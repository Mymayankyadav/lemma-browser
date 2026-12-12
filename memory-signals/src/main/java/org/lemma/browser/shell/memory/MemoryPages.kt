// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.lemma.browser.approvals.LemmaColors
import org.lemma.browser.core.R as CoreR
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12IconButton
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.features.BrowserContentOverlay
import org.lemma.browser.shell.features.BrowserUndoSnackbar
import org.lemma.browser.shell.features.browserContentViewport
import kotlin.math.roundToInt

internal class MemoryPages(
    private val activity: Activity,
    private val inbox: MemoryInbox,
    private val keptSink: () -> KeptMemorySink?,
) {
    private var session: Session? = null

    fun open(colors: LemmaColors) {
        dismiss()
        val next = Session(colors)
        session = next
        next.show()
    }

    fun dismiss() {
        session?.dismiss()
        session = null
    }

    private inner class Session(private val colors: LemmaColors) {
        private val undo = BrowserUndoSnackbar(activity)
        private val root: BrowserContentOverlay = BrowserContentOverlay(activity,
            onBack = { if (onInbox) dismiss() else if (!busy) showInbox() },
            onDismiss = {
                hideKeyboard()
                undo.dismiss()
                if (session === this) session = null
            }).apply { setBackgroundColor(colors.surfacePage.toInt()) }
        private val content = stack().apply { setPadding(dp(16), dp(16), dp(16), dp(80)) }
        private val scroll = ScrollView(activity).apply {
            addView(content)
            isFillViewport = true
            isFocusableInTouchMode = true
        }
        private var onInbox = true
        private var revision = 0
        private var busy = false
        /** B43 VP05: the v12 detail bar over the pages while v12 is on (frames native-browsing-memories, -memory-*). */
        private val v12 = org.lemma.browser.shell.omnibox.BrowserChromePreferences(activity).v12Look
        private val palette = V12Tokens.palette(activity)
        private val barTitle = TextView(activity).apply {
            v12Text(palette.text, 17f, 600)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        }

        /** Back closes Browsing memories from the inbox and returns to it from a page under it. */
        private val barBack = v12IconButton(activity, palette, V12Icon.BACK, activity.getString(R.string.memory_close)) {
            if (onInbox) dismiss() else if (!busy) showInbox()
        }

        /** Spec section 6's detail bar: Back (44), the page title 17/600 over "Browser" 12 muted, 56 / 64 high. */
        private fun v12Bar() = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(palette.page)
            val wide = V12Sheet.wide(activity)
            minimumHeight = dp(if (wide) 64 else 56)
            setPaddingRelative(dp(if (wide) 24 else 8), 0, dp(if (wide) 14 else 8), 0)
            addView(barBack, LinearLayout.LayoutParams(dp(V12Sheet.SLOT), dp(V12Sheet.SLOT)))
            addView(stack().apply {
                addView(barTitle, LinearLayout.LayoutParams(MATCH, WRAP))
                addView(TextView(activity).apply {
                    setText(R.string.b43_library_parent)
                    v12Text(palette.muted, 12f)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(MATCH, WRAP))
            }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(4) })
        }

        fun show() {
            val viewport = browserContentViewport(activity)
            if (viewport == null) {
                showError()
                if (session === this) session = null
                return
            }
            if (v12) root.addView(stack().apply {
                addView(v12Bar(), LinearLayout.LayoutParams(MATCH, WRAP))
                addView(v12Hairline(activity, palette), LinearLayout.LayoutParams(MATCH, maxOf(1, dp(1))))
                addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
            }, FrameLayout.LayoutParams(MATCH, MATCH))
            else root.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
            root.showIn(viewport)
            showInbox()
        }

        fun dismiss() = root.dismiss()

        private fun showInbox() {
            onInbox = true
            busy = true
            val request = ++revision
            BrowserMemoryRuntime.run(inbox::state) { result ->
                if (session !== this || !root.isShowing || request != revision) return@run
                busy = false
                result.fold(::renderInbox) { showError() }
            }
        }

        private fun renderInbox(state: MemoryInboxState) {
            page(R.string.memory_browsing, activity.getString(R.string.memory_intro))
            content.place(button(R.string.memory_categories) { categories(state.categories) }, 8, WRAP)
            val drafts = state.visibleDrafts
            if (drafts.isNotEmpty()) {
                val heading = row()
                heading.addView(section(R.string.memory_to_review), LinearLayout.LayoutParams(0, WRAP, 1f))
                heading.addView(tag(drafts.size.toString()))
                content.place(heading, 28)
                drafts.forEach { draft -> content.place(suggestion(draft), 12) }
            } else if (state.kept.isEmpty()) {
                content.place(body(activity.getString(R.string.memory_empty), 14f, colors.textSecondary), 28)
            }
            if (state.kept.isNotEmpty()) {
                content.place(section(R.string.memory_saved_memories), 28)
                val saved = card()
                state.kept.asReversed().forEachIndexed { index, memory ->
                    if (index != 0) saved.place(divider())
                    saved.place(savedRow(memory))
                }
                content.place(saved, 16)
            }
            val privacy = body(activity.getString(R.string.memory_private_notice), 14f, colors.textSecondary).apply {
                boxPadding(14, 12)
                background = shape(colors.surfaceMuted, 12)
            }
            content.place(privacy, 20)
        }

        private fun suggestion(draft: BrowsingMemory) = card().apply {
            boxPadding(16, 16)
            place(categoryTag(draft.category), width = WRAP)
            place(body(draft.text, 17f, colors.textPrimary, strong = true), 16)
            place(body(activity.getText(R.string.memory_reason), 14f, colors.textSecondary), 6)
            place(button(R.string.memory_review_suggestion, primary = true) { detail(draft, false) }, 16, WRAP)
        }

        private fun savedRow(memory: BrowsingMemory) = row().apply {
            boxPadding(12, 10)
            minimumHeight = dp(64)
            background = ripple(null, 12)
            addView(categoryIcon(memory.category))
            addView(stack().apply {
                setPaddingRelative(dp(12), 0, dp(12), 0)
                place(body(memory.text, 16f, colors.textPrimary, strong = true))
                place(body(label(memory.category), 12f, colors.textTertiary), 2)
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(body("›", 22f, colors.textTertiary).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            isFocusable = true
            setOnClickListener { if (!busy) detail(memory, true) }
        }

        private fun detail(memory: BrowsingMemory, saved: Boolean) {
            showPane(if (saved) R.string.memory_saved_memory else R.string.memory_review_title,
                activity.getString(R.string.memory_from_personal, label(memory.category)))
            content.place(button(R.string.memory_all, plain = true, action = ::showInbox), 8, WRAP)
            val details = card().apply { boxPadding(16, 16) }
            details.place(row().apply {
                addView(categoryIcon(memory.category))
                addView(categoryTag(memory.category), LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) })
            })
            val title = body(activity.getString(R.string.memory_editor_label), 15f, colors.textPrimary, strong = true)
            details.place(title, 16)
            val editor = if (saved) {
                details.place(body(memory.text, 16f, colors.textPrimary), 8)
                null
            } else {
                EditText(activity).apply {
                    id = View.generateViewId()
                    title.labelFor = id
                    setText(memory.text)
                    setTextColor(colors.textPrimary.toInt())
                    setTextSize(16f)
                    minimumHeight = dp(84)
                    gravity = Gravity.TOP or Gravity.START
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    filters = arrayOf(InputFilter.LengthFilter(512))
                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    boxPadding(12, 12)
                    background = shape(colors.surfaceRaised, 10, colors.textTertiary)
                    details.place(this, 4)
                }
            }
            details.place(stack().apply {
                boxPadding(12, 12)
                background = shape(colors.surfaceMuted, 12, colors.borderSubtle)
                place(body(activity.getString(R.string.memory_why), 16f, colors.textPrimary, strong = true))
                place(body(activity.getText(R.string.memory_reason), 14f, colors.textSecondary), 6)
            }, 16)
            if (editor != null) {
                val buttons = row()
                buttons.addView(button(R.string.memory_keep_full, primary = true) {
                    val text = editor.text.toString().trim()
                    if (text.isBlank()) {
                        editor.error = activity.getString(R.string.memory_enter_text)
                    } else {
                        hideKeyboard()
                        change { inbox.keepForUndo(memory.id, text) }
                    }
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                buttons.addView(button(R.string.memory_reject) {
                    hideKeyboard()
                    change { inbox.rejectForUndo(memory.id) }
                }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(8) })
                details.place(buttons, 16)
                details.place(button(android.R.string.cancel, plain = true, action = ::showInbox), 8, WRAP)
            } else {
                details.place(button(R.string.memory_remove) { change { inbox.removeForUndo(memory.id) } }.apply {
                    contentDescription = activity.getText(R.string.memory_remove_accessibility)
                }, 16, WRAP)
            }
            content.place(details, 28)
        }

        private fun categories(selected: Set<MemoryCategory>) {
            showPane(R.string.memory_categories, activity.getString(R.string.memory_categories_intro))
            val chosen = selected.toMutableSet()
            val rows = card()
            MemoryCategory.entries.forEachIndexed { index, category ->
                if (index != 0) rows.place(divider())
                rows.place(row().apply {
                    boxPadding(12, 8)
                    minimumHeight = dp(56)
                    addView(categoryIcon(category))
                    addView(stack().apply {
                        setPaddingRelative(dp(12), 0, dp(12), 0)
                        place(body(label(category), 16f, colors.textPrimary, strong = true))
                        place(body(activity.getString(description(category)), 12f, colors.textTertiary), 2)
                    }, LinearLayout.LayoutParams(0, WRAP, 1f))
                    val toggle = Switch(activity).apply {
                        isChecked = category in chosen
                        contentDescription = label(category)
                        minHeight = dp(48)
                        trackTintList = switchColors(colors.actionBg, colors.surfaceTrack)
                        thumbTintList = switchColors(colors.textOnAction, colors.textTertiary)
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) chosen.add(category) else chosen.remove(category)
                        }
                    }
                    addView(toggle)
                    setOnClickListener { if (!busy) toggle.toggle() }
                })
            }
            content.place(rows, 20)
            content.place(row().apply {
                addView(button(R.string.memory_save_categories, primary = true) {
                    val categories = chosen.toSet()
                    hideKeyboard()
                    busy = true
                    BrowserMemoryRuntime.run({ inbox.choose(categories) }) { result ->
                        busy = false
                        if (session !== this@Session || !root.isShowing) return@run
                        if (result.isSuccess) showInbox() else showError()
                    }
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                addView(button(android.R.string.cancel, plain = true, action = ::showInbox),
                    LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(8) })
            }, 16)
        }

        private fun showPane(title: Int, subtitle: CharSequence) {
            undo.dismiss()
            onInbox = false
            revision++
            page(title, subtitle)
        }

        private fun page(title: Int, subtitle: CharSequence) {
            hideKeyboard()
            content.removeAllViews()
            // In v12 the bar carries the title (spec: a heading that only repeats the bar title is hidden).
            if (v12) {
                barTitle.text = activity.getString(title)
                barBack.contentDescription = activity.getString(if (onInbox) R.string.memory_close else R.string.library_back)
            }
            if (!v12) content.place(row().apply {
                addView(body(activity.getString(title), 34f, colors.textPrimary).apply {
                    typeface = resources.getFont(CoreR.font.lemma_drive_display_medium)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                if (onInbox) {
                    addView(button(android.R.string.cancel, plain = true, action = ::dismiss).apply {
                        text = "×"
                        contentDescription = activity.getString(R.string.memory_close)
                        textSize = 22f
                        minimumWidth = dp(48)
                    })
                }
            })
            content.place(body(subtitle, 14f, colors.textSecondary), if (v12) 0 else 6)
            scroll.scrollTo(0, 0)
            scroll.requestFocus()
        }

        private fun change(apply: () -> MemoryChange?) {
            undo.dismiss()
            busy = true
            val sink = keptSink()
            BrowserMemoryRuntime.run(apply) { result ->
                busy = false
                val change = result.getOrNull()
                if (session !== this || !root.isShowing) {
                    if (change != null) commit(change, sink)
                    return@run
                }
                if (change == null) {
                    showError()
                    return@run
                }
                showInbox()
                undo.show(root, colors, activity.getText(if (change is MemoryChange.Kept) R.string.memory_kept else R.string.memory_removed),
                    onUndo = {
                        BrowserMemoryRuntime.run({ inbox.undo(change) }) { undone ->
                            if (session === this && root.isShowing) {
                                if (!undone.getOrDefault(false)) showError()
                                if (onInbox) showInbox()
                            }
                        }
                    },
                    onDismiss = { commit(change, sink) })
            }
        }

        private fun commit(change: MemoryChange, sink: KeptMemorySink?) {
            BrowserMemoryRuntime.run({ inbox.commit(change, sink) }) { result ->
                if (!result.getOrDefault(false) && !activity.isFinishing && !activity.isDestroyed) {
                    showError()
                    if (session === this && root.isShowing && onInbox) showInbox()
                }
            }
        }

        private fun hideKeyboard() {
            root.findFocus()?.let { activity.getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(it.windowToken, 0) }
        }

        private fun showError() = Toast.makeText(activity, R.string.memory_unavailable, Toast.LENGTH_SHORT).show()

        private fun stack() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }

        private fun card() = stack().apply { background = shape(colors.surfaceRaised, 16, colors.borderSubtle) }

        private fun divider() = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(1))
            setBackgroundColor(colors.borderSubtle.toInt())
        }

        private fun section(text: Int) = body(activity.getString(text), 17f, colors.textPrimary, strong = true).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        }

        private fun body(content: CharSequence, size: Float, ink: Long, strong: Boolean = false) = TextView(activity).apply {
            text = content
            textSize = size
            typeface = resources.getFont(if (strong) CoreR.font.lemma_drive_body_semibold else CoreR.font.lemma_drive_body_regular)
            setTextColor(ink.toInt())
        }

        private fun categoryIcon(category: MemoryCategory): TextView {
            val (ink, fill) = when (category) {
                MemoryCategory.MUSIC, MemoryCategory.LEARNING -> colors.subjectGeometry to colors.subjectGeometrySubtle
                MemoryCategory.FOOD, MemoryCategory.SHOPPING -> colors.statusWarning to colors.statusWarningSubtle
                MemoryCategory.NEWS -> colors.textSecondary to colors.surfaceMuted
                MemoryCategory.HOBBIES -> colors.statusSuccess to colors.statusSuccessSubtle
            }
            return body(categoryMark(category), 17f, ink, strong = true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                gravity = Gravity.CENTER
                background = shape(fill, 10)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        private fun categoryTag(category: MemoryCategory) = tag(label(category))

        private fun tag(text: String) = body(text, 12f, colors.selectionFg, strong = true).apply {
            boxPadding(8, 4)
            background = shape(colors.selectionSubtle, 8)
        }

        private fun button(text: Int, primary: Boolean = false, plain: Boolean = false, action: () -> Unit) = Button(activity).apply {
            setText(text)
            isAllCaps = false
            textSize = 14f
            typeface = resources.getFont(CoreR.font.lemma_drive_body_semibold)
            minHeight = dp(48)
            minimumHeight = dp(48)
            minWidth = 0
            minimumWidth = 0
            gravity = Gravity.CENTER
            stateListAnimator = null
            val fill = when {
                primary -> shape(colors.actionBg, 12)
                plain -> null
                else -> shape(colors.surfaceRaised, 12, colors.borderSubtle)
            }
            background = ripple(fill, 12)
            boxPadding(16, 8)
            setTextColor((if (primary) colors.textOnAction else colors.textPrimary).toInt())
            setOnClickListener { if (!busy) action() }
        }

        private fun ripple(fill: GradientDrawable?, radius: Int) = RippleDrawable(
            ColorStateList.valueOf(colors.selectionSubtle.toInt()), fill, shape(0xFFFFFFFF, radius))

        private fun shape(fill: Long, radius: Int, stroke: Long? = null) = GradientDrawable().apply {
            setColor(fill.toInt())
            cornerRadius = dp(radius).toFloat()
            stroke?.let { setStroke(dp(1), it.toInt()) }
        }

        private fun switchColors(on: Long, off: Long) = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(on.toInt(), off.toInt()))

        private fun LinearLayout.place(view: View, top: Int = 0, width: Int = MATCH) {
            val params = view.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(width, WRAP)
            params.topMargin = dp(top)
            addView(view, params)
        }

        private fun View.boxPadding(horizontal: Int, vertical: Int) = setPadding(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical))
    }

    private fun label(category: MemoryCategory): String = activity.getString(category.labelResource)

    private fun description(category: MemoryCategory) = when (category) {
        MemoryCategory.MUSIC -> R.string.memory_music_description
        MemoryCategory.FOOD -> R.string.memory_food_description
        MemoryCategory.LEARNING -> R.string.memory_learning_description
        MemoryCategory.SHOPPING -> R.string.memory_shopping_description
        MemoryCategory.NEWS -> R.string.memory_news_description
        MemoryCategory.HOBBIES -> R.string.memory_hobbies_description
    }

    private fun categoryMark(category: MemoryCategory) = when (category) {
        MemoryCategory.MUSIC -> "♫"
        MemoryCategory.FOOD -> "♨"
        MemoryCategory.LEARNING -> "◇"
        MemoryCategory.SHOPPING -> "□"
        MemoryCategory.NEWS -> "≡"
        MemoryCategory.HOBBIES -> "❧"
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()

    private companion object {
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}
