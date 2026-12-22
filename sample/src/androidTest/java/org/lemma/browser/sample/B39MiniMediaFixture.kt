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
import org.lemma.browser.shell.R
import org.lemma.browser.shell.mini.MiniBrowserHost
import org.lemma.browser.shell.mini.MiniBrowserView
import org.lemma.browser.shell.mini.MiniState
import org.lemma.browser.shell.mini.MiniTabPresentation
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.geckoPersonalTab
import org.mozilla.geckoview.GeckoSession
import java.util.function.Consumer
import kotlin.math.roundToInt

internal object B39MiniMediaFixture {
    private const val MEDIA_FIXTURE_URL = "http://127.0.0.1:8765/b9-media.html"

    @JvmStatic
    fun inlineAudioLeavesWithoutPictureInPicture(
        activity: MainActivity, instrumentation: Instrumentation, playFixtureAudio: Runnable,
    ) {
        requirePictureInPicture(activity)
        val fixture = instrumentation.onUi { MediaTab(activity) }
        var audio: MediaController? = null
        try {
            awaitVisible(activity, instrumentation, fixture)
            awaitNoPlayingNotification(activity)
            playFixtureAudio.run()
            awaitTitle(instrumentation, fixture, "Fixture audio playing")
            val playing = awaitPlayingNotification(activity)
            audio = playing

            instrumentation.onUi {
                check(fixture.mini.controller.snapshot.pageVisible)
                fixture.mini.onHostUserLeaveHint()
                fixture.checkBackgroundBubble()
                check(activity.moveTaskToBack(true)) { "Could not put the sample in the background" }
            }
            await("the same audio notification playing with the sample in the background") {
                instrumentation.onUi { !activity.hasWindowFocus() } &&
                    mediaNotifications(activity).any {
                        it.sessionToken == playing.sessionToken && it.playbackState?.state == PlaybackState.STATE_PLAYING
                    }
            }
            instrumentation.onUi(fixture::checkBackgroundBubble)
        } finally {
            instrumentation.onUi {
                try {
                    audio?.transportControls?.stop()
                } finally {
                    fixture.close()
                }
            }
        }
    }

    @JvmStatic
    fun inlineVideoEntersPictureInPicture(
        activity: MainActivity, instrumentation: Instrumentation, playFixtureVideo: Runnable,
    ) {
        requirePictureInPicture(activity)
        val fixture = instrumentation.onUi { MediaTab(activity, MEDIA_FIXTURE_URL + "?embed=1") }
        try {
            awaitVisible(activity, instrumentation, fixture)
            playFixtureVideo.run()
            awaitTitle(instrumentation, fixture, "Fixture inline video playing")
            instrumentation.onUi {
                check(fixture.mini.controller.snapshot.pageVisible)
                fixture.mini.onHostUserLeaveHint()
            }
            await("Android picture-in-picture for an embedded inline video that never entered fullscreen") {
                instrumentation.onUi {
                    fixture.pipRequested && activity.isInPictureInPictureMode &&
                        fixture.mini.geckoView.session === fixture.tab.session
                }
            }
        } finally {
            try {
                instrumentation.onUi(fixture::close)
            } finally {
                // The caller only finishes the window, and Android keeps the entry of a task that ends while it is pinned.
                instrumentation.onUi { if (activity.isInPictureInPictureMode) activity.finishAndRemoveTask() }
            }
        }
    }

