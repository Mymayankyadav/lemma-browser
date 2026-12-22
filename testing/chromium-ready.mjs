// SPDX-License-Identifier: MPL-2.0
// Not a check. It writes pending files to the disk and starts Chromium once without a test, so that the clock of the
// first fixture does not also time a busy disk and a browser that is not in memory. A failure here is only printed.
import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chrome, isolatedFlags } from './chromium-fixture.mjs';

function timed(name, command, args, options) {
  const started = performance.now();
  const { status, signal, error } = spawnSync(command, args, { stdio: 'ignore', killSignal: 'SIGKILL', ...options });
  console.log(name, JSON.stringify({ ms: Math.round(performance.now() - started), status, signal, error: error?.code }));
}

timed('Pending writes', 'sync', [], { timeout: 90_000 });
if (chrome) {
  const dir = mkdtempSync(join(tmpdir(), 'lemma-ready-'));
  try {
    timed('Chromium in memory', chrome, [...isolatedFlags(join(dir, 'profile')), '--dump-dom', 'about:blank'], {
      timeout: 90_000, env: { ...process.env, XDG_CONFIG_HOME: join(dir, 'config'), XDG_CACHE_HOME: join(dir, 'cache') },
    });
  } finally {
    try {
      rmSync(dir, { recursive: true, force: true, maxRetries: 3 });
    } catch (error) {
      console.log('Profile left behind', error.code);
    }
  }
}
