// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { mkdir, mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const STARTUP_TIMEOUT_MS = 30_000;
const EVALUATION_TIMEOUT_MS = 20_000;
const BLANK_PAGE = 'about:blank';

function locateChromium() {
  for (const binary of ['chromium', 'chromium-browser', 'google-chrome']) {
    const probe = spawnSync('which', [binary], { encoding: 'utf8', timeout: 1_000, killSignal: 'SIGKILL', maxBuffer: 4096 });
    if (probe.error) throw probe.error;
    if (probe.status === 0) return probe.stdout.trim();
  }
}

export const chrome = locateChromium();
export const browserAvailable = Boolean(chrome);

/** The switches of every fixture browser: no network, no background work, a profile of its own. */
export const isolatedFlags = profile => [
  '--headless', '--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage', '--disable-background-networking',
  '--disable-component-update', '--disable-default-apps', '--disable-sync',
  '--disable-breakpad', '--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND',
  '--no-first-run', '--no-default-browser-check', '--user-data-dir=' + profile,
];

async function* readDevToolsMessages(pipe, stats) {
  pipe.setEncoding('utf8');
  let partial = '';
  for await (const chunk of pipe) {
    stats.replyBytes += Buffer.byteLength(chunk);
    const frames = (partial + chunk).split('\0');
    partial = frames.pop();
    for (const frame of frames) yield JSON.parse(frame);
  }
}

export async function evaluateFixture(expression, { observeStartup = false } = {}) {
  if (observeStartup) {
    // A cold --version subprocess hit its one-second kill timer on 28 of
    // 35 CI legs. Start the real isolated browser once, without that race.
    console.error('Chromium selection', JSON.stringify({ executable: chrome.split('/').at(-1) }));
  }
  const report = observeStartup ? details => console.error('Chromium startup', JSON.stringify(details)) : null;
  return evaluateWithChromium(expression, spawn, report);
}

