// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import test from 'node:test';

const repo = new URL('../../', import.meta.url);
const read = path => readFile(new URL(path, repo), 'utf8');

async function kotlinSources(directory) {
  const entries = await readdir(new URL(directory, repo), { withFileTypes: true });
  const nested = await Promise.all(entries.map(async entry => {
    const path = `${directory}/${entry.name}`;
    if (entry.isDirectory()) return kotlinSources(path);
    return entry.name.endsWith('.kt') ? [{ path, source: await read(path) }] : [];
  }));
  return nested.flat();
}

// These checks enforce boundaries that must hold even without an Android SDK.
// The JVM tests exercise the state machine and transfer behavior; the device
// fixture checks the merged package and an actual loaded Gecko session.
test('mini kit never requests a system overlay or creates a second Gecko runtime', async () => {
  const sources = (await Promise.all([
    kotlinSources('browser-shell/mini/src/main/java'),
    kotlinSources('browser-shell/tabs/src/main/java'),
  ])).flat();
  assert.ok(sources.some(file => file.path.endsWith('/MiniBrowserView.kt')));
  for (const { path, source } of sources) {
    assert.doesNotMatch(source, /TYPE_APPLICATION_OVERLAY|ACTION_MANAGE_OVERLAY_PERMISSION|canDrawOverlays\s*\(/, path);
    assert.doesNotMatch(source, /GeckoRuntime\s*\.\s*(?:create|getDefault)\s*\(/, path);
  }
});

test('all shipped browser and sample manifests exclude SYSTEM_ALERT_WINDOW', async () => {
  for (const path of [
    'browser-core/src/main/AndroidManifest.xml',
    'browser-shell/src/main/AndroidManifest.xml',
    'browser-shell/tabs/src/main/AndroidManifest.xml',
    'sample/src/main/AndroidManifest.xml',
    'sample/src/androidTest/AndroidManifest.xml',
  ]) {
    const source = await read(path);
    assert.doesNotMatch(source, /android\.permission\.SYSTEM_ALERT_WINDOW/, path);
  }
});

test('mini page presentation has no independent HTTP client', async () => {
  for (const { path, source } of await kotlinSources('browser-shell/mini/src/main/java')) {
    assert.doesNotMatch(source, /HttpURLConnection|\.openConnection\s*\(/, path);
  }
});

test('session transfer adapters have no navigation, reconstruction, or session destruction API', async () => {
  for (const name of ['MiniPersonalTabs', 'GeckoPersonalTabs']) {
    const path = `browser-shell/tabs/src/main/java/org/lemma/browser/shell/tabs/${name}.kt`;
    const source = (await read(path)).replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/[^\n]*/g, '');
    assert.doesNotMatch(source, /\.\s*(?:loadUri|loadData|reload|restoreState|close|open)\s*\(/, path);
    assert.match(source, /releaseSession\s*\(/, path);
    assert.match(source, /setSession\s*\(/, path);
  }
});
