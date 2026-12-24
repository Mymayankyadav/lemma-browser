// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.StepOutcome
import java.net.URI

/** B48 Part C. The existing enterOnlySearch case covers Enter and the resulting navigation. */
internal object B48KeysFixture {
    @JvmStatic
    fun lateSensitivity(activity: MainActivity, test: Instrumentation) {
        B48HardSitesFixture.FramePage(8766, """
            <!doctype html><title>Focused editor</title><meta name="viewport" content="width=device-width, initial-scale=1">
            <button type="button">Focus editor</button><input aria-label="Shelf" autocomplete="off">
            <p id="status">Ready</p>
            <script>
              const field = document.querySelector('input');
              const line = document.querySelector('#status');
              document.querySelector('button').onclick = () => field.focus();
              field.onfocus = () => line.textContent = 'Plain editor focused';
              let edits = 0;
              function report() {
                line.textContent = 'Reclassified with ' + field.value.length + ' characters and ' + edits + ' edits';
              }
              field.oninput = () => { edits++; report(); };
              field.onbeforeinput = event => {
                if (!event.isTrusted || event.inputType !== 'insertText') return;
                field.autocomplete = 'one-time-code';
                setTimeout(report, 0);
              };
            </script>
        """.trimIndent()).use {
            B48HardSitesFixture.Seat(activity, test, URI("http://127.0.0.1:8766/late"), setOf(8766)).use { seat ->
                seat.start()
                seat.at("focus a plain editor before it changes classification")
                seat.applied(DriveStep.Click(seat.ref(seat.awaitText("Ready"), "Focus editor")))
                seat.awaitText("Plain editor focused")
                seat.at("the trusted beforeinput handler changes the recipient to a one-time-code field")
                val result = seat.run(DriveStep.TypeFocused("Science")).single()
                seat.expect(result.outcome == StepOutcome.YOUR_TURN && result.code == "secure_field") {
                    "expected secure_field handoff, got ${result.outcome} (${result.code})"
                }
                seat.awaitText("Reclassified with 0 characters and 0 edits")
            }
        }
    }

    @JvmStatic
    fun dialogAndFocus(activity: MainActivity, test: Instrumentation) {
        B48HardSitesFixture.FramePage(8766, page).use {
            B48HardSitesFixture.Seat(activity, test, URI("http://127.0.0.1:8766/keys"), setOf(8766)).use { seat ->
                seat.start()
                seat.at("open the dialog with its own focused button")
                val ready = seat.awaitText("Ready for keys")
                seat.applied(DriveStep.Click(seat.ref(ready, "Show details")))
                seat.awaitText("Dialog open")

                seat.at("a native Escape closes the dialog and returns focus to the opener")
                seat.applied(DriveStep.Key(DriveKey.ESCAPE))
                seat.awaitText("Dismissed with Escape")

                seat.at("a native Tab moves focus from the opener to the password field")
                seat.applied(DriveStep.Key(DriveKey.TAB))
                seat.awaitText("Tab reached the protected field")

                seat.at("focused typing into the password field is blocked before any edit")
                val result = seat.run(DriveStep.TypeFocused("fixture text")).single()
                seat.expect(result.outcome == StepOutcome.BLOCKED && result.code == "secure_field") {
                    "expected a secure_field refusal, got ${result.outcome} (${result.code})"
                }
                val after = seat.read() ?: seat.fail("missing map after focused typing")
                seat.expect(seat.hasText(after, "Tab reached the protected field")) { "the field received input" }
            }
        }
    }

    // Native Tab traversal is the only route to the field. The page reports events without exposing a field value.
    private val page = """
        <!doctype html><html lang="en"><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Keyboard fixture</title>
        <style>body, button, input { font: 18px system-ui } button, input { padding: 12px }</style>
        <button id="show" type="button">Show details</button>
        <input id="secret" type="password" aria-label="Password" autocomplete="off">
        <p id="status">Ready for keys</p>
        <dialog><p>Dialog open</p><button type="button" autofocus>Close details</button></dialog>
        <script>
          const show = document.querySelector('#show');
          const dialog = document.querySelector('dialog');
          const closeButton = dialog.querySelector('button');
          const secret = document.querySelector('#secret');
          const statusLine = document.querySelector('#status');
          let tabPressed = false;
          show.onclick = () => { show.focus(); dialog.showModal(); };
          closeButton.onkeydown = event => {
            if (event.isTrusted && event.key === 'Escape') {
              dialog.close();
              if (!dialog.open && document.activeElement === show) statusLine.textContent = 'Dismissed with Escape';
            }
          };
          show.onkeydown = event => { tabPressed = event.isTrusted && event.key === 'Tab' && !event.shiftKey; };
          secret.onfocus = () => {
            if (tabPressed && document.activeElement === secret) statusLine.textContent = 'Tab reached the protected field';
          };
          secret.onbeforeinput = secret.oninput = () => { statusLine.textContent = 'Unexpected edit'; };
        </script></html>
    """.trimIndent()
}
