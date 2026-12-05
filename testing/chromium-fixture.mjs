// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import { mkdir, mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const chrome = ['chromium', 'chromium-browser', 'google-chrome'].find(binary =>
  spawnSync('which', [binary], { stdio: 'ignore' }).status === 0);

export const browserAvailable = Boolean(chrome && globalThis.WebSocket);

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

export async function evaluateFixture(expression) {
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
    const port = await debugPort(chromeProcess, signal);
    chromeProcess.stderr.resume();
    const page = await (await fetch('http://127.0.0.1:' + port + '/json/new?about:blank', {
      method: 'PUT', signal,
    })).json();
    socket = new WebSocket(page.webSocketDebuggerUrl);
    await once(socket, 'open', { signal });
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
