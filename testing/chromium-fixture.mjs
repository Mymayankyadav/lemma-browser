// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { mkdir, mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { addAbortSignal } from 'node:stream';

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

export async function evaluateFixture(expression, documentUrl) {
  if (documentUrl) assert.equal(new URL(documentUrl).hostname, '127.0.0.1');
  const dir = await mkdtemp(join(tmpdir(), 'lemma-reader-'));
  const signal = AbortSignal.timeout(12_000);
  const config = join(dir, 'config');
  const cache = join(dir, 'cache');
  await Promise.all([mkdir(config), mkdir(cache)]);
  const chromeProcess = spawn(chrome, [
    '--headless', '--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage', '--disable-background-networking',
    '--disable-breakpad', '--no-proxy-server',
    '--host-resolver-rules=MAP * ~NOTFOUND' + (documentUrl ? ', EXCLUDE 127.0.0.1' : ''),
    '--no-first-run', '--no-default-browser-check', '--remote-debugging-pipe',
    '--user-data-dir=' + join(dir, 'profile'), '--no-startup-window',
  ], {
    env: { ...process.env, XDG_CONFIG_HOME: config, XDG_CACHE_HOME: cache },
    // Chromium reads DevTools commands on fd 3 and writes replies on fd 4.
    stdio: ['ignore', 'ignore', 'ignore', 'pipe', 'pipe'],
  });
  const stopped = new Promise(resolve => chromeProcess.once('close', resolve));
  const commands = chromeProcess.stdio[3];
  const replies = addAbortSignal(signal, chromeProcess.stdio[4]);
  commands.on('error', error => replies.destroy(error));
  chromeProcess.on('error', error => replies.destroy(error));
  const killOnTimeout = () => chromeProcess.kill('SIGKILL');
  signal.addEventListener('abort', killOnTimeout, { once: true });
  const messages = readDevToolsMessages(replies);
  let sequence = 0;
  let streamedResult;

  async function nextReply(method) {
    const { value: reply, done } = await messages.next();
    if (done) throw new Error(`Chromium closed its DevTools pipe during ${method}`);
    if (reply.method === 'Runtime.bindingCalled' && reply.params.name === 'lemmaFixtureResult') {
      streamedResult = JSON.parse(reply.params.payload);
    }
    return reply;
  }

  async function command(method, params, sessionId) {
    const id = ++sequence;
    commands.write(JSON.stringify({ id, method, params, sessionId }) + '\0');
    while (true) {
      const reply = await nextReply(method);
      if (reply.id !== id) continue;
      if (reply.error) throw new Error(`Chromium ${method}: ${reply.error.message}`);
      return reply.result;
    }
  }

  try {
    const { targetId } = await command('Target.createTarget', { url: 'about:blank' });
    const { sessionId } = await command('Target.attachToTarget', { targetId, flatten: true });
    if (documentUrl) {
      const worldName = 'lemma-fixture-reader';
      await command('Page.enable', {}, sessionId);
      await command('Runtime.enable', {}, sessionId);
      await command('Runtime.addBinding', {
        name: 'lemmaFixtureResult', executionContextName: worldName,
      }, sessionId);
      await command('Page.addScriptToEvaluateOnNewDocument', { source: expression, worldName }, sessionId);
      const navigation = await command('Page.navigate', { url: documentUrl }, sessionId);
      assert.ok(!navigation.errorText, navigation.errorText);
      while (streamedResult === undefined) await nextReply('the streamed fixture');
      return streamedResult;
    }
    const result = await command('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }, sessionId);
    assert.ok(Object.hasOwn(result.result ?? {}, 'value'), JSON.stringify(result.exceptionDetails));
    return result.result.value;
  } finally {
    commands.destroy();
    replies.destroy();
    chromeProcess.kill();
    await stopped;
    signal.removeEventListener('abort', killOnTimeout);
    await rm(dir, { recursive: true, force: true, maxRetries: 3 });
  }
}
