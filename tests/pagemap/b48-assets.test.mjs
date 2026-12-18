// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const read = name => readFile(new URL(name, root), 'utf8');

test('the page map installed by ensureBuiltIn upgrades the 1.19 top-only registration', async () => {
  const manifest = JSON.parse(await read('manifest.json'));
  // GeckoView 145 reuses the installed copy when the ID and version match,
  // even if the packaged scripts or their all_frames registration changed.
  assert.equal(manifest.browser_specific_settings.gecko.id, 'page-map@lemma.invalid');
  const [major, minor] = manifest.version.split('.').map(Number);
  assert.ok(major > 1 || major === 1 && minor > 19, 'must upgrade an existing 1.19 profile');
  const entries = manifest.content_scripts.filter(entry => entry.js.includes('bridge.js'));
  assert.equal(entries.length, 1);
  assert.equal(entries[0].all_frames, true);
  assert.equal(entries[0].match_about_blank, true);
  assert.ok(entries[0].js.includes('frame-input.js'));
  assert.ok(manifest.background.scripts.includes('frame-hub.js'));
});

test('secure-fill overrides apply once and preserve both frame lookups in the bundled input', async () => {
  const overrides = JSON.parse(await read('../../../secure-fill/page-map-overrides.json'));
  const scripts = new Map();
  for (const [name, edits] of Object.entries(overrides)) {
    let source = await read(name);
    for (const [anchor, replacement] of Object.entries(edits)) {
      assert.equal(source.split(anchor).length - 1, 1, name + ' must match ' + anchor);
      source = source.replace(anchor, () => replacement);
    }
    scripts.set(name, source);
  }

  const child = { isConnected: true, matches: selector => selector.split(',').includes('iframe'), contentDocument: null };
  const document = { activeElement: child, hasFocus: () => true, elementFromPoint: (x, y) => x === 21 && y === 34 ? child : null };
  const input = runInNewContext(scripts.get('page-input.js') + '\nlemmaPageInput', {
    document,
    lemmaPageMap: { viewport: () => ({ left: 1, top: 4 }) },
    pagePrivacy: { shadowTree: () => null, canInspectShadows: () => true },
  });
  assert.equal(typeof input.describeSecureTarget, 'function');
  assert.equal(input.pointFrame(20, 30), child);
  assert.equal(input.pointFrame(2, 3), null);
  assert.equal(input.focusedFrameNode(), child);
  document.activeElement = null;
  assert.equal(input.focusedFrameNode(), null);
});
