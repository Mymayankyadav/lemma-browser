// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { AudibilityWatch } from '../../browser-shell/siteinfo/src/main/assets/lemma-site-data/audibility.sys.mjs';
import vm from 'node:vm';
import { installClipboardAttribution } from '../../browser-shell/siteinfo/src/main/assets/lemma-site-data/clipboard-attribution.sys.mjs';

function fixture() {
  const sent = [];
  let complete;
  const response = new Promise(resolve => { complete = resolve; });
  const prototype = { sendRequestForResult(message) { assert.equal(this, dispatcher); sent.push(message); return response; } };
  const dispatcher = Object.create(prototype);
  const principal = { isContentPrincipal: true, originNoSuffix: 'https://fixture.test',
    URI: { schemeIs: scheme => scheme === 'https' }, equals(other) { return this === other; } };
  const browsing = { children: [] };
  browsing.top = browsing;
  const context = { browsingContext: browsing, isCurrentGlobal: true, isActiveInTab: true, documentPrincipal: principal };
  browsing.currentWindowContext = context;
  browsing.currentWindowGlobal = context;
  browsing.topChromeWindow = { browser: { browsingContext: browsing }, WindowEventDispatcher: dispatcher };
  const clipboard = { confirmUserPaste(requester) {
    assert.equal(this, clipboard);
    return requester.browsingContext.topChromeWindow.WindowEventDispatcher.sendRequestForResult({
      type: 'GeckoView:ClipboardPermissionRequest', screenPoint: { x: 13, y: 21 },
    });
  } };
  const original = clipboard.confirmUserPaste;
  const uninstall = installClipboardAttribution(clipboard, () => ({ ok: false }));
  return { sent, complete, dispatcher, browsing, context, clipboard, principal, original, uninstall };
}

test('only the trusted current top document gains a URI; native policy still decides and dispatcher is immediately restored', async () => {
  const f = fixture();
  const result = f.clipboard.confirmUserPaste(f.context);
  assert.deepEqual(f.sent, [{ type: 'GeckoView:ClipboardPermissionRequest', uri: 'https://fixture.test', screenPoint: { x: 13, y: 21 } }]);
  assert.equal(Object.hasOwn(f.dispatcher, 'sendRequestForResult'), false);
  f.complete({ ok: true });
  assert.deepEqual(await result, { ok: true });
  f.uninstall();
  assert.equal(f.clipboard.confirmUserPaste, f.original);
});

test('embedded, stale, background, non-content and mismatched session requesters stay on native Paste', async () => {
  for (const alter of [
    f => { f.browsing.top = {}; },
    f => { f.browsing.currentWindowContext = {}; },
    f => { f.context.isCurrentGlobal = false; },
    f => { f.context.isActiveInTab = false; },
    f => { f.principal.isContentPrincipal = false; },
    f => { f.browsing.topChromeWindow.browser.browsingContext = {}; },
  ]) {
    const f = fixture(); alter(f);
    const result = f.clipboard.confirmUserPaste(f.context);
    assert.equal(f.sent[0].uri, undefined);
    f.complete({ ok: true }); await result;
  }
});

test('same-principal frames cannot inherit an automatic top-level decision through Gecko request coalescing', async () => {
  const f = fixture();
  f.browsing.children.push({ children: [], currentWindowGlobal: { documentPrincipal: f.principal } });
  const result = f.clipboard.confirmUserPaste(f.context);
  assert.equal(f.sent[0].uri, undefined);
  f.complete({ ok: true }); await result;
});

test('navigation, backgrounding or a same-principal frame appearing before resolution cancels an attributed approval', async () => {
  for (const alter of [
    f => { f.browsing.currentWindowGlobal = {}; },
    f => { f.context.isActiveInTab = false; },
    f => { f.browsing.children.push({ children: [], currentWindowGlobal: { documentPrincipal: f.principal } }); },
  ]) {
    const f = fixture();
    const result = f.clipboard.confirmUserPaste(f.context);
    alter(f); f.complete({ ok: true });
    assert.deepEqual(await result, { ok: false });
  }
});

test('an existing dispatcher descriptor is preserved and synchronous engine errors cannot leave a hook behind', () => {
  const f = fixture();
  f.uninstall();
  const send = () => { throw new Error('fixture engine failure'); };
  Object.defineProperty(f.dispatcher, 'sendRequestForResult', { value: send, enumerable: true, configurable: true, writable: false });
  const before = Object.getOwnPropertyDescriptor(f.dispatcher, 'sendRequestForResult');
  installClipboardAttribution(f.clipboard, () => ({ ok: false }));
  assert.throws(() => f.clipboard.confirmUserPaste(f.context), /fixture engine failure/);
  assert.deepEqual(Object.getOwnPropertyDescriptor(f.dispatcher, 'sendRequestForResult'), before);
});

test('the parent API initializes exactly one engine hook and removes it when the extension shuts down', async () => {
  const f = fixture();
  f.uninstall();
  const context = vm.createContext({ ExtensionAPI: class {},
    ExtensionCommon: { EventManager: class { api() { return {}; } } },
    ChromeUtils: {
      registerWindowActor() {}, unregisterWindowActor() {},
      importESModule(url) {
        if (url === 'resource://android/assets/lemma-site-data/audibility.sys.mjs') return { AudibilityWatch };
        if (url === 'resource://android/assets/lemma-site-data/clipboard-attribution.sys.mjs') return { installClipboardAttribution };
        if (url.endsWith('/GeckoViewClipboardPermission.sys.mjs')) return { GeckoViewClipboardPermission: f.clipboard };
        if (url.endsWith('/PromptUtils.sys.mjs')) return { PromptUtils: { objectToPropBag: value => value } };
        throw new Error(`Unexpected import ${url}`);
      },
    },
  });
  vm.runInContext(readFileSync(new URL('../../browser-shell/siteinfo/src/main/assets/lemma-site-data/site-data-api.js', import.meta.url), 'utf8'), context);
  const extension = new context.lemmaSiteData();
  extension.extension = { rootURI: { resolve: file => `jar:file:///android/fixture.apk!/assets/lemma-site-data/${file}` } };
  const api = extension.getAPI().lemmaSiteData;
  await api.initialize();
  const installed = f.clipboard.confirmUserPaste;
  assert.notEqual(installed, f.original);
  await api.initialize();
  assert.equal(f.clipboard.confirmUserPaste, installed);
  extension.onShutdown();
  assert.equal(f.clipboard.confirmUserPaste, f.original);
});
