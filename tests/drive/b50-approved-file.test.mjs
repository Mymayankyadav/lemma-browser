// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const base = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = [
  "Object.defineProperty(Element.prototype, 'openOrClosedShadowRoot', { get() { return this.shadowRoot; } });",
  ...await Promise.all(['input-boundary', 'privacy', 'page-map', 'page-input'].map(file =>
    readFile(new URL(file + '.js', base), 'utf8'))),
];
const origin = 'https://admissions.example';
const payload = Buffer.from('Inert test transcript');
const digest = bytes => createHash('sha256').update(bytes).digest('hex');
const html = `<!doctype html><meta charset="utf-8"><link rel="icon" href="data:,">
<form action="/receive?course=1" method="post">
<label for="record">Transcript</label>
<input id="record" name="transcript" type="file" accept=".pdf" aria-describedby="reply">
<input id="photo" type="file" accept="image/*">
<output id="reply" role="status">Select a document</output>
</form><script>
const field = document.querySelector('#record');
const events = [];
for (const type of ['submit','click','input','change']) document.addEventListener(type, e => {
  events.push([e.type,e.target.id]);
  if (e.type === 'submit') e.preventDefault();
  if (e.type === 'change') document.querySelector('#reply').textContent = 'Transcript attached';
});
</script>`;

async function fixture(t) {
  const browser = await fixtureBrowser(t, {}, scripts);
  // Fulfill this synthetic HTTPS document locally. No request or file goes to an outside site.
  await browser.command('Fetch.enable', { patterns: [{ urlPattern: origin + '/*' }] });
  const request = browser.event('Fetch.requestPaused');
  const loaded = browser.event('Page.loadEventFired');
  const navigation = browser.command('Page.navigate', { url: origin + '/apply' });
  const { requestId } = await request;
  await browser.command('Fetch.fulfillRequest', { requestId, responseCode: 200,
    responseHeaders: [{ name: 'Content-Type', value: 'text/html; charset=utf-8' }],
    body: Buffer.from(html).toString('base64') });
  await navigation;
  await loaded;
  const call = (op, args) => browser.evaluate(`lemmaPageInput.approvedFile('${op}', ${JSON.stringify(args)})`, true);
  const read = () => browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  async function probe(overrides = {}) {
    const map = await read();
    const refs = map.elements.filter(row => row.type === 'file').map(row => row.ref);
    const plan = { origin, frame: 'top', field: 'transcript', recipient: 'admissions', ticket: randomUUID(),
      name: 'document.pdf', mimeType: 'application/pdf', size: payload.length, sha256: digest(payload),
      snapshot: map.id, refs, expires: Date.now() + 60_000, ...overrides };
    const op = (name, options) => call(name, { ticket: plan.ticket, ...options });
    return { plan, proof: await call('probe', plan), op,
      chunk: (bytes = payload, offset = 0) => op('chunk', { offset, bytes: bytes.toString('base64') }) };
  }
  return { browser, probe, read };
}

test('one approved file reaches only the named control and needs a fresh isolated observation', async t => {
  const { browser, probe, read } = await fixture(t);
  const { plan, op, chunk, proof } = await probe();
  assert.equal(proof.type, 'file');
  assert.equal(proof.action, origin + '/receive');
  assert.equal(proof.field, 'transcript');
  assert.equal((await chunk(payload.subarray(0, 5))).accepted, true);
  assert.equal((await chunk(payload.subarray(5), 5)).accepted, true);
  assert.equal((await op('commit')).assigned, true);
  assert.deepEqual(await browser.evaluate('events'), [['input', 'record'], ['change', 'record']]);
  assert.equal(await browser.evaluate("document.querySelector('#photo').files.length"), 0);
  assert.equal(await op('verify', { snapshot: plan.snapshot }), null);
  const fresh = await read();
  const evidence = await op('verify', { snapshot: fresh.id });
  assert.deepEqual([evidence.count, evidence.name, evidence.size, evidence.acknowledgement],
    [1, plan.name, plan.size, 'Transcript attached']);
  assert.equal(await op('commit'), null);
  assert.equal(JSON.stringify(fresh).includes(plan.name), false);
  assert.equal(JSON.stringify(fresh).includes(plan.ticket), false);
  assert.equal(JSON.stringify(fresh).includes(plan.sha256), false);
  const files = fresh.elements.filter(row => row.type === 'file');
  assert.equal(files.length, 2);
  assert.ok(files.every(row => row.name === 'Sensitive field' && !row.states.filled));
  await op('retire');
  assert.equal(await op('verify', { snapshot: fresh.id }), null);
});

