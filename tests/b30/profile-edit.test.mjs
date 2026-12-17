// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const bridge = readFileSync(new URL(
  '../../browser-shell/menu/src/main/assets/lemma-owner-menu/menu_bridge.js', import.meta.url), 'utf8');
const native = `
  globalThis.messages = [];
  globalThis.browser = { runtime: { connectNative(name) {
    return {
      onMessage: { addListener() {} }, onDisconnect: { addListener() {} }, disconnect() {},
      postMessage(message) { messages.push([name, JSON.parse(message)]); }
    };
  } } };
`;

for (const mode of ['open', 'closed']) {
  test(`only a trusted edit marks a profile dirty through shadow DOM (${mode})`, async t => {
    const browser = await fixtureBrowser(t, { '/': `
      <draft-editor></draft-editor><script>
        const host = document.querySelector('draft-editor');
        const editor = document.createElement('input');
        editor.name = 'private-draft';
        host.attachShadow({ mode: '${mode}' }).append(editor);
        window.addEventListener('input', event => {
          window.observed = [event.isTrusted, event.target === host, event.composedPath()[0] === editor];
        });
        editor.focus();
        editor.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true }));
      </script>` }, [native, bridge]);
    await browser.load('/');
    assert.deepEqual(await browser.evaluate('observed'), [false, true, mode === 'open']);
    assert.deepEqual(await browser.evaluate('messages', true), []);
    await browser.command('Input.insertText', { text: 'Keep this draft' });
    assert.deepEqual(await browser.evaluate('observed'), [true, true, mode === 'open']);
    assert.equal(await browser.evaluate('editor.value'), 'Keep this draft');
    assert.deepEqual(await browser.evaluate('messages', true), [['lemma.owner_menu', { type: 'dirty' }]]);
  });
}
