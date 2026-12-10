// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { randomUUID } from 'node:crypto';
import { fixtureBrowser } from '../browser-fixture.mjs';

const b12 = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const secure = new URL('../../secure-fill/web/', import.meta.url);
const overrides = JSON.parse(await readFile(new URL('../../secure-fill/page-map-overrides.json', import.meta.url), 'utf8'));
const scripts = await Promise.all([
  [b12, 'input-boundary.js'], [b12, 'privacy.js'], [secure, 'fill-fields.js'],
  [b12, 'page-map.js'], [b12, 'page-capture.js'], [b12, 'page-input.js'], [secure, 'secure-input.js'],
].map(async ([root, file]) => {
  let script = await readFile(new URL(file, root), 'utf8');
  for (const [before, after] of Object.entries(overrides[file] ?? {})) {
    assert.equal(script.split(before).length, 2, file);
    script = script.replace(before, () => after);
  }
  return script;
}));

const html = await readFile(new URL('./fixtures/fill.html', import.meta.url), 'utf8');
const shadowSupport = 'Object.defineProperty(Element.prototype,"openOrClosedShadowRoot",{get(){return this.shadowRoot;}});';
const autofillActor = (await readFile(new URL('native-autofill.sys.mjs', secure), 'utf8'))
  .replaceAll('export function ', 'function ');

// Chromium fixtures exercise the secure proof protocol with its own native edit.
// The Android device suite exercises the Gecko system-group implementation.
const chromiumEditor = `
  Object.defineProperty(globalThis, 'lemmaNativeRenderer', { value: () => 'e1111111-b222-4333-a444-b55555555555' });
  let fixtureProofAvailable = true;
  let beforeFixtureEdit = () => {};
  Object.defineProperty(globalThis, 'lemmaNativeEditor', { value(elements, documents, nonce, text, canEdit) {
    const ownsRoute = () => fixtureProofAvailable && document.lemmaInputBoundary.captures() &&
      elements.every((node, index) => node.ownerDocument === documents[index] && node.isConnected &&
        (index === elements.length - 1 || node.contentDocument === documents[index + 1]));
    if (!ownsRoute()) return 'sensitive';
    if (text === undefined) return nonce;
    if (!canEdit()) return false;
    beforeFixtureEdit();
    if (!ownsRoute() || !canEdit()) return false;
    return documents.at(-1).execCommand('insertText', false, text);
  } });
`;

const chromiumAutofill = `
  const Cu = {
    unwaiveXrays(value) { return value; },
    exportFunction(fn, sandbox, { defineAs }) { Object.defineProperty(sandbox, defineAs, { value: fn }); },
  };
  const ChromeUtils = { importESModule() { return { FormLikeFactory: {
    createFromField: field => ({ elements: [field] }), createFromForm: form => ({ elements: Array.from(form.elements) }),
  } }; } };
  let fixtureUUID;
  const fixtureActor = {
    _autofillInfos: new WeakMap(), _autofillElements: new Map(), onFocus() {},
    async addElement(form) {
      const field = form.elements.find(element => element.type === 'password');
      fixtureUUID = crypto.randomUUID();
      this._autofillInfos.set(field, { uuid: fixtureUUID });
      const reference = new WeakRef(field);
      this._autofillElements.set(fixtureUUID, { get() { return reference.deref(); } });
    },
  };
  Object.defineProperty(window, 'windowGlobalChild', { value: { getActor() { return fixtureActor; } } });
  Object.defineProperty(window, 'windowRoot', { value: window, configurable: true });
  Object.defineProperty(Node.prototype, 'ownerGlobal', { get() { return this.ownerDocument?.defaultView; } });
  Object.defineProperty(Event.prototype, 'originalTarget', { get() { return this.composedPath()[0]; } });
  Object.defineProperty(HTMLInputElement.prototype, 'editor', { get() { return { composing: false }; } });
  const editType = Object.getOwnPropertyDescriptor(InputEvent.prototype, 'inputType').get;
  let applyingDataset = false;
  Object.defineProperty(InputEvent.prototype, 'inputType', { get() {
    const type = editType.call(this);
    return applyingDataset && type === 'insertText' ? 'insertReplacementText' : type;
  } });
  ${autofillActor}
  installSecureAutofill(globalThis, document);
  function acceptsFixtureDataset() { return Boolean(fixtureActor._autofillElements.get(fixtureUUID)?.get()); }
  function applyFixtureDataset() {
    if (!acceptsFixtureDataset()) return false;
    applyingDataset = true;
    try { return document.execCommand('insertText', false, 'SyntheticFixturePassword'); }
    finally { applyingDataset = false; }
  }
`;

