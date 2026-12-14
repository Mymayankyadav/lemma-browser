// SPDX-License-Identifier: MPL-2.0
@file:Suppress("DEPRECATION")
package org.lemma.browser.shell.companion

import android.app.Activity
import android.app.Fragment
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent

private fun speechIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)

internal fun companionSpeechAvailable(activity: Activity): Boolean =
    speechIntent().resolveActivity(activity.packageManager) != null

/** A native activity result, with no requirement for the embedding Activity to forward callbacks. */
internal fun launchCompanionSpeech(activity: Activity, result: (String) -> Unit) {
    val fragments = activity.fragmentManager
    val tag = "lemma.companion.speech"
    if (fragments.isStateSaved || fragments.findFragmentByTag(tag) != null || !companionSpeechAvailable(activity)) return
    val receiver = CompanionSpeechReceiver().apply { words = result }
    fragments.beginTransaction().add(receiver, tag).commitNow()
    try {
        receiver.startActivityForResult(speechIntent(), 1)
    } catch (_: ActivityNotFoundException) {
        receiver.finish()
    } catch (_: SecurityException) {
        receiver.finish()
    }
}

internal class CompanionSpeechReceiver : Fragment() {
    var words: ((String) -> Unit)? = null

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1) return
        val callback = words
        finish()
        if (resultCode == Activity.RESULT_OK) {
            data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                ?.takeIf(String::isNotBlank)?.let { callback?.invoke(it) }
        }
    }

    fun finish() {
        words = null
        fragmentManager?.beginTransaction()?.remove(this)?.commitAllowingStateLoss()
    }

    override fun onDestroy() {
        words = null
        super.onDestroy()
    }
}
