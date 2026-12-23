// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { compare } from './LinePictureCheck.mjs';

test('one percent is inclusive and a channel delta of 24 is allowed', () => {
  const reference = new Uint8Array(400);
  const candidate = new Uint8Array(400).fill(24);
  candidate[0] = 25;
  assert.deepEqual(compare(10, 10, reference, candidate, []), { counted: 100, different: 1, passed: true });
  candidate[4] = 25;
  assert.equal(compare(10, 10, reference, candidate, []).passed, false);
});

test('overlapping mask rectangles are counted once and cannot hide the entire capture', () => {
  const ref = new Uint8Array(400);
  const image = new Uint8Array(400);
  image[0] = 100;
  const boxes = [[0, 0, 1, 1], [0, 0, 1, 1]];
  assert.deepEqual(compare(10, 10, ref, image, boxes), { counted: 96, different: 0, passed: true });
  assert.equal(compare(10, 10, ref, image, [[0, 0, 5, 5]]).passed, false);
});

test('a full viewport behind the bar never masks the browser controls', () => {
  const ref = new Uint8Array(400);
  const image = new Uint8Array(400);
  image[396] = 100;
  const boxes = [[0, 0, 5, 5], [0, 4, 5, 1, 0]];
  assert.deepEqual(compare(10, 10, ref, image, boxes), { counted: 20, different: 1, passed: false });
});
