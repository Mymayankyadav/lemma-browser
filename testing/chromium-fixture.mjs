// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { mkdir, mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const STARTUP_TIMEOUT_MS = 30_000;
const EVALUATION_TIMEOUT_MS = 20_000;

const chrome = ['chromium', 'chromium-browser', 'google-chrome'].find(binary =>
  spawnSync('which', [binary], { stdio: 'ignore' }).status === 0);

export const browserAvailable = Boolean(chrome);

async function* readDevToolsMessages(pipe) {
  pipe.setEncoding('utf8');
  let partial = '';
  for await (const chunk of pipe) {
    const frames = (partial + chunk).split('\0');
    partial = frames.pop();
    for (const frame of frames) yield JSON.parse(frame);
  }
}

export async function evaluateFixture(expression) {
  const dir = await mkdtemp(join(tmpdir(), 'lemma-reader-'));
  const config = join(dir, 'config');
  const cache = join(dir, 'cache');
  await Promise.all([mkdir(config), mkdir(cache)]);
  const chromeProcess = spawn(chrome, [
    '--headless', '--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage', '--disable-background-networking',
    '--disable-breakpad', '--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND',
    '--no-first-run', '--no-default-browser-check', '--remote-debugging-pipe',
    '--user-data-dir=' + join(dir, 'profile'), '--no-startup-window',
  ], {
    env: { ...process.env, XDG_CONFIG_HOME: config, XDG_CACHE_HOME: cache },
    // Chromium reads DevTools commands on fd 3 and writes replies on fd 4.
    stdio: ['ignore', 'ignore', 'ignore', 'pipe', 'pipe'],
  });
  const stopped = new Promise(resolve => chromeProcess.once('close', resolve));
  const commands = chromeProcess.stdio[3];
  const replies = chromeProcess.stdio[4];
  commands.on('error', error => replies.destroy(error));
  chromeProcess.on('error', error => replies.destroy(error));
  const messages = readDevToolsMessages(replies);
  let sequence = 0;
  let methodInFlight;

  function deadline(milliseconds) {
    return setTimeout(() => {
      replies.destroy(new Error(`Chromium DevTools timed out after ${milliseconds} ms waiting for ${methodInFlight}`));
      chromeProcess.kill('SIGKILL');
    }, milliseconds);
  }

  async function command(method, params, sessionId) {
    methodInFlight = method;
    const id = ++sequence;
    commands.write(JSON.stringify({ id, method, params, sessionId }) + '\0');
    while (true) {
      const { value: reply, done } = await messages.next();
      if (done) throw new Error(`Chromium closed its DevTools pipe during ${method}`);
      if (reply.id !== id) continue;
      if (reply.error) throw new Error(`Chromium ${method}: ${reply.error.message}`);
      return reply.result;
    }
  }

  let timer = deadline(STARTUP_TIMEOUT_MS);
  try {
    const { targetId } = await command('Target.createTarget', { url: 'about:blank' });
    const { sessionId } = await command('Target.attachToTarget', { targetId, flatten: true });
    clearTimeout(timer);
    timer = deadline(EVALUATION_TIMEOUT_MS);
    const result = await command('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }, sessionId);
    assert.ok(Object.hasOwn(result.result ?? {}, 'value'), JSON.stringify(result.exceptionDetails));
    return result.result.value;
  } finally {
    clearTimeout(timer);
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
