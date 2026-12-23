// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import test from 'node:test';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';

function documentPort() {
  const filename = 'browser-shell/pagetools/reader/source-port.js';
  const script = readFileSync(filename, 'utf8');
  const location = new URL('https://book.example/a');
  const window = {};
  window.top = window;
  const styles = [];
  const document = {
    createElement(kind) {
      assert.equal(kind, 'style');
      return {remove() { styles.splice(styles.indexOf(this), 1); }};
    },
    head: {appendChild(style) { styles.push(style); }},
  };
  let accept;
  const native = {
    disconnect() {},
    postMessage() { assert.fail('a document style must not return page content'); },
    onMessage: {addListener(handle) { accept = handle; }},
  };
  const port = vm.runInNewContext(script + '\nreaderSourcePort(native)', {native, window, location, document}, {filename});
  port.onMessage.addListener(() => assert.fail('unexpected forwarded style command'));
  const apply = (tone, wider, url = location.href) => accept({action:'pageStyle', tone, wider, url});
  return {styles, apply, window, close:port.disconnect};
}

test('Theme changes replace one local sheet and original restores the document', () => {
  const page = documentPort();
  page.apply('PAPER', true);
  assert.equal(page.styles.length, 1);
  const paper = page.styles[0].textContent;
  for (const word of ['#F6EEDC','#3B3222','line-height:1.7']) assert.ok(paper.includes(word));
  assert.doesNotMatch(paper, /filter:|background-image:|opacity:|src:/);
  const first = page.styles[0];
  page.apply('DARK', false);
  assert.equal(page.styles.length, 1);
  assert.notEqual(page.styles[0], first);
  const dark = page.styles[0].textContent;
  for (const word of ['#15191B','#E6E9E7','#9DB8FF']) assert.ok(dark.includes(word));
  assert.doesNotMatch(dark, /line-height/);
  page.apply('ORIGINAL', false);
  assert.deepEqual(page.styles, []);
});

test('Only the bound top-level address can change colours. Closing retires the sheet and callback', () => {
  const page = documentPort();
  page.apply('DARK', true, 'https://other.example/a');
  page.apply('red;}p{color:pink', false);
  page.apply('DARK', 'true');
  page.window.top = {};
  page.apply('PAPER', false);
  assert.equal(page.styles.length, 0);
  page.window.top = page.window;
  page.apply('ORIGINAL', true);
  assert.equal(page.styles.length, 1);
  assert.doesNotMatch(page.styles[0].textContent, /background-color/);
  page.close();
  page.apply('DARK', false);
  assert.equal(page.styles.length, 0);
});