async function fixture(t, pages = { '/': html }, asyncMap = false) {
  const pageScripts = [...scripts];
  if (asyncMap) {
    pageScripts.splice(-1, 0, `{
      const read = lemmaPageMap.read;
      lemmaPageMap.read = options => Promise.resolve().then(() => read(options));
    }`);
  }
  const browser = await fixtureBrowser(t, pages, [shadowSupport, chromiumEditor, chromiumAutofill, ...pageScripts]);
  await browser.load('/');
  const isolated = expression => browser.evaluate(expression, true);
  function read(scope = 'page', enabled = true) {
    return isolated(`lemmaPageMap.read({scope:'${scope}',secureFill:${enabled}})`);
  }
  async function ref(selector) {
    return isolated(`(async () => {
      const page = await lemmaPageMap.read({scope:'page', secureFill:true});
      const item = page.elements.find(entry => lemmaPageMap.currentTarget(entry.ref, page.id)?.node.matches(${JSON.stringify(selector)}));
      return item && { ref:item.ref, snapshot:page.id, kind:item.name === 'Password field' ? 'password' : 'code' };
    })()`);
  }
  async function op(name, options) {
    if (name.endsWith('commit')) options = { budgetMillis: 1_200, ...options };
    return isolated(`lemmaPageInput.handle('input-secure-${name}',${JSON.stringify(options)})`);
  }
  async function prove(ticket, index) {
    const nonce = randomUUID();
    const proof = await op('prove', { ticket, index, nonce });
    if (proof) assert.deepEqual(proof, { ticket, nonce });
    return proof && { ...proof, index };
  }
  async function fillCode(target, code) {
    const { ticket } = await op('prepare', await ref(target));
    assert.equal(await op('start', { ticket, count: code.length }), true);
    for (const [index, digit] of Array.from(code).entries()) {
      const proof = await prove(ticket, index);
      assert.ok(proof);
      assert.equal(await op('commit', { ...proof, digit: Number(digit) }), true);
    }
    assert.equal(await op('clear', { ticket }), true);
  }
  return { browser, isolated, read, ref, op, prove, fillCode };
}

test('the opted-in map identifies exact and English/Hindi numeric fields, and 4–8 split boxes', async t => {
  const { ref, op, read } = await fixture(t);
  const ordinary = await read('page', false);
  const numeric = ordinary.elements.find(entry => entry.name === 'Code' && entry.type === 'number');
  assert.ok(numeric);
  assert.equal(numeric.value, undefined);
  assert.equal(ordinary.elements.filter(entry => entry.name === 'One-time code' && entry.role === 'textbox').length, 0);
  const page = await read();
  assert.equal(page.elements.filter(entry => entry.name === 'One-time code').length, 17);
  assert.equal(page.elements.filter(entry => entry.name === 'Password field').length, 1);
  for (const selector of ['#explicit', '#english', '#hindi', '#masked-english', '#masked-hindi']) {
    assert.equal((await op('prepare', await ref(selector))).boxes, 1);
  }
  assert.equal((await op('prepare', await ref('#first'))).boxes, 4);
  assert.equal((await op('prepare', await ref('#eight > :last-child'))).boxes, 8);
  assert.equal((await op('prepare', await ref('#password'))).boxes, 1);
  assert.equal(await op('prepare', await ref('#ordinary')), null);
  assert.equal(await op('prepare', await ref('#postal')), null);
  assert.equal(await op('prepare', await ref('#card-security')), null);
});

