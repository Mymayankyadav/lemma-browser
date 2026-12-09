// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import test from 'node:test';

const source = readFileSync(new URL('../../browser-shell/settings/src/main/assets/lemma-captions/runtime-api.js', import.meta.url), 'utf8');
function setup({ started = false, savedRegion, detectedRegion, lookupError } = {}) {
  const calls = [];
  const regionPref = 'doh-rollout.home-region';
  const firstRun = 'doh-rollout.doneFirstRun';
  const rolloutMode = 'doh-rollout.mode';
  const oldProvider = 'doh-rollout.provider-list';
  const user = new Map([[oldProvider, 'fixture-provider-config']]);
  if (savedRegion) user.set(regionPref, savedRegion);
  const defaults = new Map();
  const get = key => user.get(key) ?? defaults.get(key);
  const controller = {
    async init() {
      assert.ok(get(regionPref), 'Gecko 145 waits for a region before creating the controller');
      assert.equal(get(rolloutMode), undefined, 'a previous mode survived cleanup');
      calls.push('init');
      this._asyncShutdownBlocker = () => {};
      user.set(firstRun, true);
      user.set(rolloutMode, 2);
    },
    async _uninit() { calls.push('stop'); },
  };
  const region = {
    async init() {
      calls.push('region');
      if (lookupError) throw Error('No current region available');
      this.current = detectedRegion;
    },
  };
  if (started) controller._asyncShutdownBlocker = () => {};
  const context = vm.createContext({
    ExtensionAPI: class {},
    Services: { prefs: {
      getStringPref(key, fallback) { return get(key) ?? fallback; },
      getDefaultBranch() { return { setStringPref: (key, value) => defaults.set(key, value) }; },
      clearUserPref(key) { user.delete(key); },
    } },
    ChromeUtils: {
      importESModule(path) {
        if (path === 'resource://gre/modules/Region.sys.mjs') return { Region: region };
        assert.equal(path, 'moz-src:///toolkit/components/doh/DoHController.sys.mjs');
        return { DoHController: controller };
      },
    },
  });
  vm.runInContext(source, context);
  return { api: new context.lemmaRuntimePolicy().getAPI().lemmaRuntimePolicy, calls, get, user,
    regionPref, firstRun, rolloutMode, oldProvider };
}

test('Automatic starts after Off even when the device has no detected region', async () => {
  const { api, calls, get, user, regionPref, firstRun } = setup();
  await api.synchronizeDoh(false);
  assert.equal(get(firstRun), undefined);
  await api.synchronizeDoh(true);
  await api.synchronizeDoh(true);
  assert.deepEqual(calls, ['region', 'init']);
  assert.equal(get(firstRun), true);
  assert.equal(get(regionPref), 'ZZ');
  user.set(regionPref, 'CA');
  assert.equal(get(regionPref), 'CA');
});

test('Automatic to Off to Undo clears runtime state and keeps the provider configuration', async () => {
  const { api, calls, get, regionPref, firstRun, rolloutMode, oldProvider } = setup({ detectedRegion: 'DE' });
  await api.synchronizeDoh(true);
  await api.synchronizeDoh(false);
  assert.equal(get(firstRun), undefined);
  assert.equal(get(rolloutMode), undefined);
  assert.equal(get(regionPref), 'DE');
  assert.equal(get(oldProvider), 'fixture-provider-config');
  await api.synchronizeDoh(true);
  assert.deepEqual(calls, ['region', 'init', 'stop', 'init']);
  assert.equal(get(firstRun), true);
});

test('changing modes serializes teardown even if the region service rejects', async () => {
  const { api, calls, get, regionPref } = setup({ started: true, lookupError: true });
  await Promise.all([api.synchronizeDoh(true), api.synchronizeDoh(false), api.synchronizeDoh(true)]);
  assert.deepEqual(calls, ['region', 'stop', 'init', 'stop', 'init']);
  assert.equal(get(regionPref), 'ZZ');
});

test('Automatic leaves a previously detected region intact without another lookup', async () => {
  const { api, calls, get, regionPref } = setup({ savedRegion: 'SE' });
  await api.synchronizeDoh(true);
  assert.deepEqual(calls, ['init']);
  assert.equal(get(regionPref), 'SE');
});