    @JvmStatic
    fun playingFullTabKeepsBubbleControls(
        activity: MainActivity, instrumentation: Instrumentation, playFixtureAudio: Runnable, click: Consumer<String>,
    ) {
        awaitNoPlayingNotification(activity)
        playFixtureAudio.run()
        val audio = awaitPlayingNotification(activity)
        val mini = instrumentation.onUi {
            val shell = activity.tray
            val selection = checkNotNull(shell.selectedPersonalTab())
            val tab = checkNotNull(shell.personalTabForMini(selection.id))
            MiniBrowserView(activity, object : MiniBrowserHost {
                override fun openInFull(tab: MiniPersonalTab<GeckoSession>) = Unit
                override fun openPrivateLink(address: String) = error("Unexpected Private link route")
                override fun presentationFor(tab: MiniPersonalTab<GeckoSession>) =
                    MiniTabPresentation(address = selection.address)
            }).apply {
                activity.addContentView(this, matchParent())
                check(!isLaidOut) { "The fixture must open the bubble before the mini view's first layout" }
                check(openTab(tab, MiniState.BUBBLE) == MiniTabOpenResult.Opened(tab, null))
            }
        }
        try {
            val diameter = (56 * activity.resources.displayMetrics.density).roundToInt()
            val bubble = instrumentation.onUi { mini.findViewById<View>(R.id.mini_bubble) }
            await("the transferred tab's bubble at 56 dp", detail = {
                instrumentation.onUi {
                    "Bounds: ${mini.controller.snapshot.layout.bounds}, shown: ${bubble.isShown}, " +
                        "bubble: ${bubble.width}×${bubble.height}px, expected: ${diameter}px"
                }
            }) {
                instrumentation.onUi { bubble.isShown && bubble.width == diameter && bubble.height == diameter }
            }
            openBubbleMenu(instrumentation, mini)
            click.accept(activity.getString(R.string.browser_pause))
            await("the original full tab's media session to pause from the bubble") {
                audio.playbackState?.state == PlaybackState.STATE_PAUSED
            }
            openBubbleMenu(instrumentation, mini)
            click.accept(activity.getString(R.string.browser_play))
            await("the original full tab's media session to resume from the bubble") {
                audio.playbackState?.state == PlaybackState.STATE_PLAYING
            }
        } finally {
            instrumentation.onUi {
                audio.transportControls.stop()
                mini.close()
                (mini.parent as? ViewGroup)?.removeView(mini)
            }
        }
    }

    private fun openBubbleMenu(instrumentation: Instrumentation, mini: MiniBrowserView) {
        instrumentation.onUi { check(mini.findViewById<View>(R.id.mini_bubble).performLongClick()) }
    }

    private fun requirePictureInPicture(activity: MainActivity) {
        check(activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            "The fixture requires a PiP-capable device"
        }
    }

    private fun awaitVisible(activity: MainActivity, instrumentation: Instrumentation, fixture: MediaTab) {
        await("the B9 media page visible in the mini window") {
            instrumentation.onUi {
                activity.hasWindowFocus() && fixture.title == "Fixture browser media" &&
                    fixture.mini.controller.snapshot.pageVisible
            }
        }
    }

    private fun awaitTitle(instrumentation: Instrumentation, fixture: MediaTab, expected: String) {
        await("Gecko to report \"$expected\"", detail = { instrumentation.onUi { "Last title: ${fixture.title}" } }) {
            instrumentation.onUi { fixture.title == expected }
        }
    }

    private class MediaTab(private val activity: MainActivity, url: String = MEDIA_FIXTURE_URL) : AutoCloseable {
        var title = ""
            private set
        private val full = ProfileManager(activity).openPersonal(activity, url) { title = it }
        val tab = geckoPersonalTab("b39-media", full)
        private val layer = FrameLayout(activity)
        var pipRequested = false
            private set
        val mini = MiniBrowserView(activity, object : MiniBrowserHost {
            override fun openInFull(tab: MiniPersonalTab<GeckoSession>) = error("Unexpected full-browser handoff")
            override fun openPrivateLink(address: String) = error("Unexpected Private link route")
            override fun presentationFor(tab: MiniPersonalTab<GeckoSession>) =
                MiniTabPresentation(title, url)
            override fun onMiniPictureInPictureChanged(inPictureInPicture: Boolean) {
                if (inPictureInPicture) pipRequested = true
            }
        })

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

    private fun awaitPlayingNotification(context: Context): MediaController {
        var playing: MediaController? = null
        await(
            "Android to publish the playing B9 audio notification for Lemma test tone",
            detail = { mediaNotifications(context).map { it.fixtureTitle to it.playbackState?.state }.toString() },
        ) {
            playing = mediaNotifications(context).firstOrNull {
                it.fixtureTitle == "Lemma test tone" && it.playbackState?.state == PlaybackState.STATE_PLAYING
            }
            playing != null
        }
        return checkNotNull(playing)
    }

    private fun awaitNoPlayingNotification(context: Context) {
        await("the sample to start with no playing media notification") {
            mediaNotifications(context).none { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        }
    }

    private val MediaController.fixtureTitle: String?
        get() = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)

    @Suppress("DEPRECATION")
    private fun mediaNotifications(context: Context): List<MediaController> {
        val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
        return notifications.activeNotifications.mapNotNull { posted ->
            val notification = posted.notification
            if (notification.channelId != "lemma_browser_media") return@mapNotNull null
            val token = notification.extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)
            token?.let { MediaController(context, it) }
        }
    }

    private fun await(description: String, detail: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $description. ${detail()}" }
            SystemClock.sleep(50)
        }
    }

    private fun matchParent() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
}
