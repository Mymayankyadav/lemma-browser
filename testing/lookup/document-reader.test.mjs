// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { browserAvailable, evaluateFixture } from '../chromium-fixture.mjs';

const sourceUrl = new URL('../../lookups/src/document-reader/assets/lemma-guard/document-reader.js', import.meta.url);
const site = 'https://catalogue.test';


async function readFixture(filename, configuration, prepare = '') {
  const [fixture, production] = await Promise.all([
    readFile(new URL('./fixtures/' + filename, import.meta.url), 'utf8'),
    readFile(sourceUrl, 'utf8'),
  ]);
  const expression = `new Promise(resolve => {
    document.open();
    document.write(${JSON.stringify(fixture)});
    document.close();
    ${prepare}
    const location = new URL('${site}/fixture');
    const browser = { runtime: {
      async sendNativeMessage(app, message) {
        if (app !== 'lemma_reader') throw new Error('Unexpected native app');
        if (message.type === 'ready') return ${JSON.stringify({ type: 'read', ...configuration })};
        resolve(message);
      }
    }};
    ${production}
  })`;
  return evaluateFixture(expression);
}

test('the shipped DOM reader waits for the catalogue and extracts link candidates without following them',
  { skip: !browserAvailable && 'Chromium or Node WebSocket support is unavailable' }, async () => {
    const result = await readFixture('catalogue.html', {
      readySelector: '#ready', timeoutMs: 1000, rowSelector: '.book', maxRows: 5,
      fields: [
        { name: 'name', selector: '.name', kind: 'text', maxLength: 50 },
        ...['details', 'cart', 'delete', 'external', 'script-link'].map(name =>
          ({ name, selector: '.' + name, kind: 'link' })),
      ],
    }, 'setTimeout(() => { document.querySelector("main").id = "ready"; }, 30);');
    assert.deepEqual(result, { type: 'result', rows: [{
      name: 'Paper handbook',
      details: site + '/catalogue/book-5',
      cart: site + '/cart/add?id=5',
      delete: site + '/catalogue/book-5?delete=true',
    }] });
  });

test('public readability extracts article text and filters chrome, forms and hidden nodes',
  { skip: !browserAvailable && 'Chromium or Node WebSocket support is unavailable' }, async () => {
    const result = await readFixture('public-article.html', { publicReadability: true, timeoutMs: 1000 });
    assert.deepEqual(result, {
      type: 'result', rows: [], publicText: 'Reading room The catalogue is available on weekdays.',
    });
  });

test('a missing readiness indicator ends with a timeout and releases no document data',
  { skip: !browserAvailable && 'Chromium or Node WebSocket support is unavailable' }, async () => {
    const result = await readFixture('public-article.html', {
      publicReadability: true, readySelector: '#never-present', timeoutMs: 50,
    });
    assert.deepEqual(result, { type: 'failed' });
  });
