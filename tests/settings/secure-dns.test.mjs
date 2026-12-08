// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import test from 'node:test';

const source = readFileSync(new URL('../../browser-shell/settings/src/main/assets/lemma-captions/runtime-api.js', import.meta.url), 'utf8');
function setup(started = false) {
  const calls = [];
  const controller = {
    async cleanupPrefs() { calls.push('cleanup'); },
    async init() { calls.push('init'); this._asyncShutdownBlocker = () => {}; },
    async reset() { calls.push('reset'); },
    async _uninit() { calls.push('stop'); },
  };
  if (started) controller._asyncShutdownBlocker = () => {};
  const context = vm.createContext({ ExtensionAPI: class {}, ChromeUtils: {
    importESModule(path) {
      assert.equal(path, 'moz-src:///toolkit/components/doh/DoHController.sys.mjs');
      return { DoHController: controller };
    },
  } });
  vm.runInContext(source, context);
  return { api: new context.lemmaRuntimePolicy().getAPI().lemmaRuntimePolicy, calls, controller };
}

test('Automatic initializes after Off startup and ordinary caption changes do not initialize twice', async () => {
  const { api, calls } = setup();
  await api.synchronizeDoh(false);
  await api.synchronizeDoh(true);
  await api.synchronizeDoh(true);
  assert.deepEqual(calls, ['cleanup', 'cleanup', 'init']);
});

test('Automatic to Off to Automatic serializes cleanup and restart', async () => {
  const { api, calls } = setup();
  await Promise.all([api.synchronizeDoh(true), api.synchronizeDoh(false), api.synchronizeDoh(true)]);
  assert.deepEqual(calls, ['cleanup', 'init', 'stop', 'cleanup', 'cleanup', 'init']);
});

test('a controller initialized by Gecko startup is reset instead of registering duplicate observers', async () => {
  const { api, calls } = setup(true);
  await api.synchronizeDoh(true);
  await api.synchronizeDoh(false);
  assert.deepEqual(calls, ['reset', 'stop', 'cleanup']);
});
