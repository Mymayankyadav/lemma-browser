// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library;

import android.content.Intent;
import junit.framework.Assert;

public final class B33BookmarkPickerFixture {
    public static void verify() {
        for (boolean importing : new boolean[] {true, false}) {
            Intent picker = BookmarksScreenKt.bookmarkDocumentPicker(importing);
            Assert.assertTrue(picker.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false));
            Assert.assertTrue(picker.hasCategory(Intent.CATEGORY_OPENABLE));
            Assert.assertEquals(importing ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT, picker.getAction());
            Assert.assertEquals(importing ? "*/*" : "text/html", picker.getType());
        }
    }
}
