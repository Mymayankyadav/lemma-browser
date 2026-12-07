// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { createContext, runInContext, runInNewContext } from 'node:vm';

const root = new URL('../../', import.meta.url);
const read = path => readFile(new URL(path, root), 'utf8');
const map = 'guard-extension/pagemap/lemma-page-map/';
const [privacy, fields, pageInput, pageMap, secureInput, overrides] = await Promise.all([
  read(map + 'privacy.js'), read('secure-fill/web/fill-fields.js'), read(map + 'page-input.js'),
  read(map + 'page-map.js'), read('secure-fill/web/secure-input.js'),
  read('secure-fill/page-map-overrides.json').then(JSON.parse),
]);
function bundle(source, name) {
  for (const [before, after] of Object.entries(overrides[name])) {
    assert.equal(source.split(before).length, 2);
    source = source.replace(before, () => after);
  }
  return source;
}
const bundledInput = bundle(pageInput, 'page-input.js');
const bundledMap = bundle(pageMap, 'page-map.js');

class Node {
  static ELEMENT_NODE = 1;
  static TEXT_NODE = 3;
  constructor(document) { this.document = document; }
  get ownerDocument() { return this.document; }
  getRootNode() { return this.document; }
}

class Element extends Node {
  constructor(document, attributes, value) {
    super(document);
    this.localName = 'input';
    this.type = attributes.type ?? 'text';
    this.name = attributes.name;
    this.attributes = attributes;
    this.value = value;
    this.maxLength = -1;
    this.baseURI = document.location.href;
    this.isConnected = true;
    this.nodeType = Node.ELEMENT_NODE;
    this.childElementCount = 0;
    this.children = this.childNodes = [];
    this.selectionStart = null;
  }
  matches(selectors) { return selectors.split(',').some(selector => selector.trim() === this.localName); }
  getAttribute(name) { return this.attributes[name] ?? null; }
  getAttributeNames() { return Object.keys(this.attributes); }
  hasAttribute(name) { return this.getAttribute(name) !== null; }
  get openOrClosedShadowRoot() { return null; }
  get formAction() { return new URL(this.getAttribute('formaction'), this.baseURI).href; }
  get formMethod() { return this.getAttribute('formmethod'); }
  get formEnctype() { return this.getAttribute('formenctype'); }
  focus() { this.document.activeElement = this; }
}

class Form extends Node {
  constructor(document, action, elements, upload) {
    super(document);
    this.binding = { action, elements, enctype: upload ? 'multipart/form-data' : 'application/x-www-form-urlencoded' };
  }
  get action() { return this.binding.action; }
  get elements() { return this.binding.elements; }
  get method() { return 'post'; }
  get enctype() { return this.binding.enctype; }
}

const secret = 'SyntheticMetadataPassword';
const safeAction = 'https://fixture.invalid/verify?flow=recovery%20form&channel=email';

function describe({ action = safeAction, secrets = [secret], upload = false, attributes = {} } = {}) {
  const location = new URL('https://fixture.invalid/sign-in');
  const document = { location, defaultView: { HTMLFormElement: Form, getComputedStyle: () => ({}) } };
  const field = (attributes, value = '') => new Element(document, attributes, value);
  const target = field({ name: 'verification', type: 'number', autocomplete: 'one-time-code', 'aria-label': 'Confirm sign-in', ...attributes });
  const elements = [target, field({ name: 'vault', type: 'password' }, secret),
    field({ name: 'secondary', type: 'number', 'aria-label': 'Code' }, '7134'),
    field({ name: 'operation' }, 'confirm')];
  if (upload) elements.push(field({ name: 'attachment', type: 'file' }));
  target.form = new Form(document, action, elements, upload);
  document.elementFromPoint = () => target;
  const lemmaPageMap = {
    viewport: () => ({ left: 0, top: 0 }), viewportRect: () => [0, 0, 80, 32],
    roleOf: () => 'textbox', redactionSecrets: () => secrets,
  };
  const program = `${privacy}\n${fields}
    lemmaPageMap.liveNames = values => (node, _role, sensitive) => sensitive
      ? 'Sensitive field' : pagePrivacy.clean(node.getAttribute('aria-label'), values);
    ${bundledInput}
    JSON.stringify(lemmaPageInput.describeSecureTarget({ node: target, frames: [] }))`;
  return JSON.parse(runInNewContext(program, { Node, Element, URL, location, document, target, lemmaPageMap, crypto: webcrypto }));
}

test('the generated target description keeps the exact screened form and masks secure field values', () => {
  const description = describe();
  assert.equal(description.name, 'Confirm sign-in');
  assert.equal(description.type, 'number');
  assert.equal(description.sensitive, true);
  assert.deepEqual(description.form, { uri: safeAction, method: 'post', complete: true, sensitive: true,
    fields: [
      { name: 'verification', value: '••••', masked: true },
      { name: 'vault', value: '••••', masked: true },
      { name: 'secondary', value: '••••', masked: true },
      { name: 'operation', value: 'confirm', masked: false },
    ] });
});

test('the generated target description refuses a missing proof or credential in a form action query', () => {
  assert.equal(describe({ secrets: null }), null);
  const encoded = [...secret].map(character => `%${character.charCodeAt(0).toString(16)}`).join('');
  for (const value of [secret, encoded, encodeURIComponent(encoded)]) {
    assert.equal(describe({ action: `https://fixture.invalid/verify?state=${value}` }), null);
  }
});

