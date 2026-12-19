// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { existsSync } from 'node:fs';
import { PassThrough, Writable } from 'node:stream';
import test from 'node:test';
import { evaluateWithChromium } from '../chromium-fixture.mjs';

const page = (targetId, fields = {}, method = 'Target.targetCreated') => ({
  method, params: { targetInfo: { type: 'page', url: 'about:blank', attached: false, targetId, ...fields } },
});
const ack = { id: 1, result: {} };
const expression = 'fixture-expression';
const attach = { id: 2, result: { sessionId: 'fixture-session' } };
const result = { id: 3, sessionId: 'fixture-session', result: { result: { value: 'fixture-result' } } };

// Replay the pipe protocol with a fake child. No browser binary or elapsed-time sleep is required.
function fixture(discovery, { exit, pipeEnd, stall, writeError } = {}) {
  const child = new EventEmitter();
  child.stderr = new PassThrough();
  const replies = new PassThrough();
  const sent = [], snapshots = [], launches = [], delays = [];
  const timers = new Map();
  const clock = {
    setTimeout(fn, ms) { delays.push(ms); timers.set(ms, fn); return ms; },
    clearTimeout(ms) { timers.delete(ms); },
  };
  function close(code, signal) {
    if (child.exitCode != null || child.signalCode) return;
    child.exitCode = code;
    child.signalCode = signal;
    child.emit('exit', code, signal);
    child.emit('close', code, signal);
  }
  child.kill = (signal = 'SIGTERM') => { child.killed = true; close(null, signal); };
  const commands = new Writable({
    write(chunk, _, done) {
      assert.equal(chunk.at(-1), 0);
      const message = JSON.parse(chunk.subarray(0, -1));
      sent.push(message);
      if (writeError) return done(new Error('synthetic write failure'));
      done();
      setImmediate(() => {
        if (exit) return close(17, null);
        if (pipeEnd) return replies.end();
        const frames = message.id === 1 ? discovery : message.id === 2 ? [attach] : [result];
        if (stall !== message.id) {
          const bytes = frames.map(frame => JSON.stringify(frame) + '\0').join('');
          replies.write(bytes.slice(0, 4));
          replies.write(bytes.slice(4));
        }
        // Let the consumer process all complete frames before the simulated deadline.
        if (stall === message.id || stall === 'page') setImmediate(() => {
          timers.get(25_000)?.();
          timers.get(message.id === 3 ? 20_000 : 30_000)?.();
        });
      });
    },
  });
  child.stdio = [null, null, null, commands, replies];
  const run = () => evaluateWithChromium(expression, (_, args, options) => {
    launches.push({ args, options });
    queueMicrotask(() => child.emit('spawn'));
    return child;
  }, snapshot => snapshots.push(snapshot), clock);
  function checkCleanup() {
    assert.equal(launches.length, 1);
    assert.equal(existsSync(launches[0].options.env.XDG_CONFIG_HOME), false);
    assert.equal(commands.destroyed && replies.destroyed, true);
    assert.equal(timers.size, 0);
    assert.doesNotMatch(JSON.stringify(snapshots), /fixture-|about:blank|data:|targetId/);
  }
  return { run, sent, snapshots, launches, delays, child, checkCleanup };
}

for (const order of ['before', 'after']) {
  test(`Chromium startup attaches to the exact blank page announced ${order} discovery acknowledgement`, async () => {
    const unrelated = [
      { id: 42, result: {} }, page('fixture-worker', { type: 'worker' }),
      page('fixture-content', { url: 'data:text/plain,fixture-content' }),
      page('fixture-child', { openerId: 'parent' }), page('fixture-attached', { attached: true }),
      page('fixture-hidden', { subtype: 'prerender' }), { ...page('fixture-other'), sessionId: 'foreign' },
    ];
    const ready = page('fixture-ready');
    const host = fixture(order === 'before' ? [...unrelated, ready, ack] : [ack, ...unrelated, ready]);
    assert.equal(await host.run(), 'fixture-result');
    assert.equal(host.launches[0].args.at(-1), 'about:blank');
    assert.equal(host.launches[0].args.includes('--no-startup-window'), false);
    assert.deepEqual(host.sent, [
      { id: 1, method: 'Target.setDiscoverTargets', params: { discover: true } },
      { id: 2, method: 'Target.attachToTarget', params: { targetId: 'fixture-ready', flatten: true } },
      { id: 3, method: 'Runtime.evaluate', sessionId: 'fixture-session',
        params: { expression, awaitPromise: true, returnByValue: true } },
    ]);
    assert.deepEqual(host.delays, [25_000, 30_000, 20_000]);
    assert.equal(host.snapshots[0].phase, 'attached');
    assert.equal(host.snapshots[0].matched, 2);
    assert.ok(host.snapshots[0].replyBytes > 0);
    host.checkCleanup();
  });
}

