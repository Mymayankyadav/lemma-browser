// SPDX-License-Identifier: MPL-2.0
// The B61 pages in desktop Gecko, with the installed page map as an extension.
// The Node suites use Chromium, so this file runs by hand:
//   FIREFOX_BIN=<firefox of the pinned GeckoView's version> node --test tests/pagemap/pictures.gecko.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { copyFile, mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { containedPictures, darkPages, framePages, labels, provedLabels, unprovedPictures } from './picture-cases.mjs';

const assets = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const classifier = new URL('../../secure-fill/web/fill-fields.js', import.meta.url);

// Answers the page's `b61-read` event with the map's labels and the companion's screenshot plan.
const reader = `addEventListener('b61-read', async () => {
  let reply;
  try {
    const map = await lemmaPageMap.read({ scope: 'page' });
    const plan = lemmaPageMap.companionPlan({});
    const box = document.querySelector('#picture')?.getBoundingClientRect();
    reply = { names: map.elements.map(entry => entry.name).filter(Boolean), plan: Boolean(plan),
      covered: Boolean(plan && box) && (box.width === 0 || box.height === 0 || plan.rectangles.some(([left, top, right, bottom]) =>
        left <= box.left && top <= box.top && right >= box.right && bottom >= box.bottom)) };
  } catch (error) { reply = { error: String(error) }; }
  window.wrappedJSObject.b61Reply = JSON.stringify(reply);
});`;
// The same call as the guard's: the request ends before it reaches the network.
const guard = `browser.webRequest.onBeforeRequest.addListener(() => ({ cancel: true }),
  { urls: ['<all_urls>'], types: ['image', 'imageset'] }, ['blocking']);`;

async function gecko(t, pages, dark) {
  const binary = process.env.FIREFOX_BIN;
  if (!binary) throw new Error('Set FIREFOX_BIN to a desktop Firefox with the version of the pinned GeckoView');
  const work = await mkdtemp(join(tmpdir(), 'lemma-gecko-'));
  const extension = join(work, 'extension');
  const profile = join(work, 'profile');
  await Promise.all([extension, profile].map(path => mkdir(path)));
  const early = ['input-boundary.js', 'privacy.js', 'page-map.js'];
  await Promise.all(early.map(name => copyFile(fileURLToPath(new URL(name, assets)), join(extension, name))));
  await copyFile(fileURLToPath(classifier), join(extension, 'fill-fields.js'));
  await writeFile(join(extension, 'reader.js'), reader);
  await writeFile(join(extension, 'guard.js'), guard);
  await writeFile(join(extension, 'manifest.json'), JSON.stringify({
    manifest_version: 2, name: 'B61 fixture', version: '1',
    browser_specific_settings: { gecko: { id: 'b61-fixture@example.invalid' } },
    permissions: ['webRequest', 'webRequestBlocking', '<all_urls>'],
    background: { scripts: ['guard.js'] },
    content_scripts: [{ matches: ['http://127.0.0.1/*'], all_frames: true, run_at: 'document_start',
      js: [early[0], early[1], 'fill-fields.js', early[2], 'reader.js'] }],
  }));
  const quiet = { 'network.proxy.type': 0, 'app.update.enabled': false, 'toolkit.telemetry.enabled': false,
    'datareporting.policy.dataSubmissionEnabled': false, 'browser.safebrowsing.malware.enabled': false,
    'browser.safebrowsing.phishing.enabled': false, 'network.captive-portal-service.enabled': false,
    'network.connectivity-service.enabled': false, 'services.settings.server': 'http://127.0.0.1:9',
    'ui.systemUsesDarkTheme': dark ? 1 : 0, 'layout.css.prefers-color-scheme.content-override': dark ? 0 : 1 };
  await writeFile(join(profile, 'user.js'), Object.entries(quiet)
    .map(([name, value]) => `user_pref(${JSON.stringify(name)}, ${JSON.stringify(value)});`).join('\n'));

  // The second server is another origin. A page names it as OTHER_ORIGIN.
  const servers = [0, 1].map(() => createServer((request, response) => {
    const body = pages[decodeURIComponent(new URL(request.url, 'http://127.0.0.1').pathname.slice(1))];
    response.writeHead(body ? 200 : 404, { 'Content-Type': 'text/html; charset=utf-8' });
    response.end(body?.replaceAll('OTHER_ORIGIN', origins[1]));
  }));
  const origins = [];
  for (const server of servers) {
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    origins.push('http://127.0.0.1:' + server.address().port);
  }
  const firefox = spawn(binary, ['--headless', '--no-remote', '--profile', profile, '--remote-debugging-port=0',
    '--remote-allow-system-access'], { env: { ...process.env, HOME: work, MOZ_HEADLESS: '1' }, stdio: ['ignore', 'ignore', 'pipe'] });
  t.after(async () => {
    for (const server of servers) {
      server.closeAllConnections();
      server.close();
    }
    if (firefox.exitCode === null && firefox.signalCode === null) {
      const ended = once(firefox, 'exit');
      firefox.kill();
      await ended;
    }
    await rm(work, { recursive: true, force: true, maxRetries: 5 });
  });
  let log = '';
  const address = await new Promise((resolve, reject) => {
    firefox.on('error', reject);
    firefox.on('exit', code => reject(new Error(`Firefox ended with ${code}: ${log.slice(-600)}`)));
    firefox.stderr.on('data', data => {
      log += data;
      const found = log.match(/BiDi listening on (ws:\S+)/);
      if (found) resolve(found[1]);
    });
  });
  const socket = new WebSocket(address + '/session');
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = () => reject(new Error('No BiDi session')); });
  const pending = new Map();
  let serial = 0;
  socket.onmessage = ({ data }) => {
    const message = JSON.parse(data);
    const item = pending.get(message.id);
    if (!item) return;
    pending.delete(message.id);
    if (message.type === 'error') item.reject(new Error(message.message));
    else item.resolve(message.result);
  };
  const command = (method, params) => new Promise((resolve, reject) => {
    pending.set(++serial, { resolve, reject });
    socket.send(JSON.stringify({ id: serial, method, params }));
  });
  await command('session.new', { capabilities: {} });
  await command('webExtension.install', { extensionData: { type: 'path', path: extension } });
  const { contexts: [{ context }] } = await command('browsingContext.getTree', {});
  return async (path, inFrame = false) => {
    await command('browsingContext.navigate', { context, url: `${origins[0]}/${encodeURIComponent(path)}`, wait: 'complete' });
    const { contexts: [{ children }] } = await command('browsingContext.getTree', { root: context });
    const { result, exceptionDetails } = await command('script.evaluate', {
      target: { context: inFrame ? children[0].context : context }, awaitPromise: true, resultOwnership: 'none',
      expression: `new Promise((resolve, reject) => {
        const end = performance.now() + 10_000;
        dispatchEvent(new CustomEvent('b61-read'));
        (function wait() {
          if (window.b61Reply) resolve(window.b61Reply);
          else if (performance.now() > end) reject(new Error('The page map did not answer'));
          else setTimeout(wait, 20);
        })();
      })`,
    });
    if (exceptionDetails) throw new Error(exceptionDetails.text);
    const reply = JSON.parse(result.value);
    assert.equal(reply.error, undefined, path);
    return reply;
  };
}

