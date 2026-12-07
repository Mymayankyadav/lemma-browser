// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.graphics.Matrix;
import android.os.Bundle;
import android.os.LocaleList;
import android.util.Pair;
import android.view.ViewStructure;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillValue;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Captures the published virtual IDs for a synthetic Android dataset. */
final class FixtureAutofillStructure extends ViewStructure {
    private final Set<Integer> virtualIds;
    private final Bundle extras = new Bundle();
    private AutofillId autofillId;
    private int childCount;

    FixtureAutofillStructure(AutofillId autofillId) {
        this(autofillId, new HashSet<>());
    }

    private FixtureAutofillStructure(AutofillId autofillId, Set<Integer> virtualIds) {
        this.autofillId = autofillId;
        this.virtualIds = virtualIds;
    }

    boolean containsVirtualId(int id) { return virtualIds.contains(id); }

    @Override public void setAutofillId(AutofillId parent, int id) {
        autofillId = parent;
        virtualIds.add(id);
    }

    @Override public ViewStructure newChild(int index) {
        return new FixtureAutofillStructure(autofillId, virtualIds);
    }

    @Override public HtmlInfo.Builder newHtmlInfoBuilder(String tag) {
        return new HtmlInfo.Builder() {
            @Override public HtmlInfo.Builder addAttribute(String name, String value) { return this; }
            @Override public HtmlInfo build() {
                return new HtmlInfo() {
                    @Override public String getTag() { return tag; }
                    @Override public List<Pair<String, String>> getAttributes() { return Collections.emptyList(); }
                };
            }
        };
    }

    @Override public int addChildCount(int count) {
        int start = childCount;
        childCount += count;
        return start;
    }

    @Override public void setChildCount(int count) { childCount = count; }
    @Override public int getChildCount() { return childCount; }
    @Override public AutofillId getAutofillId() { return autofillId; }
    @Override public void setAutofillId(AutofillId id) { autofillId = id; }
    @Override public ViewStructure asyncNewChild(int index) { return newChild(index); }
    @Override public Bundle getExtras() { return extras; }
    @Override public boolean hasExtras() { return !extras.isEmpty(); }
    @Override public CharSequence getHint() { return null; }
    @Override public CharSequence getText() { return null; }
    @Override public int getTextSelectionStart() { return -1; }
    @Override public int getTextSelectionEnd() { return -1; }

    @Override public void asyncCommit() {}
    @Override public void setAccessibilityFocused(boolean value) {}
    @Override public void setActivated(boolean value) {}
    @Override public void setAlpha(float value) {}
    @Override public void setAutofillHints(String[] value) {}
    @Override public void setAutofillOptions(CharSequence[] value) {}
    @Override public void setAutofillType(int value) {}
    @Override public void setAutofillValue(AutofillValue value) {}
    @Override public void setCheckable(boolean value) {}
    @Override public void setChecked(boolean value) {}
    @Override public void setClassName(String value) {}
    @Override public void setClickable(boolean value) {}
    @Override public void setContentDescription(CharSequence value) {}
    @Override public void setContextClickable(boolean value) {}
    @Override public void setDataIsSensitive(boolean value) {}
    @Override public void setDimens(int left, int top, int scrollX, int scrollY, int width, int height) {}
    @Override public void setElevation(float value) {}
    @Override public void setEnabled(boolean value) {}
    @Override public void setFocusable(boolean value) {}
    @Override public void setFocused(boolean value) {}
    @Override public void setHint(CharSequence value) {}
    @Override public void setHtmlInfo(HtmlInfo value) {}
    @Override public void setId(int id, String pkg, String type, String entry) {}
    @Override public void setInputType(int value) {}
    @Override public void setLocaleList(LocaleList value) {}
    @Override public void setLongClickable(boolean value) {}
    @Override public void setOpaque(boolean value) {}
    @Override public void setSelected(boolean value) {}
    @Override public void setText(CharSequence value) {}
    @Override public void setText(CharSequence value, int start, int end) {}
    @Override public void setTextLines(int[] offsets, int[] baselines) {}
    @Override public void setTextStyle(float size, int color, int background, int style) {}
    @Override public void setTransformation(Matrix value) {}
    @Override public void setVisibility(int value) {}
    @Override public void setWebDomain(String value) {}
}
