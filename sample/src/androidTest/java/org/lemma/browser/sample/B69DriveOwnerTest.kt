// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Intent
import android.test.InstrumentationTestCase
import org.lemma.browser.core.B69DriveOwnerFixture

class B69DriveOwnerTest : InstrumentationTestCase() {
    fun testOnlyOwnerTapsReopenReadRemindOrReturn() {
        val test = instrumentation
        val activity = test.startActivitySync(Intent(test.targetContext, LinePartsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LinePartsActivity
        try {
            lateinit var fixture: B69DriveOwnerFixture
            test.runOnMainSync {
                fixture = B69DriveOwnerFixture(activity)
                activity.setContentView(fixture.chrome)
            }
            test.waitForIdleSync()
            test.runOnMainSync { fixture.exercisePicturesAndReopen() }
            test.runOnMainSync { fixture.confirmPayment() }
            test.waitForIdleSync()
            test.runOnMainSync { fixture.requestReminder() }
            test.waitForIdleSync()
            test.runOnMainSync { fixture.finishReview() }
            test.waitForIdleSync()
            test.runOnMainSync { fixture.returnAfterReview() }
        } finally {
            test.runOnMainSync { activity.finish() }
        }
    }
}
