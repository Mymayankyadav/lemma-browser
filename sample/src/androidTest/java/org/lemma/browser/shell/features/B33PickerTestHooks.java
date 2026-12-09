// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import kotlin.Unit;

public final class B33PickerTestHooks {
    public static void pick(Activity activity, Intent picker, BiConsumer<Boolean, List<Uri>> done) {
        BrowserSystemActivity.Companion.pick(activity, picker, (accepted, files) -> {
            done.accept(accepted, new ArrayList<>(files));
            return Unit.INSTANCE;
        });
    }

    public static void document(Activity activity, Intent picker, BiConsumer<Uri, AutoCloseable> done) {
        BrowserSystemActivity.Companion.pickDocument(activity, picker, selection -> {
            done.accept(selection == null ? null : selection.getUri(), selection);
            return Unit.INSTANCE;
        });
    }
}
