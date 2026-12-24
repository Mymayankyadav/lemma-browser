// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js'].map(path =>
  readFile(new URL(path, root), 'utf8')));

async function fixture(t) {
  const form = '<form id="letter"><label>Message<textarea id="words">Draft</textarea></label>' +
    '<button id="send" type="submit">Send</button></form>';
  return fixtureBrowser(t, {
    '/': '<!doctype html>' + form,
    '/password': '<!doctype html><input type="password" value="PrivateCredential">' + form,
    '/frame': '<!doctype html><iframe sandbox srcdoc="hidden"></iframe>' + form,
    '/several': '<!doctype html>' + form.replace('</form>', '<textarea></textarea></form>'),
  }, scriptsWithShadowSupport());
}

test('the local picture proof requires this exact credential-free read and a pixel check', async t => {
  const browser = await fixture(t);
  for (const page of ['/', '/password', '/frame']) {
    await browser.load(page);
    const observed = await browser.evaluate(`(async () => {
      const map = await lemmaPageMap.read({ scope: 'viewport', screenshotMarks: true });
      const initial = lemmaPageMap.validateRead(map.id, true);
      const paint = lemmaPageMap.screenshotMask(undefined, map.id);
      const validated = lemmaPageMap.validateRead(map.id, true);
      const other = await lemmaPageMap.read({ scope: 'viewport', screenshotMarks: true });
      return { outward: 'localPicture' in map, before: initial?.localPicture === true,
          paint: !!paint, valid: validated?.localPicture === true,
          wrong: lemmaPageMap.validateRead(other.id, true)?.localPicture === true };
    })()`, true);
    assert.equal(observed.outward, false);
    assert.equal(observed.before, false);
    assert.equal(observed.wrong, false);
    assert.equal(observed.valid, page === '/', page);
    if (page === '/') assert.equal(observed.paint, true);
  }
});

test('Owner cursor uses the verified same-document field, never writes, clicks or submits', async t => {
  const browser = await fixture(t);
  for (const [page, change, allowed] of [
    ['/', '', true],
    ['/several', '', false],
    ['/', 'words.readOnly=true', false],
    ['/', 'words.hidden=true', false],
    ['/', 'words.autocomplete="one-time-code"', false],
    ['/', 'words.name="password"', false],
    ['/', 'words.replaceWith(words.cloneNode(true))', false],
    ['/', 'send.replaceWith(send.cloneNode(true))', false],
    ['/', 'letter.replaceWith(letter.cloneNode(true))', false],
    ['/', 'history.replaceState(null, "", "/elsewhere")', false],
    ['/', 'letter.append(document.createElement("textarea"))', false],
  ]) {
    await browser.load(page);
    const state = await browser.evaluate(`(async () => {
      const words = document.getElementById('words');
      const send = document.getElementById('send');
      const letter = document.getElementById('letter');
      const actions = [];
      for (const name of ['input','change','click','submit']) {
        document.addEventListener(name, event => { event.preventDefault(); actions.push(name); }, true);
      }
      const map = await lemmaPageMap.read({scope:'viewport'});
      const ref = map.elements.find(item => item.role === 'button').ref;
      ${change};
      const focused = lemmaPageMap.focusOwnerMessage(map.id, ref);
      return { focused, current: document.activeElement === words, value: words.value, actions };
    })()`, true);
    assert.deepEqual(state, {focused:allowed, current:allowed, value:'Draft', actions:[]}, change || page);
  }
});

test('twenty order pages expose only the visible receipt fields actually present', async t => {
  const pages = {};
  const cases = [];
  for (let id = 0; id < 20; id++) {
    const parts = [];
    const expected = {};
    if (id % 2) {
      expected.shop = 'Shop ' + id;
      parts.push('<span>Merchant: Shop ' + id + '</span>');
    }
    if (id % 3) {
      expected.order = 'TEST-' + id;
      parts.push('<div><b>Order number</b><span>TEST-' + id + '</span></div>');
    }
    if (id % 4) {
      expected.arrival = '2026-12-26';
      parts.push('<div>Arrives: 2026-12-26</div>');
    }
    parts.push('<div hidden>Order number: SECRET-98</div>',
      '<input type="password" value="IgnorePassword"><textarea>Shop: Not a shop</textarea>',
      '<button>Arrives: 2027-01-01</button>',
      '<div role="textbox" aria-label="Card number">Order number: 9999</div>',
      '<div autocomplete="cc-name"><span>Shop: Private</span></div>');
    const path = '/order-' + id;
    pages[path] = '<!doctype html><title>Order</title><main>' + parts.join('') + '</main>';
    cases.push({path, expected});
  }
  const browser = await fixtureBrowser(t, pages, scriptsWithShadowSupport());
  for (const {path, expected} of cases) {
    await browser.load(path);
    assert.deepEqual(await browser.evaluate('lemmaPageMap.ownerOrder()', true), expected, path);
  }
});

test('a receipt label cannot turn a card, password echo or sensitive widget into an order field', async t => {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html><div>Order number: 4111111111111111</div>' +
      '<div>Shop: SensitiveShop</div><input type="password" value="SensitiveShop">' +
      '<div id="cc-number"><span>Arrives: 2026-12-26</span></div>',
  }, scriptsWithShadowSupport());
  await browser.load('/');
  assert.deepEqual(await browser.evaluate('lemmaPageMap.ownerOrder()', true), {});
});

function scriptsWithShadowSupport() {
  return ['const browser = {dom:{openOrClosedShadowRoot(){return null;}}};', ...scripts];
}
