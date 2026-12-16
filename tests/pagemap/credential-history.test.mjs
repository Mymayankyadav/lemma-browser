// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const assetRoot = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const mockPort = `
  const receivers = new Map();
  let reply, screenHeld, requestClick;
  const browser = { dom: { openOrClosedShadowRoot: node => node.shadowRoot }, runtime: {
    id: 'credential-history-fixture',
    onMessage: { addListener(callback) { screenHeld = callback; } },
    sendMessage(message) {
      if (message.type === 'lemma-request-click') requestClick = message;
      return Promise.resolve(true);
    },
    connectNative(app) {
      return { onMessage: { addListener(callback) { receivers.set(app, callback); } },
        onDisconnect: { addListener() {} }, disconnect() {},
        postMessage(wire) {
          const message = JSON.parse(wire);
          if (app === 'lemma.page_map' && message.request === 1) reply = message;
        } };
    },
  } };
  async function request(operation, options) {
    reply = undefined;
    await receivers.get('lemma.page_map')({ request: 1, operation, options });
    return reply;
  }
`;
const scripts = [mockPort, ...await Promise.all([
  'input-boundary.js', 'privacy.js', 'page-map.js', 'page-capture.js', 'page-input.js', 'bridge.js',
].map(file => readFile(new URL(file, assetRoot), 'utf8')))];

function native(browser, operation, options = {}) {
  return browser.evaluate(`request(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true);
}

async function read(browser, options = {}) {
  const { ok, data } = await native(browser, 'read', { scope: 'page', ...options });
  assert.equal(ok, true);
  return data;
}

test('Companion and the page map keep distinct native channels for the same request number', async t => {
  const browser = await fixtureBrowser(t, { '/': '<!doctype html><button>Map action</button>' }, scripts);
  await browser.load('/');
  const page = await read(browser);
  assert.ok(page.elements.some(element => element.name === 'Map action'));
  const after = await browser.evaluate(`(async () => {
    await receivers.get('lemma.companion')({request:1, operation:'label', options:{address:location.href}});
    return reply;
  })()`, true);
  assert.equal(after.ok, true);
  assert.deepEqual(after.data, page);
});

test('an invalidated held crop requires a new witness for the original target', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html><style>button { width:120px; height:36px }</style><button>Send fixture</button><button>Other</button>',
  }, scripts);
  await browser.load('/');
  const page = await read(browser);
  const target = page.elements.find(entry => entry.name === 'Send fixture' && entry.role === 'button');
  const other = page.elements.find(entry => entry.name === 'Other' && entry.role === 'button');
  const reference = { ref: target.ref, snapshot: page.id };
  const { data: click } = await native(browser, 'input-prepare', { ...reference, action: 'click' });
  assert.equal((await native(browser, 'hold-request', { token: 'capture-retry', target: { ...reference, name: click.name } })).data, true);
  const crop = { ...reference, rect: click.rect };
  const begin = args => native(browser, 'capture-begin', { requestCrop: true, crop: args }).then(reply => reply.data);
  const end = id => native(browser, 'capture-end', { id }).then(reply => reply.data);
  const first = await begin(crop);
  assert.ok(first);
  await browser.evaluate("document.body.append(document.createElement('br'))");
  assert.equal(await end(first.id), false);
  assert.equal(await begin({ ...crop, ref: other.ref }), null);
  const fresh = await begin(crop);
  assert.ok(fresh);
  assert.notEqual(fresh.id, first.id);
  assert.equal(await end(first.id), false);
  assert.equal(await end(fresh.id), true);
  assert.equal(await end(fresh.id), false);
  assert.equal(await begin(crop), null);
});

