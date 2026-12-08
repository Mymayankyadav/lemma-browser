// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import kotlin.Unit;

public final class B33DownloadTestHooks {
    public static void enqueueFailedPdf(DownloadController controller, String address, String title) {
        controller.enqueuePagePdf(address, title, new InputStream() {
            @Override public int read() throws IOException { throw new IOException("Synthetic PDF read failure"); }
        }, result -> Unit.INSTANCE);
    }

    public static Uri legacyUri(Context context, String id, File file, String mime) throws IOException {
        return CameraCaptureProvider.Companion.downloadUri(context, id, file, mime, LegacyDownloadFile.identity(file));
    }
}
