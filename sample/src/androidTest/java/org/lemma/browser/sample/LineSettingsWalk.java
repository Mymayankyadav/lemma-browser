// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Activity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import kotlin.Unit;
import org.lemma.browser.shell.settings.*;

/** Use the real settings catalog without exposing its Kotlin internals to the app. */
final class LineSettingsWalk {
    static String verify(Activity activity, BrowserSettingsHost host) {
        BrowserPreferences preferences = BrowserPreferences.from(activity);
        SettingsEditors editors = new SettingsEditors(activity, preferences, host.getSiteSettings(),
            (title, undo) -> Unit.INSTANCE, title -> Unit.INSTANCE);
        List<SettingGroup> catalog = new BrowserSettingsCatalog(activity, preferences, host, editors,
            host::getSafeBrowsing).groups();
        LineSettingsIndex index = LineSettingSectionsKt.lineSettingsIndex(activity, catalog);
        List<SettingRow> original = new ArrayList<>();
        for (SettingGroup group : catalog) original.addAll(group.getRows());
        Set<SettingRow> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (LineSettingsIndex.Group group : index.getGroups()) {
            for (LineSettingsIndex.Item item : group.getItems()) {
                if (!seen.add(item.getRow())) return "duplicate " + item.getTitle();
                if (!original.contains(item.getRow())) return "unexpected " + item.getTitle();
            }
        }
        if (seen.isEmpty()) return "empty settings";
        for (SettingRow row : original) {
            if (!seen.contains(row)) return "missing " + row.getTitle();
            int count = 0;
            for (LineSettingsIndex.Group group : index.find(row.getTitle())) {
                for (LineSettingsIndex.Item item : group.getItems()) {
                    if (item.getRow() == row) count++;
                }
            }
            if (count != 1) return "search results for " + row.getTitle() + " = " + count;
        }
        return seen.size() == original.size() ? null : "catalog size mismatch";
    }

    private LineSettingsWalk() {}
}
