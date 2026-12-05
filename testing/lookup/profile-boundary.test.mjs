// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const topology = [
  '../../guard-extension/guard/src/main/kotlin/org/lemma/browser/guard/GuardedDocumentService.kt',
  '../../guard-extension/guard/src/main/kotlin/org/lemma/browser/guard/GuardedDocuments.kt',
  '../../lookups/src/main/kotlin/org/lemma/browser/lookups/RecipeRuntime.kt',
];

test('the reader adapter can only open an AI context in the isolated service', async () => {
  const [service, transport, client] = await Promise.all(topology.map(path => readFile(new URL(path, import.meta.url), 'utf8')));
  for (const source of [service, transport, client]) {
    assert.doesNotMatch(source, /\b(?:BrowserRuntime|BrowserPage|ProfileManager|StrictPrivateEntry)\b|BrowserProfile\.(?:Personal|Private)\b/);
  }
  for (const source of [transport, client]) assert.doesNotMatch(source, /\b(?:GeckoRuntime|GeckoSession|GeckoView|BrowserProfile)\b/);
  assert.match(service, /BrowserProfile\.lookup\(/);
  assert.match(service, /isDedicatedRecipeProcess\(packageName, applicationInfo\.processName, Application\.getProcessName\(\)\)/);
  assert.match(service, /\.contextId\(profile\)\.usePrivateMode\(true\)/);
  assert.match(transport, /internal class GuardedDocuments\b/);
  const manifest = await readFile(new URL('../../browser-core/src/main/AndroidManifest.xml', import.meta.url), 'utf8');
  assert.match(manifest, /<service[^>]*GuardedDocumentService"[^>]*android:exported="false"[^>]*android:process=":lemma_recipe"/s);
});
