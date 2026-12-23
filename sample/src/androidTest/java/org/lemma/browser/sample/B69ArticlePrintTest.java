// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.net.Uri;
import java.util.Collections;
import org.lemma.browser.approvals.look.TutorNote;
import android.test.InstrumentationTestCase;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;

import org.json.JSONArray;
import org.json.JSONObject;
import org.lemma.browser.shell.pagetools.ArticlePdf;
import org.lemma.browser.shell.pagetools.PrintArticle;
import org.lemma.browser.shell.pagetools.PrintOptions;
import org.lemma.browser.shell.pagetools.PrintPaper;

/** Read back the owner's actual PDF. A tall synthetic picture needs a separate sheet. */
@SuppressWarnings("deprecation")
@TargetApi(35)
public final class B69ArticlePrintTest extends InstrumentationTestCase {
    public void testOnlyAReadOnlyContentFileCanStandAlone() {
        Uri file = Uri.parse("content://fixture.invalid/limited/3");
        TutorNote note = new TutorNote(Collections.emptyList(), null, file);
        assertTrue(note.getPages().isEmpty());
        assertNull(note.getWords());
        assertEquals(file, note.getFile());
        for (Uri invalid : new Uri[] {null, Uri.parse("file:///private.pdf"), Uri.parse("content:/no-provider")}) {
            try {
                new TutorNote(Collections.emptyList(), null, invalid);
                fail("Missing or non-content file was accepted");
            } catch (IllegalArgumentException expected) {
                // A page-free note must carry a provider-backed file.
            }
        }
    }

    public void testWordsPicturesAndNumberedEndLinks() throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(120, 940, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        try {
            bitmap.eraseColor(Color.RED);
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, image));
        } finally {
            bitmap.recycle();
        }
        JSONArray contents = new JSONArray()
            .put(new JSONObject().put("words", "Three birds returned."))
            .put(new JSONObject().put("jpeg", Base64.encodeToString(image.toByteArray(), Base64.NO_WRAP)));
        JSONArray links = new JSONArray()
            .put(new JSONObject().put("words", "Spring count").put("address", "https://north.example/spring"))
            .put(new JSONObject().put("words", "Autumn count").put("address", "https://south.example/autumn"));
        PrintArticle article = PrintArticle.read(new JSONObject().put("title", "River walk")
            .put("items", contents).put("links", links));
        assertNotNull(article);
        checkPdf(article, PrintPaper.A4, false, false, 1, 595, 842);
        checkPdf(article, PrintPaper.A4, true, false, 2, 595, 842);
        checkPdf(article, PrintPaper.A4, true, true, 3, 595, 842);
        checkPdf(article, PrintPaper.LETTER_ACROSS, false, true, 1, 792, 612);
    }

    private void checkPdf(PrintArticle article, PrintPaper paper, boolean images, boolean links,
                          int expectedPages, int width, int height) throws Exception {
        File file = File.createTempFile("article", ".pdf", getInstrumentation().getTargetContext().getCacheDir());
        try {
            try (FileOutputStream output = new FileOutputStream(file)) {
                new ArticlePdf(new PrintOptions(paper, images, links)).write(article, output);
            }
            StringBuilder words = new StringBuilder();
            boolean red = false;
            try (PdfRenderer pdf = new PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))) {
                assertEquals(expectedPages, pdf.getPageCount());
                for (int i = 0; i < pdf.getPageCount(); ++i) {
                    try (PdfRenderer.Page page = pdf.openPage(i)) {
                        assertEquals(width, page.getWidth());
                        assertEquals(height, page.getHeight());
                        for (var block : page.getTextContents()) words.append(block.getText()).append(' ');
                        Bitmap pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                        try {
                            pixels.eraseColor(Color.WHITE);
                            page.render(pixels, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            int center = pixels.getPixel(width / 2, height / 2);
                            if (Color.red(center) > 220 && Color.blue(center) < 40 && Color.green(center) < 40) {
                                assertEquals(1, i);
                                red = true;
                            }
                        } finally {
                            pixels.recycle();
                        }
                    }
                }
            }
            assertEquals(images, red);
            String expected = "River walk Three birds returned.";
            if (links) expected += " 1. Spring count https://north.example/spring 2. Autumn count https://south.example/autumn";
            // The platform may group a URL and the punctuation into separate blocks.
            assertEquals(expected.replaceAll("\\s+", ""), words.toString().replaceAll("\\s+", ""));
        } finally {
            assertTrue(file.delete());
        }
    }
}