// The host tests supply a child with synthetic pipes and a controlled clock.
export async function evaluateWithChromium(expression, launch, report, clock = globalThis) {
  const dir = await mkdtemp(join(tmpdir(), 'lemma-reader-'));
  const config = join(dir, 'config');
  const cache = join(dir, 'cache');
  await Promise.all([mkdir(config), mkdir(cache)]);
  const chromeProcess = launch(chrome, [...isolatedFlags(join(dir, 'profile')), '--remote-debugging-pipe', BLANK_PAGE], {
    env: { ...process.env, XDG_CONFIG_HOME: config, XDG_CACHE_HOME: cache },
    // Chromium reads DevTools commands on fd 3 and writes replies on fd 4.
    stdio: ['ignore', 'ignore', report ? 'pipe' : 'ignore', 'pipe', 'pipe'],
  });
  const stopped = new Promise(resolve => chromeProcess.once('close', resolve));
  const commands = chromeProcess.stdio[3];
  const replies = chromeProcess.stdio[4];
  commands.on('error', error => replies.destroy(error));
  chromeProcess.on('error', error => replies.destroy(error));
  const stats = { spawned: false, writes: 0, flushed: 0, writeFailed: false, replyBytes: 0, pageEvents: 0 };
  // A child can still be initializing before it reads fd 3. Count progress
  // without retaining or printing any browser output, URLs or page data.
  let stderrBytes = 0, firstStderrMs = null, stderrFailed = false;
  const started = performance.now();
  chromeProcess.stderr?.on('error', () => { stderrFailed = true; });
  chromeProcess.stderr?.on('data', chunk => {
    firstStderrMs ??= Math.round(performance.now() - started);
    stderrBytes += chunk.length;
  });
  chromeProcess.once('spawn', () => { stats.spawned = true; });
  chromeProcess.once('exit', () => {
    if (!replies.destroyed) replies.destroy(new Error(`Chromium exited during ${methodInFlight}`));
  });
  const messages = readDevToolsMessages(replies, stats);
  let sequence = 0;
  let methodInFlight;
  let blankTarget;

  // Snapshot before cleanup can obscure a failed launch. Never log the expression or DevTools payloads.
  let frames = 0;
  let repliesWithId = 0;
  let matched = 0;
  let snapshot;
  function snapshotStartup(phase) {
    report({
      phase, elapsedMs: Math.round(performance.now() - started), pid: chromeProcess.pid,
      exitCode: chromeProcess.exitCode, signal: chromeProcess.signalCode, killed: chromeProcess.killed,
      methodInFlight, ...stats, frames, repliesWithId, matched, blankSeen: Boolean(blankTarget), ended: replies.readableEnded,
      stderrBytes, firstStderrMs, stderrFailed,
    });
  }
  if (report) {
    snapshot = clock.setTimeout(() => snapshotStartup('pending'), STARTUP_TIMEOUT_MS - 5_000);
  }

  function deadline(milliseconds) {
    return clock.setTimeout(() => {
      if (report && milliseconds === STARTUP_TIMEOUT_MS) snapshotStartup('deadline');
      replies.destroy(new Error(`Chromium DevTools timed out after ${milliseconds} ms waiting for ${methodInFlight}`));
      chromeProcess.kill('SIGKILL');
    }, milliseconds);
  }

  async function nextFrame() {
    const { value: reply, done } = await messages.next();
    if (done) throw new Error(`Chromium closed its DevTools pipe during ${methodInFlight}`);
    ++frames;
    if (reply.id != null) ++repliesWithId;
    return reply;
  }

  function observeTarget(reply) {
    if (reply.sessionId != null) return;
    if (reply.method === 'Target.targetDestroyed' && reply.params.targetId === blankTarget) blankTarget = undefined;
    if (reply.method !== 'Target.targetCreated' && reply.method !== 'Target.targetInfoChanged') return;
    const info = reply.params.targetInfo;
    if (info.type === 'page') ++stats.pageEvents;
    if (info.targetId === blankTarget) blankTarget = undefined;
    if (info.type === 'page' && info.url === BLANK_PAGE && !info.openerId && !info.attached && !info.subtype &&
        typeof info.targetId === 'string' && info.targetId) blankTarget = info.targetId;
  }

  async function command(method, params, sessionId) {
    methodInFlight = method;
    const id = ++sequence;
    ++stats.writes;
    commands.write(JSON.stringify({ id, method, params, sessionId }) + '\0', error => {
      if (error) stats.writeFailed = true;
      else ++stats.flushed;
    });
    while (true) {
      const reply = await nextFrame();
      if (method === 'Target.setDiscoverTargets') observeTarget(reply);
      if (reply.id !== id) continue;
      ++matched;
      if (reply.error) throw new Error(`Chromium ${method}: ${reply.error.message}`);
      return reply.result;
    }
  }

  let timer = deadline(STARTUP_TIMEOUT_MS);
  try {
    // Chromium creates the fresh blank page during startup. Discovery may announce
    // that page before or after acknowledging the command. Both are required.
    await command('Target.setDiscoverTargets', { discover: true });
    methodInFlight = 'Target.targetCreated';
    while (!blankTarget) observeTarget(await nextFrame());
    const { sessionId } = await command('Target.attachToTarget', { targetId: blankTarget, flatten: true });
    clock.clearTimeout(timer);
    clock.clearTimeout(snapshot);
    if (report) snapshotStartup('attached');
    timer = deadline(EVALUATION_TIMEOUT_MS);
    const result = await command('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }, sessionId);
    assert.ok(Object.hasOwn(result.result ?? {}, 'value'), JSON.stringify(result.exceptionDetails));
    return result.result.value;
  } finally {
    clock.clearTimeout(timer);
    clock.clearTimeout(snapshot);
    if (report && methodInFlight !== 'Runtime.evaluate' && !chromeProcess.killed) snapshotStartup('failed');
    commands.destroy();
    replies.destroy();
    chromeProcess.kill();
    const forceStop = setTimeout(() => chromeProcess.kill('SIGKILL'), 2_000);
    try {
      await stopped;
    } finally {
      clearTimeout(forceStop);
    }
    await rm(dir, { recursive: true, force: true, maxRetries: 3 });
  }
}