test('contained pictures hide only their own place', async t => {
  const read = await gecko(t, containedPictures, false);
  for (const name of Object.keys(containedPictures)) {
    const { names, plan, covered } = await read(name);
    for (const label of labels) assert.ok(names.includes(label), `${name}: ${label}`);
    assert.ok(plan, name + ': screenshot plan');
    assert.ok(covered, name + ': the picture stays covered');
  }
});

test('pictures with unproved replacement text still withhold the page', async t => {
  const read = await gecko(t, unprovedPictures, false);
  for (const name of Object.keys(unprovedPictures)) {
    const { names, plan } = await read(name);
    for (const label of provedLabels) assert.ok(!names.includes(label), `${name}: ${label}`);
    assert.equal(plan, false, name + ': screenshot');
  }
});

test('dark mode withholds text only where the page turns dark', async t => {
  const read = await gecko(t, Object.fromEntries(Object.entries(darkPages).map(([name, [html]]) => [name, html])), true);
  for (const [name, [, readable]] of Object.entries(darkPages)) {
    const { names } = await read(name);
    for (const label of ['Harbour desk', 'Row above']) assert.equal(names.includes(label), Boolean(readable), `${name}: ${label}`);
  }
});

test('a page that is dark in every setting is withheld in light mode as well', async t => {
  const names = ['no declaration', 'meta element, dark only', 'meta element, light only'];
  const read = await gecko(t, Object.fromEntries(names.map(name => [name, darkPages[name][0]])), false);
  assert.ok((await read(names[0])).names.includes('Row above'));
  assert.ok(!(await read(names[1])).names.includes('Row above'));
  assert.ok((await read(names[2])).names.includes('Row above'));
});

for (const dark of [false, true]) {
  test(`frames with a color scheme of their own, system ${dark ? 'dark' : 'light'}`, async t => {
    const read = await gecko(t, framePages, dark);
    const { names } = await read('page');
    assert.equal(names.filter(name => name === 'Shared scheme').length, 1);
    assert.ok(!names.includes('Own scheme'));
    assert.ok(!names.includes('Declared scheme'));
    assert.ok(!(await read('declared')).names.includes('Declared scheme'));
  });
}

for (const dark of [false, true]) {
  test(`a frame from another origin without a background, system ${dark ? 'dark' : 'light'}`, async t => {
    const read = await gecko(t, { ...framePages,
      'outer': '<!doctype html><meta charset="utf-8"><iframe src="OTHER_ORIGIN/shared" width="300" height="70"></iframe>' }, dark);
    assert.equal((await read('outer', true)).names.includes('Shared scheme'), !dark);
  });
}