test('masked English and Hindi OTP fields receive code input and stay private', async t => {
  const { browser, ref, op, fillCode, read } = await fixture(t);
  for (const selector of ['#masked-english', '#masked-hindi']) {
    const target = await ref(selector);
    assert.equal(target.kind, 'code');
    assert.equal(await op('prepare', { ...target, kind: 'password' }), null);
    await fillCode(selector, '5937');
    assert.equal(await browser.evaluate(`document.querySelector(${JSON.stringify(selector)}).value`), '5937');
  }
  assert.doesNotMatch(JSON.stringify(await read()), /5937/);
  assert.equal(await browser.evaluate("document.querySelector('#password').value"), '');
});

test('an asynchronous page map still identifies and prepares secure fields', async t => {
  const { read, ref, op } = await fixture(t, { '/': html }, true);
  assert.ok((await read()).elements.some(entry => entry.name === 'One-time code' && entry.role === 'textbox'));
  assert.equal((await op('prepare', await ref('#explicit'))).boxes, 1);
});

test('a masked OTP classification change appears in sinceLast with the full-read label', async t => {
  const { browser, isolated, ref, read } = await fixture(t, { '/': html }, true);
  const target = await ref('#masked-english');
  assert.equal(target.kind, 'code');
  let sinceLast = target.snapshot;
  for (const [mode, name] of [['text', 'Password field'], ['numeric', 'One-time code']]) {
    await browser.evaluate(`document.querySelector('#masked-english').inputMode = ${JSON.stringify(mode)}`);
    const options = { scope: 'page', secureFill: true, sinceLast };
    const delta = await isolated(`lemmaPageMap.read(${JSON.stringify(options)})`);
    assert.equal(delta.sinceLast, sinceLast);
    const changed = delta.elements.find(entry => entry.ref === target.ref);
    assert.ok(changed, 'the reclassified field must appear in the delta');
    assert.equal(changed.name, name);
    assert.equal(changed.value, '••••');
    assert.deepEqual(changed, (await read()).elements.find(entry => entry.ref === target.ref));
    const unchanged = await isolated(`lemmaPageMap.read(${JSON.stringify({ ...options, sinceLast: delta.id })})`);
    assert.ok(!unchanged.elements.some(entry => entry.ref === target.ref));
    sinceLast = unchanged.id;
  }
});

test('labelled split codes fill through field wrappers in document order', async t => {
  const labelBoxes = type => Array.from({ length: 6 }, (_, index) =>
    `<label><span>Digit ${index + 1}</span><input maxlength="1" type="${type}"></label>`).join('');
  const { browser, fillCode, op, ref, read } = await fixture(t, {
    '/': `<!doctype html><style>input {width:24px}</style>
      <fieldset id="mobile"><legend>Verification code</legend>${labelBoxes('tel')}</fieldset>
      <fieldset id="message"><legend>एक बार का कोड</legend>${labelBoxes('text')}</fieldset>
      <fieldset id="post"><legend>Postal code</legend>${labelBoxes('tel')}</fieldset>`,
  });
  const page = await read();
  assert.equal(page.elements.filter(entry => entry.name === 'One-time code').length, 12);
  assert.equal(await op('prepare', await ref('#post input')), null);
  for (const group of ['mobile', 'message']) {
    await fillCode(`#${group} label:nth-of-type(3) input`, '593718');
    assert.equal(await browser.evaluate(`Array.from(document.querySelectorAll('#${group} input'), input => input.value).join('')`), '593718');
  }
});

test('renames, reparenting, movement and cross-origin frames invalidate the exact field', async t => {
  const { browser, op, ref, read } = await fixture(t, {
    '/': html + '<iframe id="foreign" sandbox="allow-scripts" src="/foreign"></iframe>',
    '/foreign': '<input autocomplete="one-time-code" aria-label="Foreign fixture code">',
  });
  const verifyChange = async (selector, change) => {
    const { ticket } = await op('prepare', await ref(selector));
    assert.equal(await op('current', { ticket }), true);
    await browser.evaluate(change);
    assert.equal(await op('current', { ticket }), null);
    assert.equal(await op('start', { ticket, count: 4 }), null);
  };
  await verifyChange('#explicit', "document.querySelector('#explicit').name = 'other'");
  await verifyChange('#english', "document.querySelector('#english').style.transform = 'translateX(20px)'");
  await verifyChange('#first', "document.querySelector('#eight').append(document.querySelector('#first'))");
  const page = await read();
  const frame = page.elements.find(entry => entry.opaque);
  assert.ok(frame);
  assert.equal(await op('prepare', { ref: frame.ref, snapshot: page.id, kind: 'code' }), null);
  assert.doesNotMatch(JSON.stringify(page), /Foreign fixture code/);
});

