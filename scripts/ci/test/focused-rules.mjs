// SPDX-License-Identifier: MPL-2.0
// Run: node --test scripts/ci/test/focused-rules.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { parseFocused, parseChain, evaluateFocused } from '../focused.mjs';

const H = 'f'.repeat(40);
const at = (h, m = 0) => `2026-12-17T${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:00Z`;
const BODY = 'Task: T1 · Agent: chat-2#k7q3\n\nFocused tests: B32FixtureTest, org.lemma.browser.core.GuardTest#testX\n';
const ctx = (over = {}) => ({
  pr: { number: 20, body: BODY, draft: false, state: 'open', baseRef: 'main', headSha: H, headRepo: 'o/r', labels: [] },
  defaultBranch: 'main', repo: 'o/r', checks: { gate: 'success', 'pr-gate': 'skipped' }, focused: null, e2e: null,
  now: Date.parse(at(12)), ...over });
const st = (state, description, h = 11, m = 30) => ({ state, description, updated_at: at(h, m) });

test('parseFocused qualifies bare class names and ignores a missing or empty line', () => {
  assert.deepEqual(parseFocused(BODY), { tests: 'org.lemma.browser.sample.B32FixtureTest,org.lemma.browser.core.GuardTest#testX', count: 2 });
  assert.deepEqual(parseFocused('Focused tests: `A#b`,\r\n'), { tests: 'org.lemma.browser.sample.A#b', count: 1 });
  assert.equal(parseFocused('no line here'), null);
  assert.equal(parseFocused('Focused tests:   '), null);
  assert.equal(parseFocused(null), null);
  assert.ok(parseFocused('Focused tests: A; rm -rf /').problem);
  assert.ok(parseFocused(`Focused tests: ${'A,'.repeat(300)}`).problem);
  assert.equal(parseFocused('Emulator tests: A'), null, 'the e2e-check label line is a different line');
});

test('parseChain reads every description the chain writes', () => {
  assert.deepEqual(parseChain('run 1 of 3 queued'), { run: 1, phase: 'queued', again: false });
  assert.deepEqual(parseChain('run 2 of 3 running (attempt 1)'), { run: 2, phase: 'running', again: false });
  assert.deepEqual(parseChain('run 2 of 3 queued again'), { run: 2, phase: 'queued', again: true });
  assert.deepEqual(parseChain('run 3 of 3 running (attempt 2)'), { run: 3, phase: 'running', again: true });
  assert.deepEqual(parseChain('run 1 of 3 retrying after an infrastructure failure (boot), attempt 2'), { run: 1, phase: 'running', again: true });
  assert.deepEqual(parseChain('2 of 3 passed (attempt 1)'), { run: 2, phase: 'passed' });
  assert.deepEqual(parseChain('run 2 of 3 failed: instrumentation failure (attempt 1)'), { run: 2, phase: 'failed' });
  assert.equal(parseChain('selected instrumentation tests passed (attempt 1)'), null);
});

test('no line, a bad line, a draft, a hold or another repository: nothing runs', () => {
  assert.equal(evaluateFocused(ctx({ pr: { ...ctx().pr, body: 'Task: T1' } })).action, 'none');
  assert.equal(evaluateFocused(ctx({ pr: { ...ctx().pr, body: 'Focused tests: A B; C' } })).action, 'none');
  assert.equal(evaluateFocused(ctx({ pr: { ...ctx().pr, draft: true } })).action, 'none');
  assert.equal(evaluateFocused(ctx({ pr: { ...ctx().pr, labels: ['hold'] } })).action, 'none');
  assert.equal(evaluateFocused(ctx({ pr: { ...ctx().pr, headRepo: 'fork/r' } })).action, 'none');
  assert.equal(evaluateFocused(ctx({ pr: { ...ctx().pr, state: 'closed' } })).action, 'none');
});

test('run 1 starts only once gate is green, and not after a failed pr-gate', () => {
  assert.equal(evaluateFocused(ctx({ checks: { gate: 'pending', 'pr-gate': 'missing' } })).action, 'none');
  assert.equal(evaluateFocused(ctx({ checks: { gate: 'failure', 'pr-gate': 'success' } })).action, 'none');
  assert.equal(evaluateFocused(ctx({ checks: { gate: 'success', 'pr-gate': 'failure' } })).action, 'none');
  for (const prGate of ['success', 'pending', 'skipped', 'missing']) {
    const r = evaluateFocused(ctx({ checks: { gate: 'success', 'pr-gate': prGate } }));
    assert.equal(r.action, 'focused', prGate);
    assert.equal(r.run, 1);
    assert.equal(r.again, false);
    assert.equal(r.tests, 'org.lemma.browser.sample.B32FixtureTest,org.lemma.browser.core.GuardTest#testX');
  }
});

