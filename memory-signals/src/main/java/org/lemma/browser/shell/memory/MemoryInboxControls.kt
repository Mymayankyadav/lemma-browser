// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.lemmaColors
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

internal class MemoryInboxControls(private val activity: Activity) {
    var keptSink: KeptMemorySink? = null
    private val inbox = BrowserMemoryRuntime.inbox(activity)
    private var memoryPages: MemoryPages? = null
    private var dialog: AlertDialog? = null
    private var closed = false

    init { MemorySignalJob.schedule(activity.applicationContext) }

    fun open() {
        if (closed || activity.isFinishing) return
        val options = BrowserSurfaceOptions.from(activity)
        val v12 = BrowserChromePreferences(activity).v12Look
        if (options.enabled || v12) {
            dialog?.dismiss()
            dialog = null
            val pages = memoryPages ?: MemoryPages(activity, inbox) { keptSink }.also { memoryPages = it }
            // B43 VP05: the v12 tokens while v12 is on (read when Browsing memories opens).
            val colors = options.palette(activity)
            pages.open(if (v12) V12Tokens.palette(activity).lemmaColors(colors) else colors)
        } else {
            memoryPages?.dismiss()
            openLegacy()
        }
    }

    private fun openLegacy() = load { state ->
        val drafts = state.visibleDrafts
        val labels = drafts.map { activity.getString(R.string.memory_list_label, label(it.category), it.text) }
        show(AlertDialog.Builder(activity)
            .setTitle(R.string.memory_browsing)
            .apply {
                if (labels.isEmpty()) setMessage(R.string.memory_empty)
                else setItems(labels.toTypedArray()) { _, position -> review(drafts[position]) }
            }
            .setNeutralButton(R.string.memory_categories) { _, _ -> choose(state.categories) }
            .setPositiveButton(android.R.string.ok, null)
            .create())
    }

    private fun choose(categories: Set<MemoryCategory>) {
        val values = MemoryCategory.entries
        val selected = categories.toMutableSet()
        show(AlertDialog.Builder(activity)
            .setTitle(R.string.memory_categories)
            .setMultiChoiceItems(values.map(::label).toTypedArray(), values.map { it in selected }.toBooleanArray()) { _, i, on ->
                if (on) selected.add(values[i]) else selected.remove(values[i])
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> openLegacy() }
            .setPositiveButton(R.string.memory_save) { _, _ ->
                BrowserMemoryRuntime.run({ inbox.choose(selected) }) { saved ->
                    if (saved.isFailure) showError()
                    else openLegacy()
                }
            }.create())
    }

    private fun review(draft: BrowsingMemory) {
        val text = EditText(activity).apply {
            setText(draft.text)
            filters = arrayOf(InputFilter.LengthFilter(512))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val review = AlertDialog.Builder(activity)
            .setTitle(label(draft.category))
            .setView(text)
            .setNegativeButton(android.R.string.cancel) { _, _ -> openLegacy() }
            .setNeutralButton(R.string.memory_reject) { _, _ ->
                BrowserMemoryRuntime.run({ inbox.reject(draft.id) }) { saved ->
                    if (saved.isFailure) showError() else openLegacy()
                }
            }
            .setPositiveButton(R.string.memory_keep, null)
            .create()
        show(review)
        review.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { keep(review, draft.id, text) }
    }

    private fun keep(review: AlertDialog, id: String, text: EditText) {
        val ownerText = text.text.toString().trim()
        if (ownerText.isEmpty()) {
            text.error = activity.getString(R.string.memory_enter_text)
            return
        }
        val button = review.getButton(AlertDialog.BUTTON_POSITIVE)
        button.isEnabled = false
        val sink = keptSink
        BrowserMemoryRuntime.run({ inbox.keep(id, ownerText, sink) }) { kept ->
            if (closed || dialog !== review) return@run
            if (kept.getOrDefault(false)) {
                review.dismiss()
                Toast.makeText(activity, R.string.memory_saved, Toast.LENGTH_SHORT).show()
                openLegacy()
            } else {
                button.isEnabled = true
                showError()
            }
        }
    }

    private fun label(category: MemoryCategory): String = activity.getString(category.labelResource)

    private fun load(ready: (MemoryInboxState) -> Unit) {
        BrowserMemoryRuntime.run(inbox::state) { state ->
            if (!closed) state.fold(ready) { showError() }
        }
    }

    private fun show(next: AlertDialog) {
        if (closed || activity.isFinishing) return
        dialog?.dismiss()
        dialog = next
        next.show()
    }

    private fun showError() {
        if (!closed) Toast.makeText(activity, R.string.memory_unavailable, Toast.LENGTH_SHORT).show()
    }

    fun close() {
        closed = true
        dialog?.dismiss()
        dialog = null
        memoryPages?.dismiss()
        memoryPages = null
        keptSink = null
    }
}

internal val MemoryCategory.labelResource: Int get() = when (this) {
    MemoryCategory.MUSIC -> R.string.memory_music
    MemoryCategory.FOOD -> R.string.memory_food
    MemoryCategory.LEARNING -> R.string.memory_learning
    MemoryCategory.SHOPPING -> R.string.memory_shopping
    MemoryCategory.NEWS -> R.string.memory_news
    MemoryCategory.HOBBIES -> R.string.memory_hobbies
}
