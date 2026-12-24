// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.lemma.browser.shell.ManualTabView;
import org.lemma.browser.shell.ManualTabs;
import org.lemma.browser.shell.pagetools.PageTools;

/** Prepare real, stored Personal rows without navigating the fixture to those pages. */
final class B69ReadingTray {
    private final ManualTabView view;
    private final ManualTabs tabs;

    B69ReadingTray(ManualTabView view) throws Exception {
        this.view = view;
        var model = ManualTabView.class.getDeclaredField("tabs");
        model.setAccessible(true);
        tabs = (ManualTabs) model.get(view);
    }

    List<String> open() {
        var ids = new ArrayList<String>();
        for (var tab : tabs.getSnapshot().getTabs()) ids.add(tab.getId());
        return ids;
    }

    Map<?, ?> live() throws Exception {
        var pages = ManualTabView.class.getDeclaredField("activePages");
        pages.setAccessible(true);
        return new HashMap<>((Map<?, ?>) pages.get(view));
    }

    int mentions(String word) throws Exception {
        var tools = ManualTabView.class.getDeclaredField("pageTools");
        tools.setAccessible(true);
        return ((PageTools) tools.get(view)).loadedMentions(tabs.getSnapshot().getSelected(), word);
    }

    List<String> store(String group, List<String> addresses) throws Exception {
        var original = open();
        var selected = tabs.getSnapshot().getSelected();
        tabs.openAddresses(addresses);
        var added = open();
        added.removeAll(original);
        tabs.addToGroup(added, group);
        tabs.select(selected);
        if (!tabs.putAway(new HashSet<>(added), group)) throw new AssertionError("Could not store group");
        refresh();
        return added;
    }

    void look(String id) throws Exception {
        tabs.select(id);
        refresh();
    }

    private void refresh() throws Exception {
        var sync = ManualTabView.class.getDeclaredMethod("syncViews");
        sync.setAccessible(true);
        sync.invoke(view);
    }
}
