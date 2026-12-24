// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Activity;
import android.content.Intent;
import android.test.InstrumentationTestCase;
import android.view.inputmethod.EditorInfo;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.UUID;
import kotlin.Unit;
import org.lemma.browser.shell.R;
import org.lemma.browser.shell.companion.CompanionAttachment;
import org.lemma.browser.shell.companion.CompanionPanel;
import org.lemma.browser.shell.companion.CopyQuestion;
import org.lemma.browser.shell.companion.LineComposer;

/** The editor and Send control are real. The recipient collects words in memory. */
@SuppressWarnings("deprecation")
public final class B69VideoQuestionTest extends InstrumentationTestCase {
    public void testPreparedQuestionWaitsForSend() {
        Activity owner = getInstrumentation().startActivitySync(new Intent(
            getInstrumentation().getTargetContext(), LinePartsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            getInstrumentation().runOnMainSync(() -> {
                CompanionPanel.Actions panel = (CompanionPanel.Actions) Proxy.newProxyInstance(
                    CompanionPanel.Actions.class.getClassLoader(), new Class<?>[]{CompanionPanel.Actions.class},
                    (target, method, values) -> method.getReturnType() == boolean.class ? Boolean.FALSE : null);
                CompanionAttachment recipient = new CompanionAttachment(UUID.randomUUID(), 1L, Instant.now().plusSeconds(60));
                ArrayList<String> received = new ArrayList<>();
                LineComposer[] editor = new LineComposer[1];
                editor[0] = new LineComposer(owner, panel, () -> Unit.INSTANCE, attachment -> {
                    assertSame(recipient, attachment);
                    received.add(editor[0].getBar().getEditor().getText().toString());
                    return Unit.INSTANCE;
                }, recipient, "");
                owner.setContentView(editor[0]);
                CopyQuestion draft = new CopyQuestion(() -> true, words -> {
                    editor[0].draft(words, false);
                    return Unit.INSTANCE;
                });
                String question = owner.getString(R.string.line_copy_question, owner.getString(R.string.line_copy_stream));
                assertEquals("This video can’t be saved here: the site streams it in pieces. Is there a copy that may be saved, from its maker or an archive?", question);
                assertTrue(draft.open(question));
                assertEquals(question, editor[0].getBar().getEditor().getText().toString());
                assertTrue(received.isEmpty());
                editor[0].getBar().getEditor().onEditorAction(EditorInfo.IME_ACTION_SEND);
                assertEquals(Collections.singletonList(question), received);
                assertFalse(draft.open(question));
            });
        } finally {
            getInstrumentation().runOnMainSync(owner::finish);
        }
    }
}
