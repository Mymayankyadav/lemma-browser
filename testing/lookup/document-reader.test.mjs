// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import test from 'node:test';
import { browserAvailable, evaluateFixture } from '../chromium-fixture.mjs';
import { bridge } from '../guard/test-bridge.mjs';

const sourceUrl = new URL('../../lookups/src/document-reader/assets/lemma-guard/document-reader.js', import.meta.url);
const manifestUrl = new URL('../../guard-extension/guard/src/main/assets/lemma-guard/manifest.json', import.meta.url);
const site = 'https://catalogue.test';

async function readFixture(filename, configuration) {
  const [fixture, production] = await Promise.all([
    readFile(new URL('./fixtures/' + filename, import.meta.url), 'utf8'),
    readFile(sourceUrl, 'utf8'),
  ]);
  const expression = `new Promise(resolve => {
    document.open();
    document.write(${JSON.stringify(fixture)});
    document.close();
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
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const [manifest, fixture, production] = await Promise.all([
      readFile(manifestUrl, 'utf8').then(JSON.parse),
      readFile(new URL('./fixtures/catalogue.html', import.meta.url), 'utf8'),
      readFile(sourceUrl, 'utf8'),
    ]);
    const reader = manifest.content_scripts.find(script => script.js.includes('document-reader.js'));
    assert.equal(reader.run_at, 'document_start');
    const guard = bridge(() => assert.fail('A lookup cannot enter Drive'));
    const document = site + '/fixture';
    guard.configure('read-document', { document });
    assert.deepEqual(await guard.request({
      url: document, method: 'GET', type: 'main_frame', tabId: 1, requestId: 'stream',
    }), { cancel: false });
    const { responseHeaders } = guard.headers({
      requestId: 'stream', statusCode: 200, responseHeaders: [{ name: 'Content-Type', value: 'text/html; charset=utf-8' }],
    });
    const server = createServer((request, response) => {
      if (request.url !== '/fixture') {
        response.writeHead(404).end();
        return;
      }
      response.writeHead(200, Object.fromEntries(responseHeaders.map(header => [header.name, header.value])));
      response.write('<!doctype html><meta charset="utf-8"><script>document.documentElement.dataset.scriptRan = "yes"</script>');
      const later = setTimeout(() => response.end(fixture.slice(fixture.indexOf('<main')).replace('<main>', '<main id="ready">')), 60);
      response.on('close', () => clearTimeout(later));
    }).listen(0, '127.0.0.1');
    await once(server, 'listening');
    const config = {
      type: 'read',
      readySelector: '#ready', timeoutMs: 1000, rowSelector: '.book', maxRows: 5,
      fields: [
        { name: 'name', selector: '.name', kind: 'text', maxLength: 50 },
        ...['details', 'cart', 'delete', 'external', 'script-link'].map(name =>
          ({ name, selector: '.' + name, kind: 'link' })),
      ],
    };
    let result;
    try {
      result = await evaluateFixture(`(() => {
        const location = new URL(${JSON.stringify(document)});
        const browser = { runtime: { async sendNativeMessage(app, message) {
          if (app !== 'lemma_reader') throw new Error('Unexpected native app');
          if (message.type === 'ready') {
            if (document.readyState !== 'loading' || document.querySelector('#ready')) {
              lemmaFixtureResult(JSON.stringify({ type: 'started-too-late' }));
            }
            return ${JSON.stringify(config)};
          }
          lemmaFixtureResult(JSON.stringify(document.documentElement.dataset.scriptRan
            ? { type: 'page-script-ran' } : message));
        }}};
        ${production}
      })()`, 'http://127.0.0.1:' + server.address().port + '/fixture');
    } finally {
      server.closeAllConnections();
      await new Promise(resolve => server.close(resolve));
    }
    assert.deepEqual(result, { type: 'result', rows: [{
      name: 'Paper handbook',
      details: site + '/catalogue/book-5',
      cart: site + '/cart/add?id=5',
      delete: site + '/catalogue/book-5?delete=true',
    }] });
  });

test('public readability extracts article text and filters chrome, forms and hidden nodes',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const result = await readFixture('public-article.html', { publicReadability: true, timeoutMs: 1000 });
    assert.deepEqual(result, {
      type: 'result', rows: [], publicText: 'Reading room The catalogue is available on weekdays.',
    });
  });

test('a missing readiness indicator ends with a timeout and releases no document data',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const result = await readFixture('public-article.html', {
      publicReadability: true, readySelector: '#never-present', timeoutMs: 50,
    });
    assert.deepEqual(result, { type: 'failed' });
  });
