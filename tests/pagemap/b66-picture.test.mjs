// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readdir, readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../', import.meta.url);
const assets = new URL('guard-extension/pagemap/lemma-page-map/', root);
const scripts = await Promise.all(['privacy.js', 'page-map.js', 'page-capture.js'].map(
  file => readFile(new URL(file, assets), 'utf8')));

test('B66: a proof that ran out names its own reason, stays void, and leaves the next capture free to prove', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': '<!doctype html><button style="width:300px;height:120px">Press here</button>' },
    ['const browser = { dom: { openOrClosedShadowRoot: () => null } };', ...scripts]);
  await browser.load('/');
  const run = source => browser.evaluate(source, true);
  const begin = () => run('lemmaPageCapture.begin()');
  const end = proof => run(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`);
  const reason = proof => run(`lemmaPageCapture.endReason(${JSON.stringify(proof.id)})`);

  const slow = await begin();
  await run('new Promise(resolve => setTimeout(resolve, 2_100))');
  assert.equal(await end(slow), false);
  assert.equal(await reason(slow), 'deadline');

  const next = await begin();
  assert.notEqual(next.id, slow.id);
  assert.equal(await end(slow), false, 'the lost proof cannot come back');
  assert.equal(await end(next), true);

  const changed = await begin();
  await run('document.querySelector("button").textContent = "Other"; new Promise(resolve => setTimeout(resolve, 50))');
  assert.equal(await end(changed), false);
  assert.equal(await reason(changed), 'mutation', 'a page that changed never looks like a proof that ran out');
});

test('B66: only debug fixtures can hold or watch a proof reply', async () => {
  const setters = [];
  async function scan(folder) {
    for (const entry of await readdir(new URL(folder, root), { withFileTypes: true })) {
      if (entry.isDirectory()) {
        if (!['build', 'node_modules'].includes(entry.name) && !entry.name.startsWith('.')) await scan(`${folder}${entry.name}/`);
      } else if (/\.(kt|java)$/.test(entry.name)) {
        const source = await readFile(new URL(`${folder}${entry.name}`, root), 'utf8');
        if (/\b(proofReplyDelayMillis|onProofResult)\s*=[^=]|\bset(ProofReplyDelayMillis|OnProofResult)\b/.test(source)) {
          setters.push(`${folder}${entry.name}`);
        }
      }
    }
  }
  await scan('');
  assert.ok(setters.length > 0);
  assert.deepEqual(setters.filter(file => !file.startsWith('testing/src/debug/kotlin/')), []);

  const mapper = await readFile(new URL('agent/PageMapper.kt', root), 'utf8');
  assert.match(mapper, /^ {4}internal var onProofResult: .* = null$/m);
  assert.match(mapper, /^ {4}internal var proofReplyDelayMillis: .* = null$/m);
  // The folder belongs to the debug variant of the library and to no other one.
  const gradle = await readFile(new URL('testing/build.gradle', root), 'utf8');
  assert.equal(gradle.match(/testing\/src\/debug\/kotlin/g).length, 1);
  assert.match(gradle, /sourceSets\.debug \{\s*java\.srcDir\(rootProject\.file\('testing\/src\/debug\/kotlin'\)\)/);
});