test('generic commands cannot assign files and an invalid binding reaches no setter', async t => {
  const { browser, probe } = await fixture(t);
  for (const mismatch of [{ origin: 'https://other.example' }, { frame: 'https://other.example' },
    { field: 'record' }, { field: '#record' }, { refs: [] }, { expires: 0 }, { snapshot: '11111:7' },
    { name: 'document.jpg', mimeType: 'image/jpeg' }]) {
    const { proof, op } = await probe(mismatch);
    assert.equal(proof, null);
    await op('retire');
  }
  const { chunk, plan, proof, op } = await probe();
  const args = JSON.stringify({ snapshot: plan.snapshot, ref: proof.ref, action: 'click' });
  assert.notEqual(await browser.evaluate(`lemmaPageInput.handle('input-prepare', ${args}, () => {})?.eligible`, true), true);
  assert.equal(await browser.evaluate(`lemmaPageInput.handle('input-approved-file-commit', ${args})`, true), null);
  assert.equal(await chunk(Buffer.alloc(payload.length)), null);
  assert.equal(await op('commit'), null);
  assert.deepEqual(await browser.evaluate('events'), []);
  assert.equal(await browser.evaluate('field.files.length'), 0);
});

test('recheck the live node, unique field, declared limits and entire form action before effect', async t => {
  const { browser, probe } = await fixture(t);
  const mutations = [
    "field.form.action='/receive?course=2'", "field.name='other'", 'field.disabled=true',
    "field.accept='image/png'", "field.dataset.maxBytes='1'", "field.labels[0].textContent='Passport'",
    "field.after(field.cloneNode())", "const dup=field.cloneNode();dup.hidden=true;field.after(dup)",
    "field.replaceWith(field.cloneNode())",
  ];
  for (const mutation of mutations) {
    const { chunk, proof, op } = await probe();
    assert.ok(proof);
    await chunk();
    await browser.evaluate(`(() => { ${mutation}; })()`);
    assert.equal((await op('commit'))?.assigned, false, mutation);
    assert.deepEqual(await browser.evaluate('events'), []);
    await op('retire');
    if (mutation === mutations.at(-1)) break;
    await browser.evaluate(`(() => {
      for (const input of document.querySelectorAll('[id=record]')) if (input !== field) input.remove();
      field.name='transcript';field.form.action='/receive?course=1';field.disabled=false;
      field.accept='.pdf';delete field.dataset.maxBytes;field.labels[0].textContent='Transcript';
    })()`);
  }
});

test('classification keeps the node and action stable across reads and distinguishes replacements', async t => {
  const { browser, probe } = await fixture(t);
  async function anchor() {
    const { proof, op } = await probe();
    await op('retire');
    return proof.anchor;
  }
  const first = await anchor();
  assert.equal(await anchor(), first);
  await browser.evaluate("field.form.action='/receive?course=2'");
  const redirected = await anchor();
  assert.notEqual(redirected, first);
  await browser.evaluate("field.replaceWith(field.cloneNode())");
  assert.notEqual(await anchor(), redirected);
});

for (const [name, mutation] of [
  ['identical name and size with a different File object', `const dt = new DataTransfer();
    dt.items.add(new File([new Uint8Array(field.files[0].size)], field.files[0].name)); field.files = dt.files;`],
  ['a detached control', 'field.remove()'],
  ['a different form action', "field.form.action='/alternate'"],
  ['an erased selection', "field.value=''"],
]) test('a possible effect is unverifiable after ' + name, async t => {
  const { browser, probe, read } = await fixture(t);
  const { chunk, op } = await probe();
  await chunk();
  assert.equal((await op('commit')).assigned, true);
  await browser.evaluate(`(() => { ${mutation} })()`);
  assert.equal(await op('verify', { snapshot: (await read()).id }), null);
  assert.equal(await op('commit'), null);
  await op('retire');
});

test('zero-byte assignment is verified with the digest of zero bytes', async t => {
  const { probe, read } = await fixture(t);
  const empty = Buffer.alloc(0);
  const { op, chunk } = await probe({ size: 0, sha256: digest(empty) });
  assert.equal((await chunk(empty)).accepted, true);
  assert.equal((await op('commit')).assigned, true);
  assert.equal((await op('verify', { snapshot: (await read()).id })).size, 0);
  await op('retire');
});

