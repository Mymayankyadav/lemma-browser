// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.content.res.Configuration
import android.os.Bundle
import org.lemma.browser.approvals.BrowserSurfaceHost
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.shell.ManualTabView
import java.io.File
import java.util.UUID

/** A debug-only host with the real personal browser, opted in through its public B40 contract. */
class B40BrowserFixtureActivity : Activity(), BrowserSurfaceHost {
    override val browserSurfaceOptions = BrowserSurfaceOptions(enabled = true)
    private var tabs: ManualTabView? = null
    private val fixtureFiles = lazy {
        File(cacheDir, "b40-tabs-${UUID.randomUUID()}").apply { check(mkdir()) }
    }

    override fun getNoBackupFilesDir(): File = fixtureFiles.value

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val browser = ManualTabView.personal(this, "http://127.0.0.1:8765/b9-media.html")
        tabs = browser
        setContentView(browser)
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        tabs?.onPictureInPictureModeChanged(inPictureInPictureMode)
    }

    override fun onDestroy() {
        try {
            tabs?.close()
        } finally {
            if (fixtureFiles.isInitialized()) fixtureFiles.value.deleteRecursively()
            super.onDestroy()
        }
    }
}