test('Chromium startup forgets pages closed or navigated before discovery is acknowledged', async () => {
  const host = fixture([
    page('fixture-gone'), { method: 'Target.targetDestroyed', params: { targetId: 'fixture-gone' } },
    page('fixture-changed'), page('fixture-changed', { url: 'about:blank#other' }, 'Target.targetInfoChanged'),
    ack, page('fixture-ready'),
  ]);
  assert.equal(await host.run(), 'fixture-result');
  assert.equal(host.sent[1].params.targetId, 'fixture-ready');
  host.checkCleanup();
});

test('Chromium startup waits for an initially empty page URL to become exactly blank', async () => {
  const host = fixture([ack, page('fixture-ready', { url: '' }), page('fixture-ready', {}, 'Target.targetInfoChanged')]);
  assert.equal(await host.run(), 'fixture-result');
  assert.equal(host.snapshots[0].pageEvents, 2);
  host.checkCleanup();
});

for (const [stall, method, count] of [
  [1, 'Target.setDiscoverTargets', 1], ['page', 'Target.targetCreated', 1],
  [2, 'Target.attachToTarget', 2], [3, 'Runtime.evaluate', 3],
]) {
  test(`Chromium startup keeps one bounded attempt when ${method} stalls`, async () => {
    const host = fixture(stall === 'page' ? [ack, page('fixture-prefix', { url: 'about:blank#other' })] :
      [ack, page('fixture-ready')], { stall });
    const ms = stall === 3 ? 20_000 : 30_000;
    await assert.rejects(host.run(), { message: `Chromium DevTools timed out after ${ms} ms waiting for ${method}` });
    assert.equal(host.sent.length, count);
    assert.equal(host.child.signalCode, 'SIGKILL');
    if (stall !== 3) {
      assert.deepEqual(host.snapshots.map(it => it.phase), ['pending', 'deadline']);
      assert.equal(host.snapshots[1].flushed, count);
      assert.equal(host.snapshots[1].spawned, true);
      assert.equal(host.snapshots[1].methodInFlight, method);
    }
    host.checkCleanup();
  });
}

test('Chromium startup propagates an early process exit even with an open reply pipe', async () => {
  const host = fixture([], { exit: true });
  await assert.rejects(host.run(), /Chromium exited during Target.setDiscoverTargets/);
  assert.equal(host.snapshots[0].exitCode, 17);
  assert.equal(host.sent.length, 1);
  host.checkCleanup();
});

test('Chromium startup counts cold launch progress without exposing browser output', async () => {
  const host = fixture([], { stall: 1 });
  const run = host.run();
  host.child.stderr.write('fixture-sensitive-output');
  await assert.rejects(run, /timed out after 30000 ms waiting for Target.setDiscoverTargets/);
  assert.equal(host.snapshots.at(-1).stderrBytes, Buffer.byteLength('fixture-sensitive-output'));
  assert.ok(Number.isInteger(host.snapshots.at(-1).firstStderrMs));
  assert.equal(host.snapshots.at(-1).replyBytes, 0);
  assert.equal(host.launches[0].options.stdio[2], 'pipe');
  assert.equal(host.sent.length, 1);
  host.checkCleanup();
});

test('Chromium startup distinguishes a closed reply pipe from a deadline', async () => {
  const host = fixture([], { pipeEnd: true });
  await assert.rejects(host.run(), /Chromium closed its DevTools pipe during Target.setDiscoverTargets/);
  assert.equal(host.snapshots[0].ended, true);
  assert.equal(host.sent.length, 1);
  host.checkCleanup();
});

test('Chromium startup propagates a failed command write', async () => {
  const host = fixture([], { writeError: true });
  await assert.rejects(host.run(), /synthetic write failure/);
  assert.equal(host.snapshots[0].writeFailed, true);
  assert.equal(host.sent.length, 1);
  host.checkCleanup();
});

test('Chromium startup requires a successful discovery acknowledgement even after seeing the page', async () => {
  const host = fixture([page('fixture-ready'), { id: 1, error: { message: 'discovery refused' } }]);
  await assert.rejects(host.run(), /Chromium Target.setDiscoverTargets: discovery refused/);
  assert.equal(host.sent.length, 1);
  host.checkCleanup();
});
