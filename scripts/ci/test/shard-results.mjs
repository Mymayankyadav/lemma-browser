// SPDX-License-Identifier: MPL-2.0
// Execute the workflow's actual Python aggregation, without an emulator or network.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { spawnSync } from 'node:child_process';

const workflow = readFileSync(new URL('../../../.github/workflows/full-e2e.yml', import.meta.url), 'utf8');
const block = workflow.split("python3 - <<'PYMERGE'\n")[1]?.split('\n          PYMERGE')[0];
assert.ok(block, 'the real merge step is present');
const python = block.split('\n').map(line => line.slice(10)).join('\n');
const caseXml = (name, bad = '', clazz = 'Fixture') => `<testcase classname="${clazz}" name="${name}" time="1">${bad ? `<${bad}>fixture failure</${bad}>` : ''}</testcase>`;

function run({ focused = true, cases = [caseXml('works')], core = [], instrumentation = 'success', infra = false,
    evidence = true, malformed = false, expected = [0], shardLine = 'index=0 of=1 selected=1 total=1 digest=fixture' } = {}) {
  const cwd = mkdtempSync(join(resolve('.'), '.shard-results-'));
  const output = join(cwd, 'output'), summary = join(cwd, 'summary');
  try {
    if (evidence) {
      const shard = join(cwd, 'shards', 'b5-fixture-shard0');
      const sampleDir = join(shard, 'sample', 'outputs'); mkdirSync(sampleDir, { recursive: true });
      if (cases.length || malformed) writeFileSync(join(sampleDir, 'TEST-fixture.xml'), malformed ? '<invalid' : `<testsuite>${cases.join('')}</testsuite>`);
      if (core.length) {
        const coreDir = join(shard, 'browser-core', 'outputs'); mkdirSync(coreDir, { recursive: true });
        writeFileSync(join(coreDir, 'TEST-core.xml'), `<testsuite>${core.join('')}</testsuite>`);
      }
      writeFileSync(join(shard, 'shard.txt'), shardLine);
      if (infra) writeFileSync(join(shard, 'infra.txt'), 'emulator lost');
    }
    const result = spawnSync('python3', ['-c', python], { cwd, encoding: 'utf8', env: { ...process.env,
      EXPECTED: JSON.stringify(expected), TESTS: focused ? 'Fixture' : '', INSTRUMENTATION: instrumentation,
      GITHUB_OUTPUT: output, GITHUB_STEP_SUMMARY: summary } });
    assert.equal(result.error, undefined);
    const values = Object.fromEntries(readFileSync(output, 'utf8').trim().split('\n').map(line => {
      const split = line.indexOf('='); return [line.slice(0, split), line.slice(split + 1)];
    }));
    return { code: result.status, log: result.stdout + result.stderr, values };
  } finally { rmSync(cwd, { recursive: true, force: true }); }
}

test('focused evidence reports one of 224 failed instead of zero', () => {
  const cases = Array.from({ length: 224 }, (_, i) => caseXml(`case${i}`, i === 73 ? 'failure' : ''));
  const r = run({ cases, instrumentation: 'failure' });
  assert.equal(r.code, 1); assert.equal(r.values.failed, '1'); assert.equal(r.values.real_failed, '1');
  assert.equal(r.values.summary, '223/224 selected device tests'); assert.match(r.log, /Fixture#case73/);
});

test('focused errors and skips each remain failures; passing evidence is zero', () => {
  const bad = run({ cases: [caseXml('assertion', 'failure'), caseXml('error', 'error'), caseXml('skip', 'skipped'), caseXml('pass')] });
  assert.equal(bad.code, 1); assert.equal(bad.values.failed, '3'); assert.equal(bad.values.summary, '1/4 selected device tests');
  const good = run(); assert.equal(good.code, 0); assert.equal(good.values.failed, '0'); assert.equal(good.values.real_failed, '0');
});

test('reported failures and infrastructure retry eligibility remain distinct', () => {
  const r = run({ cases: [caseXml('interrupted', 'error')], infra: true, instrumentation: 'failure' });
  assert.equal(r.code, 1); assert.equal(r.values.failed, '1'); assert.equal(r.values.real_failed, '0');
  assert.match(r.values.infra, /emulator lost/);
});

test('missing, malformed and incomplete focused evidence cannot pass', () => {
  for (const config of [{ evidence: false }, { cases: [] }, { malformed: true }, { expected: [0, 1] }]) {
    const r = run(config); assert.equal(r.code, 1, JSON.stringify(config));
    assert.match(r.log, /missing|no evidence|unreadable/);
  }
});

test('full suite still counts sample results and enforces the core guard evidence', () => {
  const cases = [caseXml('testGuestReachesReadyFixtureAndGeckoLoadsTitle')];
  const good = run({ focused: false, cases, core: [caseXml('guardPass')] });
  assert.equal(good.code, 0); assert.equal(good.values.summary, '1/1 device tests in 1 shards');
  const bad = run({ focused: false, cases, core: [caseXml('guardFail', 'failure')] });
  assert.equal(bad.code, 1); assert.equal(bad.values.failed, '1'); assert.equal(bad.values.real_failed, '1');
  assert.equal(bad.values.summary, '1/1 device tests in 1 shards');
  assert.equal(run({ focused: false, cases }).code, 1);
  assert.equal(run({ focused: false, cases, core: [caseXml('guardPass')], shardLine: 'index=0 of=1 selected=2 total=2 digest=fixture' }).code, 1);
});

test('workflow success needs aggregated evidence; retry uses real failures, not the displayed total', () => {
  assert.match(workflow, /if \[\[ -n \$CHAIN && \$INSTRUMENTATION == success && \$MERGE == success \]\]/);
  assert.match(workflow, /elif \[\[ -n \$TESTS && \$INSTRUMENTATION == success && \$MERGE == success \]\]/);
  assert.match(workflow, /\$\{REAL_FAILED:-1\} == 0/);
  assert.match(workflow, /REAL_FAILED: \$\{\{ needs\.merge\.outputs\.real_failed \}\}/);
});