test('read-only reconciliation requires the original unexpired ticket and exact live File object', async t => {
  const { browser, probe, read } = await fixture(t);
  const first = await probe();
  await first.chunk();
  assert.equal((await first.op('commit')).assigned, true);
  await first.op('retire');
  const original = { expires:first.plan.expires, witness:first.plan.ticket };
  assert.equal((await probe({ ...original, witness:randomUUID() })).proof, null);
  assert.equal((await probe({ ...original, expires:original.expires + 1 })).proof, null);
  const check = await probe(original);
  assert.equal(check.proof.anchor, first.proof.anchor);
  assert.equal(await check.chunk(), null);
  assert.equal(await check.op('commit'), null);
  const snapshot = (await read()).id;
  assert.equal((await check.op('verify', { snapshot })).acknowledgement, 'Transcript attached');
  await check.op('retire');
  assert.deepEqual(await browser.evaluate('events'), [['input', 'record'], ['change', 'record']]);
  await browser.evaluate(`(() => {
    const file = field.files[0], replacement = new DataTransfer();
    replacement.items.add(new File([file], file.name, { type:file.type }));
    field.files = replacement.files;
  })()`);
  assert.equal((await probe(original)).proof, null);
});

const frameHub = await readFile(new URL('frame-hub.js', base), 'utf8');
const bridge = await readFile(new URL('bridge.js', base), 'utf8');
const remoteOrigin = 'https://files.admissions.example';

async function appendFrame(browser, site, markup = html) {
  await browser.command('Fetch.enable', { patterns: [{ urlPattern: site + '/*' }] });
  const request = browser.event('Fetch.requestPaused');
  const ready = browser.evaluate(`new Promise(resolve => {
    const owner = document.createElement('iframe');
    owner.width = 720;
    owner.height = 180;
    owner.onload = () => resolve(true);
    owner.src = '${site}/child';
    document.body.append(owner);
  })`);
  const { requestId } = await request;
  await browser.command('Fetch.fulfillRequest', { requestId, responseCode: 200,
    responseHeaders: [{ name: 'Content-Type', value: 'text/html; charset=utf-8' }],
    body: Buffer.from(markup).toString('base64') });
  await ready;
}

// Only the WebExtension transport is simulated. Use the real hub, maps, DOM and FileList setter.
const ports = frameHub + `
let connect, send, held;
const topSender = { id: 'fixture', tab: { id: 1 }, frameId: 0, url: '${origin}/apply' };
installFrameHub({ runtime: { id: topSender.id, onConnect: { addListener: fn => connect = fn },
  onMessage: { addListener: fn => send = fn } } });
function childPort(frameId) {
  let deliver, answer;
  const sender = { ...topSender, frameId, url: location.origin + '/child' };
  connect({ name: 'lemma-frame', sender,
    onDisconnect: { addListener() {} }, onMessage: { addListener: fn => answer = fn },
    postMessage(message) {
      if (message.op === 'approved-file' && message.options.operation === 'commit') {
        held = () => deliver(message);
      } else deliver(message);
    },
  });
  return { onDisconnect: { addListener() {} }, onMessage: { addListener: fn => deliver = fn },
    postMessage: message => answer(message) };
}
`;

async function localChild(t) {
  const f = await fixture(t);
  await appendFrame(f.browser, origin);
  await f.browser.evaluate(ports + `
    const owner = document.querySelector('iframe');
    const child = owner.contentDocument.querySelector('#record');
    const received = [];
    for (const type of ['input', 'change']) child.addEventListener(type, e => received.push(e.type));
    let id = 7;
    globalThis.browser = { runtime: { getFrameId: frame => frame === owner ? id : -1,
      sendMessage: message => send(message, topSender) } };
    childPort(id);
  `, true);
  return f;
}

test('the canonical HTTPS child origin binds only the authenticated local child, never top', async t => {
  const { browser, probe, read } = await localChild(t);
  const map = await read();
  const files = map.elements.filter(row => row.type === 'file');
  assert.equal(files.filter(row => !row.frame).length, 2);
  assert.equal(files.filter(row => row.frame === origin).length, 2);
  const topRefs = files.filter(row => !row.frame).map(row => row.ref);
  const childRefs = files.filter(row => row.frame === origin).map(row => row.ref);
  assert.equal((await probe({ frame: origin, refs: topRefs })).proof, null);
  assert.equal((await probe({ frame: origin + '/' })).proof, null);
  const { plan, op, proof, chunk } = await probe({ frame: origin, refs: childRefs });
  assert.equal(proof.frame, origin);
  assert.equal(proof.action, origin + '/receive');
  assert.equal((await chunk()).accepted, true);
  assert.equal((await op('commit')).assigned, true);
  assert.deepEqual(await browser.evaluate('[child.files.length,received]', true), [1, ['input', 'change']]);
  assert.deepEqual(await browser.evaluate('[field.files.length,events]'), [0, []]);
  const fresh = await read();
  const evidence = await op('verify', { snapshot: fresh.id });
  assert.equal(evidence.name, plan.name);
  assert.equal(evidence.acknowledgement, 'Transcript attached');
  await op('retire');
  await browser.evaluate('owner.remove()', true);
  assert.equal((await probe({ frame: origin })).proof, null);
});

