// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { safeBrowsingStatus } from '../../browser-shell/siteinfo/src/main/assets/lemma-site-data/safe-browsing.sys.mjs';

function engine({ initialized = true, hasKey = true, urlsRegistered = true, updatesEnabled = true,
  lastUpdate = '1796793600000', tables = 'goog-phish-proto;ABCDE\ngoog-harmful-proto;12345\n' } = {}) {
  return [
    {
      initialized,
      checkGoogleSafeBrowsingKey(provider) {
        assert.equal(provider, 'google4');
        return hasKey;
      },
      features: [
        { name: 'phishing', list: ['goog-phish-proto', 'moztest-phish-simple'] },
        { name: 'malware', list: ['goog-harmful-proto', 'goog-unwanted-proto'] },
      ],
      listToProvider: {
        'goog-phish-proto': 'google4', 'moztest-phish-simple': 'mozilla',
        'goog-harmful-proto': 'google4', 'goog-unwanted-proto': 'google4',
      },
    },
    { getUpdateUrl: () => urlsRegistered ? 'https://example.invalid/test-only' : '' },
    { getTables: callback => callback(tables) },
    {
      getBoolPref(name) {
        assert.equal(name, 'browser.safebrowsing.update.enabled');
        return updatesEnabled;
      },
      getCharPref(name) {
        assert.equal(name, 'browser.safebrowsing.provider.google4.lastupdatetime');
        return lastUpdate;
      },
    },
  ];
}

test('Safe Browsing reports Google v4 after the provider update and both list categories are present', async () => {
  assert.equal(await safeBrowsingStatus(...engine()), 'google4');
  assert.equal(await safeBrowsingStatus(...engine({ lastUpdate: '' })), 'waiting');
  assert.equal(await safeBrowsingStatus(...engine({ tables: 'goog-phish-proto;ABCDE\n' })), 'waiting');
  assert.equal(await safeBrowsingStatus(...engine({ tables: 'moztest-phish-simple;a:1\ngoog-harmful-proto;12345\n' })),
    'waiting');
});

test('Safe Browsing distinguishes initialization, missing key, absent provider and disabled updates', async () => {
  assert.equal(await safeBrowsingStatus(...engine({ initialized: false })), 'waiting');
  assert.equal(await safeBrowsingStatus(...engine({ hasKey: false })), 'missing-key');
  assert.equal(await safeBrowsingStatus(...engine({ urlsRegistered: false })), 'no-provider');
  assert.equal(await safeBrowsingStatus(...engine({ updatesEnabled: false })), 'updates-off');
});
