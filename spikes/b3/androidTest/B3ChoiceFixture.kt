// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.util.Log
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse

/** Embedder for the two fixed HTML select choices, used only in the installed test APK. */
internal class B3ChoiceFixture(
    private val activity: Activity,
    private val session: GeckoSession,
    private val isFixturePage: () -> Boolean,
) : GeckoSession.PromptDelegate {
    private val labels = listOf("Dropdown blue", "Dropdown green")
    private var active: AlertDialog? = null
    private var rejected: String? = null

    override fun onChoicePrompt(session: GeckoSession, prompt: ChoicePrompt): GeckoResult<PromptResponse>? {
        if (session !== this.session || !isFixturePage() || active != null) return null
        if ((prompt.type != ChoicePrompt.Type.SINGLE && prompt.type != ChoicePrompt.Type.MENU) ||
            prompt.choices.map { it.label } != labels ||
            prompt.choices.any { it.disabled || it.separator || it.items != null } ||
            prompt.choices.filter { it.selected }.map { it.label } != labels.take(1)
        ) {
            rejected = "Unexpected fixture choices for Gecko type ${prompt.type}: " +
                prompt.choices.joinToString { "${it.label} (selected=${it.selected}, disabled=${it.disabled})" }
            return null
        }

        val result = GeckoResult<PromptResponse>()
        val dialog = AlertDialog.Builder(activity)
            .setTitle("B3 fixture dropdown")
            .setItems(labels.toTypedArray()) { _, row ->
                if (!prompt.isComplete && isFixturePage()) result.complete(prompt.confirm(prompt.choices[row]))
            }
            .setNegativeButton("Cancel", null)
            .create()
        active = dialog
        dialog.setOnDismissListener {
            active = null
            if (!prompt.isComplete) result.complete(prompt.dismiss())
        }
        dialog.show()
        return result
    }

    fun hasFocusedDialog(): Boolean {
        check(rejected == null) { checkNotNull(rejected) }
        val dialog = active ?: return false
        return isFixturePage() && dialog.isShowing && dialog.window?.decorView?.hasWindowFocus() == true
    }

    fun cancel() {
        check(hasFocusedDialog())
        val cancel = checkNotNull(active?.getButton(DialogInterface.BUTTON_NEGATIVE))
        check(cancel.isShown)
        Log.i("LemmaB3", "actor=fixture-test command=cancel-dropdown route=owned-dialog-button")
        check(cancel.performClick())
    }

    fun chooseGreen() {
        check(hasFocusedDialog())
        val list = checkNotNull(active?.listView)
        val position = 1
        val row = checkNotNull(list.getChildAt(position - list.firstVisiblePosition))
        check(row.isShown && list.adapter.getItem(position) == labels[position])
        Log.i("LemmaB3", "actor=fixture-test command=select-dropdown-green route=owned-dialog-item")
        check(list.performItemClick(row, position, list.adapter.getItemId(position)))
    }

    fun close() {
        active?.dismiss()
    }
}