test('trusted edits fill the approved field and split boxes, and the captured pixels are masked', async t => {
  const { browser, isolated, fillCode, read } = await fixture(t);
  const code = '5937';
  await fillCode('#explicit', code);
  assert.equal(await browser.evaluate("document.querySelector('#explicit').value"), code);
  assert.equal(await browser.evaluate("document.querySelector('#receipt').textContent"), 'Entered ' + code);
  const mapped = await read();
  assert.doesNotMatch(JSON.stringify(mapped), new RegExp(code));
  assert.ok(mapped.elements.some(entry => entry.name === 'One-time code' && entry.value === '••••' && entry.states.filled));

  const plan = await isolated('lemmaPageCapture.begin()');
  assert.ok(plan);
  const { data } = await browser.command('Page.captureScreenshot', { format: 'png' });
  assert.equal(await isolated(`(async () => {
    const image = new Image();
    image.src = 'data:image/png;base64,${data}';
    await image.decode();
    const canvas = new OffscreenCanvas(image.width, image.height);
    const ctx = canvas.getContext('2d');
    ctx.drawImage(image, 0, 0);
    const box = document.querySelector('#explicit').getBoundingClientRect();
    const pixel = ctx.getImageData(Math.round((box.left + box.right) / 2), Math.round((box.top + box.bottom) / 2), 1, 1).data;
    return ${JSON.stringify(plan.color)}.every((channel, index) => Math.abs(channel - pixel[index]) <= 2);
  })()`), true);
  assert.equal(await isolated(`lemmaPageCapture.end(${JSON.stringify(plan.id)})`), true);
  await fillCode('#first', code);
  assert.equal(await browser.evaluate("Array.from(document.querySelectorAll('#boxes input'), input => input.value).join('')"), code);
  await fillCode('#english', '2468');
  assert.equal(await browser.evaluate("document.querySelector('#english').value"), '2468');
  assert.doesNotMatch(JSON.stringify(await read()), /5937|2468/);
});

