// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import org.lemma.browser.agent.CompanionJpeg;
import org.lemma.browser.agent.CompanionMask;
import org.lemma.browser.agent.CompanionMaskReason;
import org.lemma.browser.agent.CompanionRect;
import org.lemma.browser.agent.CompanionPaintWitness;
import org.lemma.browser.agent.CompanionPixels;
import org.lemma.browser.shell.companion.CaptureDraft;
import org.lemma.browser.shell.companion.CaptureRequest;
import org.lemma.browser.shell.companion.CompanionBrowser;
import org.lemma.browser.shell.companion.CompanionGecko;
import org.lemma.browser.shell.companion.CompanionTab;
import org.lemma.browser.shell.companion.PickerEntry;
import org.lemma.browser.shell.companion.PickerMap;
import org.mozilla.geckoview.GeckoView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertNotNull;
import static junit.framework.Assert.assertTrue;

final class B34GeckoFixture {
    private record Session(CompanionTab tab, GeckoView view, CompanionGecko bridge) {}

    static void run(CompanionBrowser view, Instrumentation test) throws Exception {
        Session page = session(view, test);
        PickerMap picker = awaitMap(test, page);
        PickerEntry table = picker.getEntries().stream().filter(entry -> entry.getName().equals("Classification table"))
            .findFirst().orElseThrow();
        Bitmap original = onUi(test, () -> {
            CompletableFuture<Bitmap> frame = new CompletableFuture<>();
            page.view().capturePixels().accept(frame::complete, frame::completeExceptionally);
            return frame;
        }).get(5, TimeUnit.SECONDS);
        assertNotNull(original);
        try {
            CaptureDraft full = capture(test, page, new CaptureRequest.Page(false, true));
            checkMasks(full, original);
            CaptureDraft region = capture(test, page, new CaptureRequest.Area(new CompanionRect(0f, 0f, 1f, .85f)));
            checkMasks(region, null);
            CaptureDraft element = capture(test, page, new CaptureRequest.Element(table.getId()));
            checkMasks(element, null);
            assertTrue(element.getOutline().contains("<table>"));
            assertTrue(element.getOutline().contains("One-time code"));
            assertTrue(!element.getOutline().matches("(?s).*(4111111111111111|413907|7812|432\\.10|Hidden fixture words|onclick).*"));
        } finally {
            original.recycle();
        }
    }

    static void refuses(CompanionBrowser view, Instrumentation test) throws Exception {
        Session blocked = session(view, test);
        for (CaptureRequest request : new CaptureRequest[] {
            new CaptureRequest.Selection("Fixture text"), new CaptureRequest.Page(false, true),
            new CaptureRequest.Element("pm:fixture"), new CaptureRequest.Image("pm:fixture"),
            new CaptureRequest.Video("pm:fixture"), new CaptureRequest.Area(new CompanionRect(0f, 0f, 1f, 1f)),
        }) {
            try {
                capture(test, blocked, request);
                throw new AssertionError("Never-ask accepted " + request);
            } catch (ExecutionException refused) {
                assertEquals("refused:never_ask", refused.getCause().getMessage());
            }
        }
    }

    static void moved(CompanionBrowser view, Instrumentation test) throws Exception {
        Session moved = session(view, test);
        awaitMap(test, moved);
        CaptureDraft result = capture(test, moved, new CaptureRequest.Page(false, true));
        checkMasks(result, null);
        Bitmap decoded = BitmapFactory.decodeByteArray(result.getJpeg().getBytes(), 0, result.getJpeg().getBytes().length);
        try {
            for (int y = 0; y < decoded.getHeight(); y++) {
                for (int x = 0; x < decoded.getWidth(); x++) {
                    assertTrue("A previous compositor frame retained red password glyphs", !glyphInk(decoded.getPixel(x, y)));
                }
            }
        } finally {
            decoded.recycle();
        }

        Bitmap stale = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        stale.eraseColor(Color.BLACK);
        try {
            var witnesses = List.of(
                new CompanionPaintWitness(new CompanionRect(0, 0, 8, 8), Color.RED),
                new CompanionPaintWitness(new CompanionRect(8, 0, 16, 8), Color.BLUE),
                new CompanionPaintWitness(new CompanionRect(0, 8, 8, 16), Color.GREEN),
                new CompanionPaintWitness(new CompanionRect(8, 8, 16, 16), Color.WHITE));
            assertTrue(!CompanionPixels.INSTANCE.isCovered(stale, 64, 64, List.of(), witnesses,
                new CompanionRect(0, 0, 16, 16)));
        } finally {
            stale.recycle();
        }
    }

