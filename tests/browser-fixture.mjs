// SPDX-License-Identifier: MPL-2.0
import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { EventEmitter, once } from 'node:events';

export async function fixtureBrowser(t, fixtures, scripts, server) {
  const candidates = ['/usr/bin/chromium', '/usr/bin/google-chrome', '/usr/bin/chromium-browser'];
  const executable = process.env.CHROME_BIN || candidates.find(existsSync);
  if (!executable) throw new Error('Set CHROME_BIN to a local Chromium or Chrome binary');
  const profile = await mkdtemp(join(tmpdir(), 'lemma-fixture-'));
  const requests = [];
  server ??= createServer((request, response) => {
    requests.push(request.url);
    const path = new URL(request.url, 'http://127.0.0.1').pathname;
    const body = fixtures[path];
    response.writeHead(body ? 200 : 404, { 'Content-Type': 'text/html; charset=utf-8' });
    response.end(body);
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const origin = 'http://127.0.0.1:' + server.address().port;
  const chrome = spawn(executable, [
    '--headless=new', '--no-sandbox', '--disable-gpu', '--no-first-run', '--disable-background-networking',
    '--disable-component-update', '--remote-debugging-pipe', '--window-size=960,720',
    '--user-data-dir=' + profile, 'about:blank',
  ], { stdio: ['ignore', 'ignore', 'ignore', 'pipe', 'pipe'] });
  const pending = new Map();
  const events = new EventEmitter();
  let serial = 0;
  let buffer = '';
  let contextId;
  let sessionId;
  let mainFrame;
  function fail(error) {
    for (const item of pending.values()) item.reject(error);
    pending.clear();
  }
  chrome.on('error', fail);
  chrome.on('exit', () => fail(new Error('Fixture browser exited')));
  t.after(async () => {
    server.closeAllConnections();
    server.close();
    if (chrome.exitCode === null && chrome.signalCode === null) {
      const ended = once(chrome, 'exit');
      chrome.kill();
      await ended;
    }
    await rm(profile, { recursive: true, force: true, maxRetries: 3 });
  });

  chrome.stdio[4].setEncoding('utf8');
  chrome.stdio[4].on('data', chunk => {
    buffer += chunk;
    let end;
    while ((end = buffer.indexOf('\0')) !== -1) {
      const message = JSON.parse(buffer.slice(0, end));
      buffer = buffer.slice(end + 1);
      if (message.id) {
        const item = pending.get(message.id);
        if (!item) continue;
        pending.delete(message.id);
        if (message.error) item.reject(new Error(message.error.message));
        else item.resolve(message.result);
      } else if (message.method === 'Runtime.executionContextCreated') {
        const context = message.params.context;
        if (context.name === 'lemma-fixture' && context.auxData.frameId === mainFrame) contextId = context.id;
      } else if (message.sessionId === sessionId && message.method) {
        events.emit(message.method, message.params);
      }
    }
  });
  function command(method, params = {}, session = sessionId) {
    const id = ++serial;
    const reply = new Promise((resolve, reject) => pending.set(id, { resolve, reject }));
    chrome.stdio[3].write(JSON.stringify({ id, method, params, sessionId: session }) + '\0');
    return reply;
  }
  const { targetId } = await command('Target.createTarget', { url: 'about:blank' });
  ({ sessionId } = await command('Target.attachToTarget', { targetId, flatten: true }));
  await command('Page.enable');
  await command('Runtime.enable');
  ({ frameTree: { frame: { id: mainFrame } } } = await command('Page.getFrameTree'));
  await command('Page.addScriptToEvaluateOnNewDocument', {
    source: scripts.join('\n'), worldName: 'lemma-fixture',
  });

  async function evaluate(expression, isolated = false) {
    const { result, exceptionDetails } = await command('Runtime.evaluate', {
      expression, contextId: isolated ? contextId : undefined, awaitPromise: true, returnByValue: true,
    });
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
  }

  async function load(path) {
    contextId = undefined;
    await command('Page.navigate', { url: origin + path });
    for (let i = 0; i < 120; i++) {
      if (contextId && await evaluate('document.readyState') === 'complete') return;
      await new Promise(resolve => setTimeout(resolve, 25));
    }
    throw new Error('Fixture navigation timed out');
  }

  return { command, evaluate, load, requests, event: method => once(events, method).then(([params]) => params) };
}