test('known credentials remain private after removal, clearing and reclassification in one document', { timeout: 30_000 }, async t => {
  const password = 'FixtureFormerPassword';
  const otp = '731842';
  const reclassified = 'FixtureFormerLabel';
  const values = [password, otp, reclassified];
  const publicMarkup = `<title>Account notice ${password}</title>
    <button aria-label="Open ${password}">Account notice</button>
    <p id="password-echo">${password}</p><p id="otp-echo">${otp}</p><p id="label-echo">${reclassified}</p>
    <input aria-label="Catalogue note"><button>Send public note</button>`;
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html>${publicMarkup}
      <input id="removed" type="password" value="${password}" hidden>
      <input id="cleared" type="hidden" autocomplete="one-time-code" value="${otp}">
      <input id="qualifier" type="hidden" autocomplete="one-time-code" value="${reclassified}">
      <input id="host-value" type="password" hidden>
      <script>document.getElementById('host-value').value = location.hostname;</script>`,
    '/fresh': `<!doctype html>${publicMarkup}`,
  }, scripts);
  const expectMasked = ({ id, sinceLast, ...content }) => {
    assert.equal(content.title, 'Account notice ••••');
    for (const value of values) assert.ok(!JSON.stringify(content).includes(value));
  };

  await browser.load('/');
  const initial = await read(browser);
  expectMasked(initial);
  assert.equal(initial.originVisible, false);
  assert.equal((await native(browser, 'read-validate', { snapshot: initial.id })).data.snapshot, initial.id);
  let previous = initial;
  for (const mutation of [
    "document.getElementById('removed').remove()",
    "document.getElementById('cleared').value = ''",
    "document.getElementById('qualifier').removeAttribute('autocomplete')",
    "document.getElementById('host-value').remove()",
  ]) {
    await browser.evaluate(mutation);
    assert.equal((await native(browser, 'read-validate', { snapshot: previous.id })).data, null);
    const delta = await read(browser, { sinceLast: previous.id });
    assert.equal(delta.sinceLast, previous.id);
    expectMasked(delta);
    previous = delta;
  }

  const current = await read(browser);
  expectMasked(current);
  assert.equal(current.originVisible, false);
  assert.equal(current.url, null);
  assert.equal((await native(browser, 'read-validate', { snapshot: current.id })).data.snapshot, current.id);
  assert.equal((await native(browser, 'capture-begin', { readSnapshot: initial.id })).data, null);
  const { data: capture } = await native(browser, 'capture-begin', { readSnapshot: current.id });
  assert.ok(capture);
  const echoes = await browser.evaluate(`['password-echo', 'otp-echo', 'label-echo'].map(id => {
    const range = document.createRange();
    range.selectNodeContents(document.getElementById(id));
    const rect = range.getBoundingClientRect();
    return [(rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2];
  })`);
  for (const [x, y] of echoes) assert.ok(capture.rectangles.some(([left, top, right, bottom]) =>
    left <= x && x <= right && top <= y && y <= bottom));
  assert.equal((await native(browser, 'capture-end', { id: capture.id })).data, true);

  const options = entry => ({ ref: entry.ref, snapshot: current.id });
  const caption = current.elements.find(entry => entry.name === 'Open ••••');
  const { data: located } = await native(browser, 'input-locate', { ...options(caption), describe: true });
  assert.equal(located.name, 'Open ••••');
  const editor = options(current.elements.find(entry => entry.name === 'Catalogue note'));
  for (const value of values) {
    const { data: prepared } = await native(browser, 'input-prepare', { ...editor, action: 'type', text: `Note ${value}` });
    assert.equal(prepared.sensitive, true);
    assert.equal(prepared.eligible, false);
  }

  const heldTarget = options(current.elements.find(entry => entry.name === 'Send public note'));
  const { data: click } = await native(browser, 'input-prepare', { ...heldTarget, action: 'click' });
  const token = 'fixture-history-hold';
  assert.equal((await native(browser, 'hold-request', { token, target: { ...heldTarget, name: click.name } })).data, true);
  const { data: crop } = await native(browser, 'capture-begin', { requestCrop: true, crop: { ...heldTarget, rect: click.rect } });
  assert.ok(crop);
  assert.equal((await native(browser, 'capture-end', { id: crop.id })).data, true);
  const { data: target } = await native(browser, 'input-validate', { ticket: click.ticket, requestClick: true });
  const [left, top, right, bottom] = target.rect;
  const point = { button: 'left', clickCount: 1, x: (left + right) / 2, y: (top + bottom) / 2 };
  for (const type of ['mousePressed', 'mouseReleased']) await browser.command('Input.dispatchMouseEvent', { ...point, type });
  assert.equal(await browser.evaluate('requestClick.token', true), token);
  await browser.evaluate(`document.getElementById('cleared').value = ${JSON.stringify(otp)}`);
  assert.equal((await native(browser, 'read-validate', { snapshot: current.id })).data, null);
  const page = await browser.evaluate('location.href');
  const fields = values.map(value => ['note', JSON.stringify(value), 'string']);
  const message = { type: 'lemma-mask-held', phase: 'preview', token, page, requestId: 'fixture-held-history',
    url: 'https://catalogue.fixture.invalid/submit', fields };
  const proof = await browser.evaluate(`screenHeld(${JSON.stringify(message)}, {id:'credential-history-fixture'})`, true);
  assert.deepEqual(proof, { requestId: message.requestId, phase: 'preview', cropProof: crop.id,
    masks: values.map(() => [false, true]), sourceVisible: false });
  await browser.evaluate("document.getElementById('cleared').value = 'FixtureNewPrivate'");
  assert.equal(await browser.evaluate(`screenHeld(${JSON.stringify({ ...message, phase: 'release' })},
    {id:'credential-history-fixture'})`, true), undefined);

  await browser.load('/fresh');
  const fresh = await read(browser);
  assert.equal(fresh.title, `Account notice ${password}`);
  assert.ok(fresh.elements.some(entry => entry.name === `Open ${password}`));
  for (const value of values) assert.ok(fresh.elements.some(entry => entry.name === value));
  assert.equal(fresh.originVisible, true);
  assert.equal(fresh.url, await browser.evaluate('location.href'));
});

test('credential history overflow keeps the same document unavailable after the controls are gone', { timeout: 30_000 }, async t => {
  const inputs = Array.from({ length: 128 }, (_, index) =>
    `<input type="password" hidden value="FixtureHistory${index}Suffix">`).join('');
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><title>Public fixture</title><button>Public action</button><div id="entries">${inputs}</div>`,
  }, scripts);
  await browser.load('/');
  const initial = await read(browser);
  assert.equal(initial.title, 'Public fixture');
  await browser.evaluate("document.querySelector('#entries input').value = 'FixtureOverflowSuffix'");
  assert.equal((await native(browser, 'read', { scope: 'page' })).ok, false);
  await browser.evaluate("document.getElementById('entries').remove()");
  assert.equal((await native(browser, 'read', { scope: 'page' })).ok, false);
  assert.equal((await native(browser, 'read-validate', { snapshot: initial.id })).data, null);
  assert.equal((await native(browser, 'input-origins')).data, null);
  assert.equal((await native(browser, 'screenshot-mask')).data, null);
  await browser.load('/');
  assert.equal((await read(browser)).title, 'Public fixture');
});
