// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const source = await readFile(new URL('../../secure-fill/web/fill-fields.js', import.meta.url), 'utf8');
const fields = runInNewContext(source + '\nlemmaFillFields', {
  crypto: webcrypto,
  pagePrivacy: {
    sensitive: () => false,
    declaredAutocomplete: node => node.autocomplete.toLowerCase().split(/\s+/).filter(Boolean),
    referencedLabels: () => [],
    plain: value => String(value ?? ''),
  },
});

function input({ type = 'text', label = '', inputMode = '', pattern = '', autocomplete = '' } = {}) {
  return {
    localName: 'input', type, inputMode, pattern, autocomplete, maxLength: 6, labels: [],
    getAttribute: name => name === 'aria-label' ? label : null,
  };
}

test('masked numeric OTP fields use code fill for English and Hindi labels', () => {
  for (const label of ['OTP', 'Verification code', 'One-time code', 'ओ टी पी', 'कोड', 'एक बार का कोड']) {
    const field = input({ type: 'password', inputMode: 'numeric', label });
    assert.equal(fields.find(field)?.kind, 'code', label);
  }
  assert.equal(fields.find(input({ type: 'password', pattern: '\\d{6}', label: 'OTP' }))?.kind, 'code');
});

test('card autocomplete markers always refuse both secure fill kinds', () => {
  for (const type of ['text', 'number', 'password']) {
    for (const autocomplete of ['cc-csc', 'section-checkout cc-number', 'one-time-code cc-csc']) {
      assert.equal(fields.find(input({ type, inputMode: 'numeric', label: 'Security code', autocomplete })), null,
        `${type} ${autocomplete}`);
    }
  }
});

test('explicit password autocomplete and ordinary passwords retain password fill', () => {
  for (const autocomplete of ['current-password', 'new-password']) {
    assert.equal(fields.find(input({ type: 'password', inputMode: 'numeric', label: 'Code', autocomplete }))?.kind,
      'password');
  }
  assert.equal(fields.find(input({ type: 'password', label: 'Password' }))?.kind, 'password');
  assert.equal(fields.find(input({ inputMode: 'numeric', label: 'Postal code' })), null);
});
