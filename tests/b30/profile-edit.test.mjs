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

test('an edit in a frame without an address of its own marks the profile dirty and can post nothing else', async t => {
  const manifest = JSON.parse(readFileSync(new URL(
    '../../browser-shell/menu/src/main/assets/lemma-owner-menu/manifest.json', import.meta.url), 'utf8'));
  const entry = manifest.content_scripts.find(script => script.js.includes('menu_bridge.js'));
  assert.equal(entry.all_frames && entry.match_about_blank, true);
  const reporting = native.replace('messages.push([name, JSON.parse(message)]);',
    "window.top.postMessage([location.href, name, JSON.parse(message)], '*');");
  const browser = await fixtureBrowser(t, { '/': `<script>
      window.reports = [];
      addEventListener('message', event => reports.push(event.data));
    </script><iframe srcdoc="<textarea autofocus></textarea>"></iframe>` },
  [reporting, bridge, "if (window !== window.top) window.top.postMessage(['posts', typeof lemmaOwnerMenuPost], '*');"]);
  await browser.load('/');
  await browser.evaluate("frames[0].focus(), frames[0].document.querySelector('textarea').focus()");
  await browser.command('Input.insertText', { text: 'Keep this draft' });
  assert.equal(await browser.evaluate("frames[0].document.querySelector('textarea').value"), 'Keep this draft');
  assert.deepEqual(await browser.evaluate('reports'), [
    ['posts', 'undefined'], ['about:srcdoc', 'lemma.owner_menu', { type: 'dirty' }],
  ]);
});