test('a changed focus after editor validation cannot receive the pending digit', async t => {
  const { browser, op, prove, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  const proof = await prove(ticket, 0);
  assert.ok(proof);
  await browser.evaluate("document.querySelector('#ordinary').focus()");
  assert.equal(await op('commit', { ...proof, digit: 9 }), false);
  assert.equal(await browser.evaluate("document.querySelector('#ordinary').value"), '');
  assert.equal(await browser.evaluate("document.querySelector('#explicit').value"), '');
});

test('the native edit rechecks the live capture witness and refuses a withdrawn proof', async t => {
  const { browser, isolated, op, prove, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  const proof = await prove(ticket, 0);
  assert.ok(proof);
  await isolated('fixtureProofAvailable = false');
  assert.equal(await op('commit', { ...proof, digit: 9 }), false);
  assert.equal(await browser.evaluate("document.querySelector('#explicit').value"), '');
  await isolated('fixtureProofAvailable = true');
  assert.equal(await op('commit', { ...proof, digit: 9 }), false);
});

test('the native edit refuses a field changed before the synchronous edit', async t => {
  const { browser, isolated, op, prove, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  const proof = await prove(ticket, 0);
  assert.ok(proof);
  await isolated("beforeFixtureEdit = () => document.querySelector('#explicit').name = 'changed'");
  assert.equal(await op('commit', { ...proof, digit: 5 }), false);
  assert.equal(await browser.evaluate("document.querySelector('#explicit').value"), '');
});

test('the final native digit cannot apply after its authorization deadline', async t => {
  const { browser, isolated, op, prove, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  const proof = await prove(ticket, 0);
  assert.ok(proof);
  await isolated(`beforeFixtureEdit = () => {
    globalThis.fixtureEditRan = true;
    const afterDeadline = performance.now() + 1_000;
    Object.defineProperty(performance, 'now', { value: () => afterDeadline });
  }`);
  assert.equal(await op('commit', { ...proof, digit: 5, budgetMillis: 900 }), false);
  assert.equal(await isolated('fixtureEditRan'), true);
  assert.equal(await browser.evaluate("document.querySelector('#explicit').value"), '');
});

test('a revoked ticket after a same-document change leaves the owner keyboard available', async t => {
  const { browser, op, prove, ref, read } = await fixture(t, { '/': html, '/fragment-change': html });
  await browser.load('/fragment-change');
  const { ticket } = await op('prepare', await ref('#explicit'));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  const proof = await prove(ticket, 0);
  assert.ok(proof);
  assert.equal(await op('commit', { ...proof, digit: 5 }), true);
  assert.equal(await browser.evaluate('location.hash'), '#changed-while-filling');
  assert.equal(await browser.evaluate("document.activeElement.id"), 'ordinary');
  assert.equal(await prove(ticket, 1), null);
  assert.equal(await op('clear', { ticket }), true);
  await browser.command('Input.insertText', { text: '7' });
  assert.equal(await browser.evaluate("document.querySelector('#ordinary').value"), '7');
  const page = await read();
  const ownerField = page.elements.find(entry => entry.role === 'textbox' && entry.name === 'Darkroom code');
  assert.equal(ownerField.states.filled, true);
});

test('an altered or cleared approved field closes every page-data export', async t => {
  const { browser, isolated, read, fillCode } = await fixture(t);
  await fillCode('#explicit', '5937');
  await browser.evaluate("document.querySelector('#explicit').value = '4762'");
  assert.equal(await browser.evaluate("document.querySelector('#receipt').textContent"), 'Entered 5937');
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
  assert.equal(await isolated('lemmaPageMap.redactionSecrets()'), null);
  assert.equal(await isolated('lemmaPageCapture.begin()'), null);
  await browser.evaluate("document.querySelector('#explicit').remove()");
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
});

test('an in-flight digit invalidates previously screened reads and held requests', async t => {
  const { isolated, read, op, prove, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  const snapshot = JSON.stringify((await read()).id);
  assert.ok(await isolated(`lemmaPageMap.validateRead(${snapshot})`));
  assert.ok(await isolated(`lemmaPageMap.heldRedactionSecrets(${snapshot})`));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  const proof = await prove(ticket, 0);
  assert.ok(proof);
  await isolated(`beforeFixtureEdit = () => {
    globalThis.fixturePublications = [lemmaPageMap.validateRead(${snapshot}), lemmaPageMap.heldRedactionSecrets(${snapshot})];
  }`);
  assert.equal(await op('commit', { ...proof, digit: 5 }), true);
  assert.deepEqual(await isolated('fixturePublications'), [null, null]);
  assert.equal(await isolated(`lemmaPageMap.validateRead(${snapshot})`), null);
});

test('approved values are used for redaction without surviving in credential history', async t => {
  const { browser, isolated, read, fillCode } = await fixture(t);
  await fillCode('#explicit', '5937');
  await browser.evaluate("document.querySelector('#password').value = 'SyntheticMirror5937Tail'");
  assert.doesNotMatch(JSON.stringify(await read()), /5937|SyntheticMirror/);
  const live = await isolated('lemmaPageMap.redactionSecrets()');
  assert.ok(live.includes('5937') && live.includes('SyntheticMirror5937Tail'));
  await browser.evaluate("document.querySelector('#explicit').value = ''; document.querySelector('#password').value = ''");
  assert.equal(await isolated('lemmaPageMap.redactionSecrets()'), null);
  // Inspect only the existing history after withdrawing the document's transient values in this test.
  const retained = await isolated(`(() => {
    const liveState = lemmaFillFields.redactionState;
    lemmaFillFields.redactionState = () => ({ approved: [], values: new Set(), revision: 0 });
    try { return lemmaPageMap.redactionSecrets(); }
    finally { lemmaFillFields.redactionState = liveState; }
  })()`);
  assert.ok(retained);
  assert.ok(retained.every(secret => !secret.includes('5937')));
});

test('an opted-in capture still requires the credential state of its read snapshot', async t => {
  const { browser, isolated, read } = await fixture(t);
  const snapshot = JSON.stringify((await read()).id);
  assert.ok(await isolated(`lemmaPageMap.screenshotMask(undefined, ${snapshot})`));
  await browser.evaluate("document.querySelector('#password').value = 'SyntheticFixturePassword'");
  assert.equal(await isolated(`lemmaPageMap.screenshotMask(undefined, ${snapshot})`), null);
  assert.ok(await isolated('lemmaPageMap.screenshotMask()'));
});

test('a changed caret refuses the next digit', async t => {
  const { browser, op, prove, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  assert.equal(await op('commit', { ...await prove(ticket, 0), digit: 5 }), true);
  const proof = await prove(ticket, 1);
  assert.ok(proof);
  await browser.evaluate("document.querySelector('#explicit').setSelectionRange(0, 0)");
  assert.equal(await op('commit', { ...proof, digit: 9 }), false);
  assert.equal(await browser.evaluate("document.querySelector('#explicit').value"), '5');
});

test('a digit replaced after its receipt stops the next digit', async t => {
  const { browser, op, prove, ref, read } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  assert.equal(await op('commit', { ...await prove(ticket, 0), digit: 5 }), true);
  await browser.evaluate("document.querySelector('#explicit').value = '0'");
  assert.equal(await prove(ticket, 1), null);
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
});

test('a new opaque frame cannot receive an edit approved for a different document', async t => {
  const { browser, op, prove, ref } = await fixture(t, {
    '/': html,
    '/opaque': '<input>',
  });
  const { ticket } = await op('prepare', await ref('#explicit'));
  assert.equal(await op('start', { ticket, count: 4 }), true);
  const proof = await prove(ticket, 0);
  assert.ok(proof);
  await browser.evaluate(`new Promise(resolve => {
    const frame = document.createElement('iframe');
    frame.id = 'added';
    frame.sandbox = '';
    frame.src = '/opaque';
    frame.onload = () => { frame.focus(); resolve(); };
    document.body.append(frame);
  })`);
  assert.equal(await browser.evaluate("document.activeElement.id"), 'added');
  assert.equal(await op('commit', { ...proof, digit: 5 }), false);
  assert.equal(await browser.evaluate("document.querySelector('#explicit').value"), '');
});

test('the password callback needs a second live proof after the manager opens', async t => {
  const { browser, isolated, op, ref, read } = await fixture(t);
  const password = await ref('#password');
  const { ticket } = await op('prepare', password);
  assert.ok(await op('password', { ticket }));
  assert.equal(await op('password-dispatch', { ticket }), true);
  await browser.evaluate("document.querySelector('#password').name = 'new-field'");
  assert.equal(await op('password-prove', { ticket }), null);
  assert.equal(await op('clear', { ticket }), true);

  const next = await op('prepare', await ref('#password'));
  assert.ok(await op('password', next));
  assert.equal(await op('password-dispatch', next), true);
  assert.equal(await op('password-prove', next), true);
  assert.equal(await op('password-commit', next), true);
  assert.equal(await isolated('applyFixtureDataset()'), true);
  assert.equal(await op('password-filled', next), true);
  assert.equal(await op('clear', next), true);
  assert.doesNotMatch(JSON.stringify(await read()), /SyntheticFixturePassword/);
  await browser.evaluate("document.querySelector('#password').value = ''");
  assert.equal(await isolated('lemmaPageCapture.begin()'), null);
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
});

test('a pending Android dataset cannot follow its field into a different document', async t => {
  const { browser, isolated, op, ref } = await fixture(t, { '/': html + '<iframe id="receiver"></iframe>' });
  const { ticket } = await op('prepare', await ref('#password'));
  assert.ok(await op('password', { ticket }));
  assert.equal(await op('password-dispatch', { ticket }), true);
  assert.equal(await op('password-prove', { ticket }), true);
  assert.equal(await op('password-commit', { ticket }), true);
  await browser.evaluate(`{
    const password = document.querySelector('#password');
    document.querySelector('#receiver').contentDocument.body.append(password);
    password.focus();
  }`);
  assert.equal(await isolated('acceptsFixtureDataset()'), false);
  assert.equal(await browser.evaluate("document.querySelector('#receiver').contentDocument.querySelector('#password').value"), '');
  assert.equal(await op('password-filled', { ticket }), false);
});

test('renderer retirement waits for an admitted password input to finish', async t => {
  const { isolated, op, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#password'));
  assert.ok(await op('password', { ticket }));
  assert.equal(await op('password-dispatch', { ticket }), true);
  assert.equal(await op('password-prove', { ticket }), true);
  assert.equal(await op('password-commit', { ticket }), true);
  await isolated(`document.querySelector('#password').addEventListener('input', event => {
    if (!event.isTrusted) return;
    globalThis.fixtureRetirement = lemmaPageInput.handle('input-secure-clear', {ticket: ${ticket}});
    globalThis.fixtureWaited = fixtureRetirement instanceof Promise;
    globalThis.fixtureReplayed = acceptsFixtureDataset();
  }, {once: true})`);
  assert.equal(await isolated('applyFixtureDataset()'), true);
  assert.equal(await isolated('fixtureWaited'), true);
  assert.equal(await isolated('fixtureReplayed'), false);
  assert.equal(await isolated('fixtureRetirement'), true);
  assert.equal(await op('current', { ticket }), null);
});

test('password delivery requires the chrome pre-edit witness', async t => {
  const { browser, isolated, op, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#password'));
  assert.ok(await op('password', { ticket }));
  assert.equal(await op('password-dispatch', { ticket }), true);
  assert.equal(await op('password-prove', { ticket }), true);
  assert.equal(await op('password-commit', { ticket }), true);
  await isolated('delete window.windowRoot');
  assert.equal(await isolated('acceptsFixtureDataset()'), false);
  assert.equal(await browser.evaluate("document.querySelector('#password').value"), '');
});

test('secure preparation binds the screened field label, type and form to the live target', async t => {
  const action = '/verify?step=sign-in&source=recovery%20form';
  const { browser, op, ref } = await fixture(t, { '/': `<!doctype html>
    <form method="post" action="${action}">
      <label for="confirmation">Confirm sign-in</label>
      <input id="confirmation" autocomplete="one-time-code" name="verification" type="number">
      <input type="password" name="vault" value="SyntheticMetadataPassword">
      <input id="operation" name="operation" value="confirm">
    </form>` });
  const proof = await op('prepare', await ref('#confirmation'));
  assert.equal(proof.name, 'Confirm sign-in');
  assert.equal(proof.type, 'number');
  assert.equal(proof.sensitive, true);
  const page = await browser.evaluate('location.href');
  assert.deepEqual(proof.form, { uri: new URL(action, page).href, method: 'post', complete: true, sensitive: true,
    fields: [
      { name: 'verification', value: '••••', masked: true },
      { name: 'vault', value: '••••', masked: true },
      { name: 'operation', value: 'confirm', masked: false },
    ] });
  assert.equal(await op('current', proof), true);
  // This changes policy input without changing the approved field or form action.
  await browser.evaluate("document.querySelector('#operation').value = 'upload'");
  assert.equal(await op('current', proof), null);
});

test('an OTP prefix overlapping the approved form query and box label does not revoke the split fill', async t => {
  const { browser, fillCode } = await fixture(t, { '/': `<!doctype html>
    <form method="post" action="/verify?flow=1">
      <fieldset><legend>Verification code</legend>
        <input id="first" name="first" aria-label="Digit 1" inputmode="numeric" maxlength="1">
        <input name="second" aria-label="Digit 2" inputmode="numeric" maxlength="1">
        <input name="third" aria-label="Digit 3" inputmode="numeric" maxlength="1">
        <input name="fourth" aria-label="Digit 4" inputmode="numeric" maxlength="1">
      </fieldset>
    </form>` });
  await fillCode('#first', '1937');
  assert.equal(await browser.evaluate("Array.from(document.querySelectorAll('input'), box => box.value).join('')"), '1937');
});
