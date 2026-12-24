// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import kotlin.Unit;
import org.lemma.browser.approvals.look.AppFile;
import org.lemma.browser.approvals.look.LineSheet;
import org.lemma.browser.shell.features.FileChoices;
import org.lemma.browser.shell.features.FileRules;
import org.lemma.browser.shell.features.ScannedPaper;

@SuppressWarnings("deprecation")
public final class B69FileChoiceTest extends InstrumentationTestCase {
    public void testPdfFirstAndCancelGivesNothing() {
        Activity owner = getInstrumentation().startActivitySync(new Intent(
            getInstrumentation().getTargetContext(), LinePartsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        int[] actions = {0, 0};
        AppFile picture = new AppFile(Uri.parse("content://fixture.invalid/one"), "board.jpg", "image/jpeg", 730000);
        AppFile pdf = new AppFile(Uri.parse("content://fixture.invalid/two"), "notes.pdf", "application/pdf", 1200000);
        try {
            getInstrumentation().runOnMainSync(() -> {
                FileChoices choices = new FileChoices(owner, "river.example",
                    new FileRules(Collections.singletonList("application/pdf"), 5000000L), Arrays.asList(picture, pdf),
                    () -> { fail("Unexpected picker"); return Unit.INSTANCE; },
                    () -> { fail("Unexpected scan"); return Unit.INSTANCE; }, null,
                    file -> { actions[0]++; return Unit.INSTANCE; },
                    () -> { actions[1]++; return Unit.INSTANCE; });
                LineSheet sheet = choices.sheet();
                sheet.show();
                try {
                    List<TextView> labels = new ArrayList<>();
                    collect(sheet.getWindow().getDecorView(), labels);
                    TextView fit = find(labels, "notes.pdf");
                    TextView wrong = find(labels, "board.jpg");
                    assertTrue(labels.indexOf(fit) < labels.indexOf(wrong));
                    assertTrue(row(fit).isSelected());
                    assertFalse(row(wrong).isEnabled());
                    assertFalse(row(wrong).performClick());
                    find(labels, "A PDF, at most 5 MB. That is what the page says.");
                    find(labels, "A picture, they want a PDF");
                    View cancel = find(labels, owner.getString(android.R.string.cancel));
                    while (!cancel.isClickable()) cancel = (View) cancel.getParent();
                    assertTrue(cancel.performClick());
                    assertEquals(1, actions[1]);
                    assertEquals(0, actions[0]);
                } finally {
                    sheet.dismiss();
                }
            });
        } finally {
            getInstrumentation().runOnMainSync(owner::finish);
        }
    }

    private static View row(View label) {
        return (View) label.getParent().getParent();
    }

    private static TextView find(List<TextView> labels, String text) {
        for (TextView label : labels) if (text.contentEquals(label.getText())) return label;
        throw new AssertionError("Missing " + text);
    }

    private static void collect(View view, List<TextView> labels) {
        if (view instanceof TextView) labels.add((TextView) view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); ++i) collect(group.getChildAt(i), labels);
        }
    }

    public void testTenCameraPicturesMakeOnePdfAndElevenAreRefused() throws Exception {
        File folder = getInstrumentation().getTargetContext().getCacheDir();
        File photo = File.createTempFile("paper", ".jpg", folder);
        File pdf = File.createTempFile("pages", ".pdf", folder);
        try {
            Bitmap image = Bitmap.createBitmap(80, 120, Bitmap.Config.ARGB_8888);
            image.eraseColor(Color.WHITE);
            try (FileOutputStream out = new FileOutputStream(photo)) {
                assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 75, out));
            } finally {
                image.recycle();
            }
            try (FileOutputStream out = new FileOutputStream(pdf)) {
                ScannedPaper.INSTANCE.write(Collections.nCopies(10, photo), out);
            }
            try (PdfRenderer pages = new PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY))) {
                assertEquals(10, pages.getPageCount());
            }
            try (FileOutputStream out = new FileOutputStream(pdf)) {
                try {
                    ScannedPaper.INSTANCE.write(Collections.nCopies(11, photo), out);
                    fail("An eleventh page was accepted");
                } catch (IllegalArgumentException expected) {
                    assertEquals(0L, pdf.length());
                }
            }
        } finally {
            photo.delete();
            pdf.delete();
        }
    }
}
