// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.mini.MiniBrowserHost
import org.lemma.browser.shell.mini.MiniBrowserView
import org.lemma.browser.shell.mini.MiniOmnibox
import org.lemma.browser.shell.mini.MiniState
import org.lemma.browser.shell.mini.MiniTabPresentation
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.geckoPersonalTab
import org.mozilla.geckoview.GeckoSession

internal object B39MiniMediaFixture {
    private const val AUDIO_FIXTURE_URL = "http://127.0.0.1:8765/b9-media.html"

    @JvmStatic
    fun inlineAudioLeavesWithoutPictureInPicture(
        activity: MainActivity, instrumentation: Instrumentation, playFixtureAudio: Runnable,
    ) {
        check(activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            "The fixture requires a PiP-capable device so an erroneous request would be observable"
        }
        val fixture = instrumentation.onUi { AudioTab(activity) }
        try {
            await("the B9 media page visible in the mini window") {
                instrumentation.onUi {
                    activity.hasWindowFocus() && fixture.title == "Fixture browser media" &&
                        fixture.mini.controller.snapshot.pageVisible
                }
            }
            playFixtureAudio.run()
            await("the B9 audio notification reporting playing media") {
                instrumentation.onUi { fixture.title == "Fixture audio playing" } &&
                    audioNotification(activity)?.playbackState?.state == PlaybackState.STATE_PLAYING
            }

            instrumentation.onUi {
                check(fixture.mini.controller.snapshot.pageVisible)
                fixture.mini.onHostUserLeaveHint()
                fixture.checkBackgroundBubble()
                check(activity.moveTaskToBack(true)) { "Could not put the sample in the background" }
            }
            await("the same audio notification playing with the sample in the background") {
                instrumentation.onUi { !activity.hasWindowFocus() } &&
                    audioNotification(activity)?.playbackState?.state == PlaybackState.STATE_PLAYING
            }
            instrumentation.onUi(fixture::checkBackgroundBubble)
        } finally {
            instrumentation.onUi {
                try {
                    audioNotification(activity)?.transportControls?.stop()
                } finally {
                    fixture.close()
                }
            }
        }
    }

    private class AudioTab(private val activity: MainActivity) : AutoCloseable {
        var title = ""
            private set
        private val full = ProfileManager(activity).openPersonal(activity, AUDIO_FIXTURE_URL) { title = it }
        private val tab = geckoPersonalTab("b39-audio", full)
        private val layer = FrameLayout(activity)
        private var pipRequested = false
        val mini = MiniBrowserView(activity, object : MiniBrowserHost {
            override fun openInFull(tab: MiniPersonalTab<GeckoSession>) = error("Unexpected full-browser handoff")
            override fun openPrivateLink(address: String) = error("Unexpected Private link route")
            override fun presentationFor(tab: MiniPersonalTab<GeckoSession>) =
                MiniTabPresentation(title, AUDIO_FIXTURE_URL)
            override fun onMiniPictureInPictureChanged(inPictureInPicture: Boolean) {
                if (inPictureInPicture) pipRequested = true
            }
        }, MiniOmnibox { _, _, _ -> error("Unexpected omnibox opening") })

        init {
            layer.addView(full.view, matchParent())
            layer.addView(mini, matchParent())
            activity.addContentView(layer, matchParent())
            check(mini.openTab(tab, MiniState.FLOAT) == MiniTabOpenResult.Opened(tab, null))
            full.view.visibility = View.GONE
        }

        fun checkBackgroundBubble() {
            check(!pipRequested && !activity.isInPictureInPictureMode) { "Audio requested picture-in-picture" }
            val state = mini.controller.snapshot
            check(state.state == MiniState.BUBBLE && !state.closed && !state.foreground && !state.visible)
            check(state.selectedTabId == tab.id && mini.geckoView.session === tab.session) {
                "Leaving the app must retain the audio tab in the bubble"
            }
        }

        override fun close() {
            try {
                mini.close()
            } finally {
                try {
                    full.close()
                } finally {
                    (layer.parent as? ViewGroup)?.removeView(layer)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun audioNotification(context: Context): MediaController? {
        val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
        for (posted in notifications.activeNotifications) {
            val notification = posted.notification
            if (notification.channelId != "lemma_browser_media") continue
            val token = notification.extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION) ?: continue
            val controller = MediaController(context, token)
            if (controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) == "Lemma test tone") return controller
        }
        return null
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $description" }
            SystemClock.sleep(50)
        }
    }

    private fun matchParent() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
}
