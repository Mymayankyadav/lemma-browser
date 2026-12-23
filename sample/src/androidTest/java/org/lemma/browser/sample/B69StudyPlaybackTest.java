// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.Map;
import org.lemma.browser.shell.features.MediaPlaybackService;
import org.lemma.browser.shell.omnibox.BrowserChromePreferences;
import org.lemma.browser.shell.pagetools.NarrationCommands;
import org.lemma.browser.shell.pagetools.NarrationNotification;

/** The app supplies only a start event. Exercise the service and its normal narration callbacks. */
public final class B69StudyPlaybackTest extends GuardedBrowserFixtureTest {
    public void testStudyStartPausesThePlayingSessionUnlessTheOwnerTurnedQuietOff() {
        Instrumentation device = getInstrumentation();
        Context app = device.getTargetContext().getApplicationContext();
        SharedPreferences store = app.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE);
        String[] keys = {BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK,
                BrowserChromePreferences.KEY_QUIET_WHEN_STUDYING};
        Map<String, ?> before = store.getAll();
        NarrationNotification service = MediaPlaybackService.narrationNotification(app, false);
        class Lecture implements NarrationCommands {
            int pauses;
            boolean playing;
            @Override public void play() {
                playing = true;
                service.started(this, "Lecture");
            }
            @Override public void pause() {
                pauses++;
                playing = false;
                service.paused(this, "Lecture");
            }
            @Override public void stop() { fail("Study should pause the lecture, never stop it"); }
        }
        Lecture lecture = new Lecture();
        try {
            store.edit().putBoolean(keys[0], true).putBoolean(keys[1], true).remove(keys[2]).apply();
            getActivity();
            device.waitForIdleSync();
            device.runOnMainSync(lecture::play);
            device.waitForIdleSync();
            device.runOnMainSync(MediaPlaybackService::studyStarted);
            assertEquals(1, lecture.pauses);
            assertFalse(lecture.playing);
            device.runOnMainSync(() -> {
                new BrowserChromePreferences(app).setQuietWhenStudying(false);
                lecture.play();
                MediaPlaybackService.studyStarted();
            });
            assertEquals(1, lecture.pauses);
            assertTrue(lecture.playing);
        } finally {
            device.runOnMainSync(() -> service.clear(lecture));
            SharedPreferences.Editor editor = store.edit();
            for (String key : keys) {
                if (before.containsKey(key)) editor.putBoolean(key, (Boolean) before.get(key));
                else editor.remove(key);
            }
            editor.apply();
        }
    }
}
