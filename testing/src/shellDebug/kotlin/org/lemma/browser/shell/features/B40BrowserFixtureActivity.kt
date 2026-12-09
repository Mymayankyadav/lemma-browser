// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.lemma.browser.approvals.BrowserSurfaceHost
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R

/** A debug-only host with the real personal browser, opted in through its public B40 contract. */
class B40BrowserFixtureActivity : Activity(), BrowserSurfaceHost {
    override val browserSurfaceOptions = BrowserSurfaceOptions(enabled = true)
    private var tabs: ManualTabView? = null
    var pictureInPictureActions: List<RemoteAction> = emptyList()
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fixtureAddress = "http://127.0.0.1:8765/b9-media.html"
        val browser = ManualTabView.personal(this, fixtureAddress)
        tabs = browser
        setContentView(browser)
        // The full suite can leave a selection in the disposable sample app's Room store.
        val address = browser.findViewById<EditText>(R.id.browser_address)
        if (address.text.toString() != fixtureAddress) {
            address.setText(fixtureAddress)
            address.onEditorAction(EditorInfo.IME_ACTION_GO)
        }
    }

    override fun enterPictureInPictureMode(params: PictureInPictureParams): Boolean =
        super.enterPictureInPictureMode(params).also { entered ->
            if (entered) capturePictureInPictureActions(params)
        }

    override fun setPictureInPictureParams(params: PictureInPictureParams) {
        super.setPictureInPictureParams(params)
        capturePictureInPictureActions(params)
    }

    private fun capturePictureInPictureActions(params: PictureInPictureParams) {
        if (Build.VERSION.SDK_INT >= 33) pictureInPictureActions = params.actions.toList()
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        tabs?.onPictureInPictureModeChanged(inPictureInPictureMode)
    }

    override fun onDestroy() {
        try {
            tabs?.close()
        } finally {
            super.onDestroy()
        }
    }
}
