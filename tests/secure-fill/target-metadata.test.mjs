// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const root = new URL('../../', import.meta.url);
const read = path => readFile(new URL(path, root), 'utf8');
const map = 'guard-extension/pagemap/lemma-page-map/';
const [privacy, fields, pageInput, overrides] = await Promise.all([
  read(map + 'privacy.js'), read('secure-fill/web/fill-fields.js'), read(map + 'page-input.js'),
  read('secure-fill/page-map-overrides.json').then(JSON.parse),
]);
let bundledInput = pageInput;
for (const [before, after] of Object.entries(overrides['page-input.js'])) {
  assert.equal(bundledInput.split(before).length, 2);
  bundledInput = bundledInput.replace(before, () => after);
}

class Node {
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
  }
  matches(selectors) { return selectors.split(',').some(selector => selector.trim() === this.localName); }
  getAttribute(name) { return this.attributes[name] ?? null; }
  hasAttribute(name) { return this.getAttribute(name) !== null; }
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

function describe({ action = safeAction, secrets = [secret], upload = false } = {}) {
  const location = new URL('https://fixture.invalid/sign-in');
  const document = { location, defaultView: { HTMLFormElement: Form, getComputedStyle: () => ({}) } };
  const field = (attributes, value = '') => new Element(document, attributes, value);
  const target = field({ name: 'verification', type: 'number', autocomplete: 'one-time-code', 'aria-label': 'Confirm sign-in' });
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
