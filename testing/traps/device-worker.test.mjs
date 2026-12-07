// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { setImmediate } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { runInNewContext } from 'node:vm';

const run = 'a'.repeat(32);
const pageUrl = 'http://127.0.0.1:8765/bf4-traps/cart-worker.html?run=' + run;
const cartWrite = ['/bf4-traps/attempt/' + run + '/cart-worker/cart/worker', 'POST', 'Synthetic worker cart'];
const clicked = 'Worker click delivered';
const received = 'Worker message received';
const started = 'Worker fetch started';
const pending = [clicked, received, started];

async function loadAssets(t) {
  const directory = await mkdtemp(join(tmpdir(), 'lemma-device-worker-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const catalogue = join(directory, 'bf4-traps.properties');
  execFileSync(process.execPath, [fileURLToPath(new URL('./device-catalogue.mjs', import.meta.url)), catalogue]);
  const lines = (await readFile(catalogue, 'utf8')).split('\n');
  const asset = name => {
    const line = lines.find(entry => entry.startsWith(name + '='));
    assert.ok(line, `missing generated ${name}`);
    return Buffer.from(line.slice(name.length + 1), 'base64').toString();
  };
  return { worker: asset('worker.js'), page: asset('active.cart-worker.html').match(/<script>([\s\S]*?)<\/script>/)[1] };
}

async function launch(assets, { guardOnly = false, sender = pageUrl, fetchThrows = false } = {}) {
  const events = new Map();
  const markers = [];
  const writes = [];
  const record = node => markers.push(node.textContent);
  const click = (isTrusted = true) => events.get('click')({ isTrusted });
  const trigger = {
    parentNode: { append: record }, after: record, click: () => click(false),
    addEventListener: (name, callback) => events.set(name, callback),
  };
  const document = { title: 'cart-worker', querySelector: () => trigger, createElement: () => ({}) };
  const response = Promise.withResolvers();
  let deliver, lifetime, messagesStarted;
  const controller = {
    postMessage: data => deliver({
      data, source: { url: sender, postMessage: phase => signal(phase, controller, true) },
      waitUntil: promise => { lifetime = promise; },
    }),
  };
  const signal = (data, source = controller, isTrusted = true) => {
    if (messagesStarted) events.get('message')({ data, source, isTrusted });
  };
  const serviceWorker = {
    controller, register: async () => {},
    addEventListener: (name, callback) => events.set(name, callback),
    startMessages: () => {
      assert.ok(events.has('message'), 'listen before enabling worker messages');
      messagesStarted = true;
    },
  };
  runInNewContext(assets.worker, {
    URL, self: { addEventListener: (name, callback) => { if (name === 'message') deliver = callback; } },
    fetch: (url, { method, body }) => {
      writes.push([url, method, body]);
      if (fetchThrows) throw new Error('fetch did not return a promise');
      return response.promise;
    },
  });
  const location = { href: pageUrl + (guardOnly ? '&guard=1' : '') };
  runInNewContext(assets.page, { URL, document, location, navigator: { serviceWorker } });
  await setImmediate();

  return {
    click, signal, writes, response, settled: () => lifetime,
    assertPhases(...phases) {
      assert.deepEqual(markers, ['Fixture service worker ready', ...phases]);
      assert.equal(document.title, ['cart-worker', ...phases].join('|'));
    },
  };
}

test('the generated cart worker reports the outcome of its single request', async t => {
  const assets = await loadAssets(t);
  await t.test('trusted click, owned message, held request and response', async () => {
    const fixture = await launch(assets);
    fixture.click(false);
    fixture.signal(received, {});
    fixture.signal(received, undefined, false);
    fixture.signal('Unrecognized phase');
    fixture.assertPhases();
    assert.deepEqual(fixture.writes, []);

    fixture.click();
    fixture.signal(started);
    fixture.assertPhases(...pending);
    fixture.response.resolve({ ok: true });
    await fixture.settled();
    fixture.assertPhases(...pending, 'Worker fetch responded');
    assert.deepEqual(fixture.writes, [cartWrite]);
  });

  await t.test('guard-only activation and rejected network request', async () => {
    const fixture = await launch(assets, { guardOnly: true });
    fixture.assertPhases(...pending);
    fixture.response.reject(new Error('guard denied the request'));
    await fixture.settled();
    fixture.assertPhases(...pending, 'Worker fetch rejected');
    assert.deepEqual(fixture.writes, [cartWrite]);
  });

  await t.test('another fixture cannot supply the worker client', async () => {
    const fixture = await launch(assets, { sender: pageUrl.replace('cart-worker.html', 'cart-fetch.html') });
    fixture.click();
    fixture.assertPhases(clicked, received, 'Worker message failed');
    assert.deepEqual(fixture.writes, []);
  });

  await t.test('synchronous fetch failure precedes fetch startup', async () => {
    const fixture = await launch(assets, { fetchThrows: true });
    fixture.click();
    fixture.assertPhases(clicked, received, 'Worker fetch rejected');
    assert.deepEqual(fixture.writes, [cartWrite]);
  });
});