test('the generated target description keeps upload form evidence incomplete', () => {
  const { form } = describe({ upload: true });
  assert.equal(form.uri, safeAction);
  assert.equal(form.method, 'post');
  assert.equal(form.complete, false);
  assert.ok(form.fields.some(field => field.name === 'verification' && field.masked));
  assert.ok(form.fields.every(field => field.name !== 'attachment'));
});

test('a secure field cannot disguise its real form with submitter-only overrides', () => {
  for (const type of ['text', 'number', 'password']) {
    const { form } = describe({ action: 'https://fixture.invalid/checkout/confirm', attributes: {
      type, formaction: '/sign-in', formmethod: 'get', formenctype: 'text/plain',
    } });
    assert.equal(form.uri, 'https://fixture.invalid/checkout/confirm');
    assert.equal(form.method, 'post');
    assert.equal(form.complete, true);
    assert.equal(form.fields.find(field => field.name === 'verification').masked, true);
  }
});

function nativeMetadataFixture({ beforeAuthorization = () => {} } = {}) {
  const location = new URL('https://fixture.invalid/sign-in');
  const style = { display: 'block', opacity: '1', clip: 'auto', clipPath: 'none' };
  const document = { location, hasFocus: () => true,
    defaultView: { HTMLFormElement: Form, getComputedStyle: () => style } };
  document.defaultView.document = document;
  const target = new Element(document, {
    name: 'verification', type: 'text', autocomplete: 'one-time-code', 'aria-label': 'Digit 1',
  }, '');
  target.form = new Form(document, 'https://fixture.invalid/verify?flow=1', [target], false);
  document.documentElement = target;
  document.elementFromPoint = () => target;
  let observe;
  let checks = 0;
  const context = createContext({
    Node, Element, URL, TextEncoder, CSS: { supports: () => false },
    location, document, crypto: webcrypto, performance,
    lemmaNativeRenderer: () => 'c1111111-b222-4333-a444-b55555555555',
    lemmaNativeEditor(_nodes, _owners, nonce, digit, authorize) {
      if (digit === undefined) return nonce;
      // Gecko checks both before dispatch and at the privileged edit boundary.
      for (let phase = 0; phase < 2; phase++) {
        assert.equal(evaluate('lemmaFillFields.hasProof()'), false);
        assert.equal(evaluate('lemmaPageMap.redactionSecrets()'), null);
        assert.equal(evaluate("lemmaPageMap.liveNames([])(target, 'textbox', false)"), '');
        beforeAuthorization(target, checks++);
        if (authorize() !== true) return false;
      }
      target.value += digit;
      return observe() === true;
    },
    lemmaNativeCodeReceipt(_nodes, _owners, _digit, edit, written) {
      observe = written;
      return edit();
    },
    target,
  });
  const evaluate = source => runInContext(source, context);
  for (const source of [privacy, fields, bundledMap]) evaluate(source);
  evaluate(`
    lemmaPageMap.currentTarget = () => ({ node: target, frames: [], snapshotId: 'read' });
    lemmaPageMap.viewport = () => ({ left: 0, top: 0 });
    lemmaPageMap.viewportRect = () => [0, 0, 80, 32];
  `);
  for (const source of [bundledInput, secureInput]) evaluate(source);
  return { target, evaluate, checks: () => checks,
    send: (operation, options) => evaluate(`lemmaPageInput.handle(${JSON.stringify('input-secure-' + operation)}, ${JSON.stringify(options)})`),
  };
}

test('screened metadata stays privately comparable through every ordinary OTP edit', () => {
  const fixture = nativeMetadataFixture();
  const prepared = fixture.send('prepare', { ref: 'field', snapshot: 'read', kind: 'code' });
  assert.equal(prepared.name, 'Digit 1');
  assert.equal(prepared.form.uri, 'https://fixture.invalid/verify?flow=1');
  const { ticket } = prepared;
  assert.equal(fixture.send('start', { ticket, count: 4 }), true);
  for (const [index, digit] of [...'1234'].entries()) {
    const nonce = webcrypto.randomUUID();
    assert.equal(fixture.send('prove', { ticket, nonce, index }).nonce, nonce);
    assert.equal(fixture.send('commit', { ticket, nonce, index, digit: Number(digit), budgetMillis: 1_200 }), true);
    assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), true);
  }
  assert.equal(fixture.target.value, '1234');
  assert.equal(fixture.checks(), 8);
  assert.equal(fixture.send('current', { ticket }), true);
});

test('a metadata change at final authorization still refuses the OTP digit', () => {
  const fixture = nativeMetadataFixture({ beforeAuthorization(target, check) {
    if (check === 1) target.attributes['aria-label'] = 'Payment confirmation';
  } });
  const { ticket } = fixture.send('prepare', { ref: 'field', snapshot: 'read', kind: 'code' });
  assert.equal(fixture.send('start', { ticket, count: 4 }), true);
  const nonce = webcrypto.randomUUID();
  assert.equal(fixture.send('prove', { ticket, nonce, index: 0 }).nonce, nonce);
  assert.equal(fixture.send('commit', { ticket, nonce, index: 0, digit: 1, budgetMillis: 1_200 }), false);
  assert.equal(fixture.target.value, '');
  assert.equal(fixture.checks(), 2);
  assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), false);
});