test('a changed local route, control, visibility or attachment refuses before assignment', async t => {
  const { browser, probe } = await localChild(t);
  for (const change of ['id = 8', "child.form.action = '/different'", 'owner.hidden = true',
    'owner.remove()']) {
    const { op, proof, chunk } = await probe({ frame: origin });
    assert.ok(proof, change);
    assert.equal((await chunk()).accepted, true);
    await browser.evaluate(change, true);
    assert.equal((await op('commit')).assigned, false, change);
    assert.deepEqual(await browser.evaluate('[child.files.length,received]', true), [0, []]);
    assert.deepEqual(await browser.evaluate('[field.files.length,events]'), [0, []]);
    await op('retire');
    await browser.evaluate(`id = 7; owner.hidden = false; child.form.action = '/receive?course=1'`, true);
  }
});

for (const connected of [true, false]) test('an empty same-origin sibling blocks local assignment ' +
    (connected ? 'at the hub' : 'even before connecting'), async t => {
  const { browser, probe } = await localChild(t);
  const { op, proof, chunk } = await probe({ frame: origin });
  assert.ok(proof);
  assert.equal((await chunk()).accepted, true);
  if (connected) await browser.evaluate('childPort(8); true', true);
  else await appendFrame(browser, origin, '<!doctype html><p>No controls here</p>');
  assert.equal((await op('commit')).assigned, false);
  assert.deepEqual(await browser.evaluate('[child.files.length,received]', true), [0, []]);
  assert.deepEqual(await browser.evaluate('[field.files.length,events]'), [0, []]);
  await op('retire');
});

for (const duplicate of [false, true]) test('held child commit ' + (duplicate
  ? 'refuses a second authenticated route without a file field' : 'assigns once with one live route'), async t => {
  const { browser } = await fixture(t);
  await appendFrame(browser, remoteOrigin);
  const { frameTree } = await browser.command('Page.getFrameTree');
  const { executionContextId } = await browser.command('Page.createIsolatedWorld', {
    frameId: frameTree.childFrames[0].frame.id, worldName: 'lemma-fixture',
  });
  async function child(expression) {
    const { result, exceptionDetails } = await browser.command('Runtime.evaluate', {
      expression, contextId: executionContextId, awaitPromise: true, returnByValue: true,
    });
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
  }
  await child(ports + `
    const sender = { ...topSender, frameId: 7, url: location.href };
    let assignments = 0;
    const control = HTMLInputElement.prototype;
    const files = Object.getOwnPropertyDescriptor(control, 'files');
    Object.defineProperty(control, 'files', { ...files, set(value) { assignments++; files.set.call(this, value); } });
    const received = [];
    for (const type of ['input', 'change']) document.addEventListener(type, e => received.push(e.type));
    const lemmaPageSettle = { start() {}, stop() {} };
    globalThis.browser = { runtime: { id: sender.id, connect: () => childPort(7),
      onMessage: { addListener() {} }, sendMessage: message => send(message, sender) } };
    ${bridge}
  `);
  const { frames: [{ reply, documentId }] } = await child("send({type:'lemma-frame-read',frames:[7]},topSender)");
  const plan = { origin, frame: remoteOrigin, field: 'transcript', recipient: 'admissions', ticket: randomUUID(),
    name: 'document.pdf', mimeType: 'application/pdf', size: payload.length, sha256: digest(payload),
    snapshot: reply.id, refs: reply.elements.filter(row => row.type === 'file').map(row => row.ref),
    expires: Date.now() + 60_000 };
  const call = (operation, options) => `send(${JSON.stringify({ type: 'lemma-frame-file', documentId, frameId: 7,
    origin: remoteOrigin, operation, options: { ticket: plan.ticket, ...options } })}, topSender)`;
  assert.equal((await child(call('probe', plan))).data.frame, remoteOrigin);
  assert.equal((await child(call('chunk', { offset: 0, bytes: payload.toString('base64') }))).data.accepted, true);
  assert.equal(await child(`const pending = ${call('commit')}; typeof held`), 'function');
  assert.deepEqual(await child("[assignments, document.querySelector('#record').files.length, received]"), [0, 0, []]);
  if (duplicate) await child('childPort(8); true');
  const outcome = await child('held(); pending');
  assert.equal(outcome.data.assigned, !duplicate);
  assert.deepEqual(await child("[assignments, document.querySelector('#record').files.length, received]"),
    duplicate ? [0, 0, []] : [1, 1, ['input', 'change']]);
  assert.deepEqual(await browser.evaluate('[field.files.length,events]'), [0, []]);
  assert.equal((await child(call('retire'))).ok, true);
});