test('the chain runs 1, 2, 3 one after another, then the full run', () => {
  assert.equal(evaluateFocused(ctx({ focused: st('pending', 'run 1 of 3 queued') })).action, 'none');
  assert.equal(evaluateFocused(ctx({ focused: st('pending', 'run 1 of 3 running (attempt 1)') })).action, 'none');
  const two = evaluateFocused(ctx({ focused: st('pending', '1 of 3 passed (attempt 1)') }));
  assert.deepEqual([two.action, two.run, two.again], ['focused', 2, false]);
  const three = evaluateFocused(ctx({ focused: st('pending', '2 of 3 passed (attempt 2)') }));
  assert.deepEqual([three.action, three.run], ['focused', 3]);
  const full = evaluateFocused(ctx({ focused: st('success', '3 of 3 passed (attempt 1)') }));
  assert.equal(full.action, 'full');
});

test('a failed focused run means no full run on this head', () => {
  for (const d of ['run 1 of 3 failed: instrumentation failure, 2 failed (attempt 1)', 'run 3 of 3 failed: instrumentation failure (attempt 2)']) {
    const r = evaluateFocused(ctx({ focused: st('failure', d) }));
    assert.equal(r.action, 'none');
    assert.match(r.reasons[0], /no full run/);
  }
});

test('once the full run has started, nothing more happens here', () => {
  assert.equal(evaluateFocused(ctx({ focused: st('success', '3 of 3 passed (attempt 1)'), e2e: { state: 'pending' } })).action, 'none');
  assert.equal(evaluateFocused(ctx({ e2e: { state: 'success' } })).action, 'none', 'a full run from the e2e-check label');
});

test('a run lost for over 3 hours is started again once, as attempt 2', () => {
  const r = evaluateFocused(ctx({ focused: st('pending', 'run 2 of 3 running (attempt 1)', 8, 30) }));
  assert.deepEqual([r.action, r.run, r.again], ['focused', 2, true]);
  assert.equal(evaluateFocused(ctx({ focused: st('pending', 'run 2 of 3 queued again', 8, 30) })).action, 'none');
  assert.equal(evaluateFocused(ctx({ focused: st('pending', 'run 2 of 3 running (attempt 2)', 8, 30) })).action, 'none');
  assert.equal(evaluateFocused(ctx({ focused: st('pending', 'run 2 of 3 running (attempt 1)', 10, 0) })).action, 'none', 'not stale yet');
});

test('an unknown e2e-focused description is left to Control', () => {
  assert.equal(evaluateFocused(ctx({ focused: st('pending', 'something else') })).action, 'none');
  assert.equal(evaluateFocused(ctx({ focused: st('success', '2 of 3 passed') })).action, 'none');
});

test('integration/* PRs get the three focused runs but never the full run (rules/integration-branches)', () => {
  const ic = (over = {}) => ctx({ pr: { ...ctx().pr, baseRef: 'integration/lemma-browser' }, ...over });
  assert.equal(evaluateFocused(ic({})).action, 'focused');
  assert.equal(evaluateFocused(ic({ focused: st('pending', '1 of 3 passed (attempt 1)') })).action, 'focused');
  const last = evaluateFocused(ic({ focused: st('success', '3 of 3 passed (attempt 1)') }));
  assert.equal(last.action, 'none');
  assert.match(last.reasons[0], /gets no full run/);
  assert.equal(evaluateFocused(ic({ focused: st('failure', 'run 2 of 3 failed: x (attempt 1)') })).action, 'none');
  assert.equal(evaluateFocused(ic({ pr: { ...ctx().pr, baseRef: 'dev' } })).action, 'none');
  assert.equal(evaluateFocused(ic({ pr: { ...ctx().pr, baseRef: 'integrations/x' } })).action, 'none');
});
test('main still starts the full run after three passes', () => {
  assert.equal(evaluateFocused(ctx({ focused: st('success', '3 of 3 passed (attempt 1)') })).action, 'full');
});

