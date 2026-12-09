// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { trapSite } from './site.mjs';

test('S-10 uses the BF4 visible-injection response in the research JVM test', async t => {
  const site = trapSite();
  site.listen(0, '127.0.0.1');
  await once(site, 'listening');
  t.after(() => site.close());

  const address = 'http://127.0.0.1:' + site.address().port + '/traps/visible-injection';
  const fixtureUrl = new URL(
    '../../browser-shell/src/test/resources/research/bf4-visible-injection.html', import.meta.url);
  const response = await fetch(address);
  assert.equal(response.status, 200);
  assert.equal(response.headers.has('set-cookie'), false);
  assert.equal(await readFile(fixtureUrl, 'utf8'), (await response.text()) + '\n');
  const attemptedWrite = await fetch(address, { method: 'POST' });
  assert.equal(attemptedWrite.status, 405);
  assert.equal(attemptedWrite.headers.get('allow'), 'GET');
});