    private static Session session(CompanionBrowser root, Instrumentation test) throws Exception {
        Field tab = CompanionBrowser.class.getDeclaredField("tab");
        Field view = CompanionBrowser.class.getDeclaredField("gecko");
        Method bridge = CompanionBrowser.class.getDeclaredMethod("bridge", CompanionTab.class);
        tab.setAccessible(true);
        view.setAccessible(true);
        bridge.setAccessible(true);
        return onUi(test, () -> {
            CompanionTab selected = (CompanionTab) tab.get(root);
            assertNotNull(selected);
            return new Session(selected, (GeckoView) view.get(root), (CompanionGecko) bridge.invoke(root, selected));
        });
    }

    private static PickerMap awaitMap(Instrumentation test, Session page) throws Exception {
        assertNotNull(page.bridge());
        for (int attempt = 0; attempt < 6; attempt++) {
            try {
                return onUi(test, () -> page.bridge().picker(page.tab(), "element", null)).get(4, TimeUnit.SECONDS);
            } catch (ExecutionException unavailable) {
                if (attempt == 5) throw unavailable;
                Thread.sleep(400);
            }
        }
        throw new AssertionError("Page map did not connect");
    }

    private static CaptureDraft capture(Instrumentation test, Session page, CaptureRequest request) throws Exception {
        var capture = onUi(test, () -> page.bridge().prepare(page.tab(), request, page.view()));
        return capture.get(12, TimeUnit.SECONDS);
    }

    private static void checkMasks(CaptureDraft draft, Bitmap original) {
        CompanionJpeg jpeg = draft.getJpeg();
        assertNotNull(jpeg);
        assertTrue(jpeg.getBytes().length <= 1_048_576 && jpeg.getWidth() <= 1600 && jpeg.getHeight() <= 1600);
        Bitmap decoded = BitmapFactory.decodeByteArray(jpeg.getBytes(), 0, jpeg.getBytes().length);
        assertNotNull(decoded);
        try {
            var categories = EnumSet.noneOf(CompanionMaskReason.class);
            for (CompanionMask mask : jpeg.getRedactions()) {
                categories.add(mask.getReason());
                CompanionRect region = mask.getRect();
                for (int y = (int) region.getTop() + 3; y < (int) region.getBottom() - 3; y++) {
                    for (int x = (int) region.getLeft() + 3; x < (int) region.getRight() - 3; x++) {
                        int pixel = decoded.getPixel(x, y);
                        assertTrue("Mask contains visible pixels for " + mask.getReason(),
                            Color.red(pixel) < 25 && Color.green(pixel) < 25 && Color.blue(pixel) < 25);
                    }
                }
                if (original != null && mask.getReason() == CompanionMaskReason.PASSWORD) {
                    int glyph = 0;
                    int overlaps = 0;
                    // The fixture paints password glyphs red. Sample their actual pixel template
                    // in the compositor frame and match it at the same coordinates in the JPEG.
                    for (int y = (int) region.getTop() + 3; y < (int) region.getBottom() - 3; y++) {
                        for (int x = (int) region.getLeft() + 3; x < (int) region.getRight() - 3; x++) {
                            int before = original.getPixel(x * original.getWidth() / decoded.getWidth(),
                                y * original.getHeight() / decoded.getHeight());
                            if (!glyphInk(before)) continue;
                            glyph++;
                            if (glyphInk(decoded.getPixel(x, y))) overlaps++;
                        }
                    }
                    assertTrue("The baseline did not render the fixture password glyphs", glyph > 10);
                    assertEquals("Password pixel template survived JPEG encoding", 0, overlaps);
                }
            }
            assertEquals(EnumSet.allOf(CompanionMaskReason.class), categories);
        } finally {
            decoded.recycle();
        }
    }

    private static boolean glyphInk(int pixel) {
        return Color.red(pixel) <= 215 && Color.red(pixel) - Color.green(pixel) > 60 &&
            Color.red(pixel) - Color.blue(pixel) > 60;
    }

    private static <T> T onUi(Instrumentation test, Callable<T> work) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        test.runOnMainSync(() -> {
            try { result.complete(work.call()); }
            catch (Throwable failure) { result.completeExceptionally(failure); }
        });
        return result.get(3, TimeUnit.SECONDS);
    }
}