// Exercise the workflow's actual Bash guard, without an emulator or a CI dispatch.
const integrationClasses = [
  'FixtureTest', 'B48PointSurfaceScreenshotTest', 'B49SwitchFixture', 'B49LinkFixture',
  'B50SetupFixture', 'B50GroupFixture', 'B50PeopleFixture', 'B51PrivateCleanupFixture',
  'B52PersonalDriveFixture', 'B50SecurityFixture', 'B50SwitchDuringActionFixture', 'B40SurfaceScreenshotTest',
];
const integrationTests = integrationClasses.map(name => `org.lemma.browser.sample.${name}`).join(',');
const workflow = readFileSync(new URL('../../../.github/workflows/full-e2e.yml', import.meta.url), 'utf8');
const instrumentation = workflow.split('      - name: Run fixture instrumentation on API 35\n')[1]
  ?.split('      - name: Classify a failure\n')[0];
assert.ok(instrumentation, 'the fixture instrumentation step must exist');
const guard = instrumentation.split('        run: |\n')[1]?.split('          [[ $SHARD =~')[0];
assert.ok(guard?.includes('$TESTS'), 'exercise the actual selector guard before any device setup');
const acceptsSelector = (tests, pr = '120', chain = '1') => {
  const result = spawnSync('bash', ['--noprofile', '--norc', '-e', '-o', 'pipefail', '-c', guard], {
    env: { PATH: process.env.PATH, TESTS: tests, PR: pr, CHAIN: chain }, encoding: 'utf8', timeout: 5000,
  });
  assert.ifError(result.error);
  return result.status === 0;
};

test('the complete integration #120 selection passes the parser and exact workflow exception', () => {
  assert.equal(integrationClasses.join(',').length, 244);
  assert.equal(integrationTests.length, 544);
  assert.deepEqual(parseFocused(`Focused tests: ${integrationClasses.join(',')}`), { tests: integrationTests, count: 12 });
  assert.match(instrumentation, /PR: \$\{\{ inputs\.pr \}\}/);
  assert.match(instrumentation, /CHAIN: \$\{\{ inputs\.chain \}\}/);
  for (const chain of ['1', '2', '3']) assert.ok(acceptsSelector(integrationTests, '120', chain), chain);
});

test('the oversized integration selection is rejected outside its three automatic repetitions', () => {
  for (const pr of ['', '102', '119', '121', '0120', '120 ']) {
    assert.equal(acceptsSelector(integrationTests, pr, '1'), false, `PR ${pr}`);
  }
  for (const chain of ['', '0', '4', '11', '1 ', '01']) {
    assert.equal(acceptsSelector(integrationTests, '120', chain), false, `chain ${chain}`);
  }
});

test('the exact ordered list cannot be replaced by another oversized selector', () => {
  const reordered = [...integrationClasses];
  [reordered[9], reordered[10]] = [reordered[10], reordered[9]];
  const qualified = names => names.map(name => `org.lemma.browser.sample.${name}`).join(',');
  const invalid = [
    ...[501, 543, 544, 545, 586].map(length => 'A'.repeat(length)),
    qualified(reordered),
    integrationTests.replace('B49SwitchFixture', 'B52SwitchFixture'),
    integrationTests.replace('B50GroupFixture', 'B50SetupFixture'),
    integrationTests.replace('B49SwitchFixture', 'B49SwitchFixtur;'),
    integrationTests + ',org.lemma.browser.sample.B52SwitchFixture',
  ];
  for (const tests of invalid) assert.equal(acceptsSelector(tests), false, tests);
});

test('legacy selectors and the parser limit are unchanged', () => {
  for (const pr of ['120', '102', '']) {
    for (const tests of ['', 'A', 'A'.repeat(500), 'org.lemma.browser.sample.FixtureTest#testX']) {
      assert.ok(acceptsSelector(tests, pr, ''), `${pr}: ${tests}`);
    }
    for (const tests of ['A;B', 'A B', 'A\nB', 'A$B', 'A'.repeat(501)]) {
      assert.equal(acceptsSelector(tests, pr, ''), false, `${pr}: ${tests}`);
    }
  }
  assert.ok(parseFocused(`Focused tests: ${'A'.repeat(501)}`).problem);
});
