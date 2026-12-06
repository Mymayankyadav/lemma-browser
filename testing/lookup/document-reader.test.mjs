// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { browserAvailable, evaluateFixture } from '../chromium-fixture.mjs';
import { bridge } from '../guard/test-bridge.mjs';

const sourceUrl = new URL('../../lookups/src/document-reader/assets/lemma-guard/document-reader.js', import.meta.url);
const manifestUrl = new URL('../../guard-extension/guard/src/main/assets/lemma-guard/manifest.json', import.meta.url);
const site = 'https://catalogue.test';
let results;

async function readFixtures() {
  const [manifest, catalogue, article, production] = await Promise.all([
    readFile(manifestUrl, 'utf8').then(JSON.parse),
    readFile(new URL('./fixtures/catalogue.html', import.meta.url), 'utf8'),
    readFile(new URL('./fixtures/public-article.html', import.meta.url), 'utf8'),
    readFile(sourceUrl, 'utf8'),
  ]);
  const reader = manifest.content_scripts.find(script => script.js.includes('document-reader.js'));
  assert.equal(reader.run_at, 'document_start');
  const guard = bridge(() => assert.fail('A lookup cannot enter Drive'));
  const documentUrl = site + '/fixture';
  await guard.configure('read-document', { document: documentUrl });
  assert.deepEqual(await guard.request({
    url: documentUrl, method: 'GET', type: 'main_frame', tabId: 1, requestId: 'stream',
  }), { cancel: false });
  const { responseHeaders } = guard.headers({
    requestId: 'stream', statusCode: 200, responseHeaders: [{ name: 'Content-Type', value: 'text/html; charset=utf-8' }],
  });
  const csp = responseHeaders.find(header => header.name === 'Content-Security-Policy').value;
  const head = '<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="' +
    csp.replaceAll('"', '&quot;') + '">';
  const longLink = '/catalogue/' + 'a'.repeat(2048 - site.length - '/catalogue/'.length);
  const linkFields = Array.from({ length: 8 }, (_, index) =>
    ({ name: 'link_' + index, selector: '.link-' + index, kind: 'link' }));
  const fullRow = '<article>' + linkFields.map(({ selector }) =>
    '<a class="' + selector.slice(1) + '" href="' + longLink + '">Read</a>').join('') + '</article>';
  const cases = [
    {
      first: head + '<script>document.documentElement.dataset.scriptRan = "yes"</script>',
      rest: catalogue.slice(catalogue.indexOf('<main')).replace('<main>', '<main id="ready">'),
      config: {
        readySelector: '#ready', timeoutMs: 1000, rowSelector: '.book', maxRows: 5,
        fields: [
          { name: 'name', selector: '.name', kind: 'text', maxLength: 50 },
          ...['details', 'cart', 'delete', 'external', 'script-link'].map(name =>
            ({ name, selector: '.' + name, kind: 'link' })),
        ],
      },
    },
    { first: article, config: { publicReadability: true, timeoutMs: 1000 } },
    { first: article, config: { publicReadability: true, readySelector: '#never-present', timeoutMs: 50 } },
    { repeatedRow: fullRow,
      config: { rowSelector: 'article', fields: linkFields, maxRows: 20, timeoutMs: 1000 } },
    {
      first: article.replace('<main>', '<article hidden>Print preview</article><main>'),
      config: { publicReadability: true, timeoutMs: 1000 },
    },
  ];
  // Feed HTML to the same parser in two chunks. Only the fixture harness can deliver
  // the second chunk; the page's inline script remains subject to the guard's CSP.
  return evaluateFixture(`(async () => {
    const read = fixture => new Promise(resolve => {
      document.open();
      const html = fixture.repeatedRow
        ? '<main>' + fixture.repeatedRow.repeat(fixture.config.maxRows) + '</main>'
        : fixture.first;
      document.write(html);
      if (!fixture.rest) document.close();
      const location = new URL(${JSON.stringify(documentUrl)});
      const browser = { runtime: { async sendNativeMessage(app, message) {
        if (app !== 'lemma_reader') throw new Error('Unexpected native app');
        if (message.type === 'ready') {
          if (fixture.rest) {
            if (document.readyState !== 'loading' || document.querySelector('#ready')) {
              resolve({ type: 'started-too-late' });
              return;
            }
            setTimeout(() => {
              document.write(fixture.rest);
              document.close();
            }, 30);
          }
          return { type: 'read', ...fixture.config };
        }
        resolve(document.documentElement.dataset.scriptRan ? { type: 'page-script-ran' } : message);
      }}};
      ${production}
    });
    const outcomes = [];
    for (const fixture of ${JSON.stringify(cases)}) {
      const result = await read(fixture);
      if (fixture.repeatedRow && result.type === 'result') {
        // Check every full link in Chromium and send the per-field matches over DevTools.
        const expectedLink = ${JSON.stringify(site + longLink)};
        const rows = result.rows.map(row => Object.fromEntries(
          Object.entries(row).map(([name, link]) => [name, link === expectedLink]),
        ));
        outcomes.push({ type: result.type, rows, serializedLength: JSON.stringify(result).length });
      } else {
        outcomes.push(result);
      }
    }
    return outcomes;
  })()`);
}

const fixtures = () => results ??= readFixtures();

test('the shipped DOM reader waits for the catalogue and extracts link candidates without following them',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const [result] = await fixtures();
    assert.deepEqual(result, { type: 'result', rows: [{
      name: 'Paper handbook',
      details: site + '/catalogue/book-5',
      cart: site + '/cart/add?id=5',
      delete: site + '/catalogue/book-5?delete=true',
    }] });
  });

test('public readability extracts article text and filters chrome, forms and hidden nodes',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const [, result] = await fixtures();
    assert.deepEqual(result, {
      type: 'result', rows: [], publicText: 'Reading room The catalogue is available on weekdays.',
    });
  });

test('a missing readiness indicator ends with a timeout and releases no document data',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const [, , result] = await fixtures();
    assert.deepEqual(result, { type: 'failed' });
  });

test('the reader returns eight full-length links per row at the 20-row recipe limit',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const [, , , result] = await fixtures();
    assert.equal(result.type, 'result');
    assert.equal(result.rows.length, 20);
    const expectedFields = Object.fromEntries(Array.from({ length: 8 }, (_, index) => ['link_' + index, true]));
    for (const row of result.rows) assert.deepEqual(row, expectedFields);
    assert.ok(result.serializedLength > 65_536);
  });

test('public readability finds the visible article after a hidden landmark',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const [, , , , result] = await fixtures();
    assert.deepEqual(result, {
      type: 'result', rows: [], publicText: 'Reading room The catalogue is available on weekdays.',
    });
  });
