// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.app.Activity
import android.app.Application
import android.os.Bundle

/** Observes the owner leaving checkout for Android and returning, without changing B24 authority. */
internal class DrivePaymentPresentation(
    private val activity: Activity,
    private val chrome: DriveChrome,
) : Application.ActivityLifecycleCallbacks, AutoCloseable {
    private var closed = false

    init { activity.application.registerActivityLifecycleCallbacks(this) }

    override fun onActivityPaused(activity: Activity) {
        if (!closed && activity === this.activity) chrome.onPaymentWindowLeft(
            !activity.isChangingConfigurations && !activity.isFinishing && !activity.isInPictureInPictureMode)
    }

    override fun onActivityResumed(activity: Activity) {
        if (!closed && activity === this.activity) chrome.onPaymentWindowReturned()
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (activity === this.activity) close()
    }

    override fun close() {
        if (closed) return
        closed = true
        activity.application.unregisterActivityLifecycleCallbacks(this)
        chrome.resetPaymentWindow()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
