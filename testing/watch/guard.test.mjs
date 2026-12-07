// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { installWatchGuard } from '../../guard-extension/guard/src/main/assets/lemma-guard/guard.mjs';

function fixture() {
  let before;
  let connect;
  const events = [];
  const timers = [];
  const api = {
    webRequest: { onBeforeRequest: { addListener(listener, filter, flags) {
      assert.deepEqual(filter, { urls: ['<all_urls>'] });
      assert.deepEqual(flags, ['blocking']);
      before = listener;
    } } },
    runtime: {
      id: 'watch-view@lemma.invalid',
      onConnect: { addListener(listener) { connect = listener; } },
      async sendNativeMessage(channel, message) {
        assert.equal(channel, 'lemma.watch_settings');
        events.push(message);
      },
    },
  };
  installWatchGuard(api, (callback, delay) => { timers.push({ callback, delay }); });
  function open(name, options, posted = () => {}) {
    const wire = [];
    let send;
    let drop;
    connect({ name, sender: { id: api.runtime.id, url: 'https://watch.fixture.invalid/results', frameId: 0,
      tab: { id: 7, incognito: false }, ...options },
      onMessage: { addListener(listener) { send = listener; } },
      onDisconnect: { addListener(listener) { drop = listener; } },
      postMessage(message) { wire.push(message); posted(message); },
    });
    return { wire, send, drop };
  }
  return { before, open, events, timers };
}

function request(tabId, method = 'POST') {
  return { tabId, frameId: 0, method, url: 'https://example.invalid/receipt?private=fixture' };
}

test('the installed content lease completes only after the B13 listener settles', async () => {
  const guard = fixture();
  const leaseSource = await readFile(new URL('../../guard-extension/view/lemma-view/lease.js', import.meta.url), 'utf8');
  const browser = { runtime: { connect({ name }) {
    let receive;
    let disconnected;
    let background;
    queueMicrotask(() => { background = guard.open(name, {}, message => receive(message)); });
    return {
      onMessage: { addListener(listener) { receive = listener; } },
      onDisconnect: { addListener(listener) { disconnected = listener; } },
      postMessage(message) { background.send(message); },
      disconnect() { background.drop(); disconnected(); },
    };
  } } };
  const acquire = runInNewContext(leaseSource + '\nacquireWatchLease', { browser, setTimeout, clearTimeout });
  const lease = await acquire(true);
  assert.equal(lease.active, true);
  assert.deepEqual(guard.before(request(7)), { cancel: true });
  const finished = lease.finish(true);
  assert.equal(lease.active, false);
  assert.equal(guard.timers.length, 1);
  assert.deepEqual(guard.before(request(7)), { cancel: true });
  assert.equal(guard.events.at(-1).reason, 'watch-restoration');
  guard.timers[0].callback();
  assert.equal(await finished, true);
  assert.equal(guard.before(request(7)), undefined);
  assert.equal(guard.timers.length, 1);
});

test('the B13 listener is active before the view acknowledgment and remains active through settlement', () => {
  const guard = fixture();
  assert.equal(guard.before(request(7)), undefined);
  const lease = guard.open('lemma-watch-view', {}, message => {
    if (message === 'armed') assert.deepEqual(guard.before(request(7)), { cancel: true });
  });
  assert.deepEqual(lease.wire, ['armed']);
  assert.deepEqual(guard.before(request(7, 'GET')), { cancel: true });
  assert.deepEqual(guard.before(request(-1)), { cancel: true });
  assert.deepEqual(guard.before(request(undefined)), { cancel: true });
  assert.equal(guard.before(request(9)), undefined);
  lease.send('finished');
  assert.deepEqual(lease.wire, ['armed']);
  assert.equal(guard.timers[0].delay, 3_000);
  assert.deepEqual(guard.before(request(7)), { cancel: true });
  guard.timers[0].callback();
  assert.deepEqual(lease.wire, ['armed', 'settled']);
  assert.equal(guard.before(request(7)), undefined);
  assert.deepEqual(guard.events.map(event => [event.reason, event.method, event.source]), [
    ['watch-view', 'POST', 'tab'], ['watch-view', 'GET', 'tab'], ['watch-view', 'POST', 'no-tab'],
    ['watch-view', 'POST', 'no-tab'], ['watch-view', 'POST', 'tab'],
  ]);
  assert.ok(guard.events.every(event => event.type === 'audit-denial' && !('url' in event) && !('tab' in event)));
});

test('guard retirement keeps a disconnected mutation and its independent restoration covered', () => {
  const guard = fixture();
  const view = guard.open('lemma-watch-view');
  view.drop();
  const restore = guard.open('lemma-watch-restore');
  assert.deepEqual(guard.before(request(7)), { cancel: true });
  assert.equal(guard.events.at(-1).reason, 'watch-restoration');
  guard.timers[0].callback();
  assert.deepEqual(guard.before(request(7)), { cancel: true });
  restore.send('finished');
  assert.equal(guard.timers[1].delay, 3_000);
  guard.timers[1].callback();
  assert.equal(guard.before(request(7)), undefined);
  const canceled = guard.open('lemma-watch-view');
  canceled.send('unused');
  assert.deepEqual(canceled.wire, ['armed', 'settled']);
  assert.equal(guard.before(request(7)), undefined);
});

test('only a nonprivate top-level content script from this extension can acquire a lease', () => {
  const guard = fixture();
  for (const options of [{ id: 'other-extension' }, { frameId: 2 }, { tab: { id: 7, incognito: true } },
    { tab: null }, { tab: { id: -1, incognito: false } }, { url: 'about:blank' }]) {
    assert.deepEqual(guard.open('lemma-watch-view', options).wire, []);
    assert.equal(guard.before(request(7)), undefined);
  }
});
