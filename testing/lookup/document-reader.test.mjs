// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import { mkdir, mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';

const chrome = ['chromium', 'chromium-browser', 'google-chrome'].find(binary =>
  spawnSync('which', [binary], { stdio: 'ignore' }).status === 0);
const sourceUrl = new URL('../../lookups/src/document-reader/assets/lemma-guard/document-reader.js', import.meta.url);
const site = 'https://catalogue.test';


async function debugPort(child, signal) {
  let output = '';
  for await (const chunk of child.stderr.iterator({ destroyOnReturn: false })) {
    signal.throwIfAborted();
    output = (output + chunk).slice(-8192);
    const address = output.match(/DevTools listening on ws:\/\/127\.0\.0\.1:(\d+)\//);
    if (address) return address[1];
  }
  throw new Error('Chromium did not open its fixture debugging channel');
}

async function readFixture(filename, configuration, prepare = '') {
  const dir = await mkdtemp(join(tmpdir(), 'lemma-reader-'));
  const signal = AbortSignal.timeout(12_000);
  const config = join(dir, 'config');
  const cache = join(dir, 'cache');
  await Promise.all([mkdir(config), mkdir(cache)]);
  const chromeProcess = spawn(chrome, [
    '--headless', '--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage', '--disable-background-networking',
    '--disable-breakpad', '--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND',
    '--no-first-run', '--no-default-browser-check', '--remote-debugging-port=0',
    '--user-data-dir=' + join(dir, 'profile'), '--no-startup-window',
  ], {
    env: { ...process.env, XDG_CONFIG_HOME: config, XDG_CACHE_HOME: cache },
    stdio: ['ignore', 'ignore', 'pipe'],
  });
  const stopped = once(chromeProcess, 'close');
  signal.addEventListener('abort', () => chromeProcess.kill(), { once: true });
  let socket;
  try {
    const [fixture, production, port] = await Promise.all([
      readFile(new URL('./fixtures/' + filename, import.meta.url), 'utf8'),
      readFile(sourceUrl, 'utf8'),
      debugPort(chromeProcess, signal),
    ]);
    const page = await (await fetch('http://127.0.0.1:' + port + '/json/new?about:blank', {
      method: 'PUT', signal,
    })).json();
    socket = new WebSocket(page.webSocketDebuggerUrl);
    await once(socket, 'open', { signal });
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
    socket.send(JSON.stringify({ id: 1, method: 'Runtime.evaluate', params: { expression, awaitPromise: true, returnByValue: true } }));
    const [message] = await once(socket, 'message', { signal });
    const response = JSON.parse(message.data);
    assert.ok(response.result?.result?.value, JSON.stringify(response.error ?? response.result?.exceptionDetails));
    return response.result.result.value;
  } finally {
    socket?.close();
    chromeProcess.kill();
    await stopped;
    await rm(dir, { recursive: true, force: true });
  }
}

test('the shipped DOM reader waits for the catalogue and extracts link candidates without following them',
  { skip: (!chrome || !globalThis.WebSocket) && 'Chromium or Node WebSocket support is unavailable' }, async () => {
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
  { skip: (!chrome || !globalThis.WebSocket) && 'Chromium or Node WebSocket support is unavailable' }, async () => {
    const result = await readFixture('public-article.html', { publicReadability: true, timeoutMs: 1000 });
    assert.deepEqual(result, {
      type: 'result', rows: [], publicText: 'Reading room The catalogue is available on weekdays.',
    });
  });

test('a missing readiness indicator ends with a timeout and releases no document data',
  { skip: (!chrome || !globalThis.WebSocket) && 'Chromium or Node WebSocket support is unavailable' }, async () => {
    const result = await readFixture('public-article.html', {
      publicReadability: true, readySelector: '#never-present', timeoutMs: 50,
    });
    assert.deepEqual(result, { type: 'failed' });
  });
