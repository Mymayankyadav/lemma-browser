// SPDX-License-Identifier: MPL-2.0
// Execute the workflow's actual Python aggregation, without an emulator or network.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync, existsSync } from 'node:fs';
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

test('missing XML results identify every affected shard without claiming zero failures', () => {
  for (const config of [{ evidence: false }, { cases: [] }, { malformed: true }]) {
    const r = run({ ...config, expected: [0, 1] });
    assert.equal(r.code, 1); assert.equal(r.values.failed, '0'); assert.equal(r.values.real_failed, '0');
    assert.equal(r.values.case_note, 'no XML cases on shards 0, 1');
  }
  assert.equal(run({ instrumentation: 'failure' }).values.case_note, '');
  assert.equal(run({ cases: [caseXml('one', 'error'), caseXml('two', 'skipped')] }).values.case_note, '2 failed test cases');
  assert.equal(run({ cases: [], core: [caseXml('guard')] }).values.case_note, '');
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

// The existing gate job executes this file explicitly, so keep focused-shard regressions on that CI path.
{
  function python(marker) {
    const block = workflow.split(`python3 - <<'${marker}'\n`)[1]?.split(`\n          ${marker}`)[0];
    assert.ok(block, `${marker} is extracted from the real workflow`);
    return block.split('\n').map(line => line.slice(10)).join('\n');
  }
  const planner = python('PYPLAN'), merger = python('PYMERGE'), perLeg = python('PYTEST');
  const prefix = 'org.lemma.browser.sample.';
  const classes = ['A', 'B', 'C'].map(n => prefix + n);
  const selected = classes.join(',');
  const cases = Array.from({ length: 224 }, (_, i) => ({ cls: classes[i % 3], method: `testCase${String(i).padStart(3, '0')}` }));
  const fullName = c => `${c.cls}#${c.method}`;
  const sorted = cases.toSorted((a, b) => fullName(a).localeCompare(fullName(b)));
  const digest = names => createHash('sha256').update([...names].sort().join('\n')).digest('hex');
  const caseXml = c => `<testcase classname="${c.cls}" name="${c.method}" time="1">${c.bad ? `<${c.bad}>fixture failure</${c.bad}>` : ''}</testcase>`;
  const report = (path, cases) => {
    mkdirSync(resolve(path, '..'), { recursive: true });
    writeFileSync(path, `<testsuite>${cases.map(caseXml).join('')}</testsuite>`);
  };
  function scratch(fn) {
    const cwd = mkdtempSync(join(resolve('.'), '.focused-shards-'));
    try { return fn(cwd); } finally { rmSync(cwd, { recursive: true, force: true }); }
  }
  function runPython(code, cwd, env) {
    const output = join(cwd, 'output'), summary = join(cwd, 'summary');
    const r = spawnSync('python3', ['-c', code], { cwd, encoding: 'utf8', env: { ...process.env,
      GITHUB_OUTPUT: output, GITHUB_STEP_SUMMARY: summary, ...env } });
    assert.equal(r.error, undefined);
    const values = Object.fromEntries((existsSync(output) ? readFileSync(output, 'utf8').trim().split('\n') : [])
      .map(line => { const i = line.indexOf('='); return [line.slice(0, i), line.slice(i + 1)]; }));
    return { code: r.status, log: r.stdout + r.stderr, values };
  }
  function plan(tests = selected, extra = {}) {
    return scratch(cwd => runPython(planner, cwd, { SHARDS: '3', OFFSET: '0', CHAIN: tests ? '1' : '', TESTS: tests, ...extra }));
  }
  function merge({ tests = selected, instrumentation = 'success', core = [], mutate = () => {} } = {}) {
    return scratch(cwd => {
      const dirs = Array.from({ length: 3 }, (_, i) => join(cwd, 'shards', `b5-fixture-shard${i}`));
      const groups = dirs.map((_, i) => sorted.filter((_, position) => position % 3 === i).map(c => ({ ...c })));
      function proof(i, changes = {}) {
        const fields = { index: i, of: 3, offset: 0, selected: groups[i].length, total: sorted.length,
          digest: digest(sorted.map(fullName)), ...changes };
        writeFileSync(join(dirs[i], 'shard.txt'), Object.entries(fields).map(([k, v]) => `${k}=${v}`).join(' ') + '\n');
      }
      function xml(i) { report(join(dirs[i], 'sample', 'outputs', 'TEST-fixture.xml'), groups[i]); }
      for (let i = 0; i < 3; i++) { xml(i); proof(i); }
      if (core.length) report(join(dirs[0], 'browser-core', 'outputs', 'TEST-core.xml'), core);
      mutate({ cwd, dirs, groups, proof, xml });
      return runPython(merger, cwd, { EXPECTED: '[0,1,2]', TESTS: tests, INSTRUMENTATION: instrumentation });
    });
  }

  test('planner keeps small, method-only and core-only selections on one leg; three complete sample classes use SHARDS', () => {
    for (const tests of [classes[0], classes.slice(0, 2).join(','), classes.map(c => `${c}#testOne`).join(','),
        'org.lemma.browser.core.GuardA,org.lemma.browser.core.GuardB,org.lemma.browser.core.GuardC']) {
      const r = plan(tests); assert.equal(r.code, 0, r.log); assert.equal(r.values.shards, '[0]');
      assert.equal(r.values.focused_shards, '1'); assert.equal(r.values.tests, tests);
    }
    const large = plan(); assert.equal(large.code, 0, large.log); assert.equal(large.values.shards, '[0,1,2]');
    assert.equal(large.values.focused_shards, '3'); assert.equal(large.values.tests, selected);
    assert.equal(plan('').values.shards, '[0,1,2]', 'full suite retains its existing three legs');
    assert.equal(plan('', { OFFSET: '99' }).code, 0, 'full-run regrouping remains valid');
  });

  test('planner preserves selected set while removing duplicate and class-covered method selectors', () => {
    const repeated = [classes[0], `${classes[0]}#testOne`, classes[0], classes[1]].join(',');
    const r = plan(repeated); assert.equal(r.code, 0, r.log);
    assert.equal(r.values.tests, classes.slice(0, 2).join(',')); assert.equal(r.values.shards, '[0]');
    const extraCore = plan(`${selected},org.lemma.browser.core.Guard#testOne`);
    assert.equal(extraCore.values.shards, '[0,1,2]');
  });

  test('merged evidence keeps an explicit overlapping method as an obligation, including a misspelled one', () => {
    const section = workflow.slice(workflow.indexOf('\n  merge:'), workflow.indexOf('\n  report:'));
    const binding = section.match(/TESTS: \$\{\{ (inputs\.tests|needs\.start\.outputs\.tests) \}\}/)?.[1];
    assert.ok(binding, 'use the actual merge job input binding');
    for (const method of ['testCase000', 'testMissing']) {
      const input = `${classes[0]}#${method},${selected}`;
      const execution = plan(input); assert.equal(execution.code, 0, execution.log);
      assert.equal(execution.values.tests, selected, 'execution deduplicates the covered method');
      const wanted = binding === 'inputs.tests' ? input : execution.values.tests;
      const r = merge({ tests: wanted });
      assert.equal(r.code, method === 'testMissing' ? 1 : 0, r.log);
      if (method === 'testMissing') assert.match(r.log, /testMissing did not run/);
    }
    scratch(cwd => {
      report(join(cwd, 'shards/b5-fixture-shard0/sample/outputs/TEST-fixture.xml'), [cases[0]]);
      const input = `${classes[0]}#testMissing,${classes[0]}`;
      const wanted = binding === 'inputs.tests' ? input : plan(input).values.tests;
      const r = runPython(merger, cwd, { EXPECTED: '[0]', TESTS: wanted, INSTRUMENTATION: 'success' });
      assert.equal(r.code, 1, 'a small one-leg check must also reject an omitted requested method');
      assert.match(r.log, /testMissing did not run/);
    });
  });

  test('planner refuses malformed selections and retains existing input, chain and shard limits', () => {
    for (const tests of [selected + ',', selected + '\n', 'A##method', 'A;exit', ',' + selected]) {
      assert.notEqual(plan(tests).code, 0, tests);
    }
    for (const env of [{ SHARDS: '0' }, { SHARDS: '10' }, { OFFSET: '-1' }, { OFFSET: '100' }, { CHAIN: '4' }]) {
      assert.notEqual(plan(selected, env).code, 0, JSON.stringify(env));
    }
    assert.notEqual(plan('', { CHAIN: '1' }).code, 0);
    assert.notEqual(plan('A'.repeat(1001)).code, 0);
    assert.notEqual(plan('A'.repeat(501), { CHAIN: '' }).code, 0);
  });

  test('all three XML shards prove exactly 224 selected cases once', () => {
    const r = merge(); assert.equal(r.code, 0, r.log);
    assert.equal(r.values.summary, '224/224 selected device tests');
    assert.equal(r.values.failed, '0'); assert.equal(r.values.real_failed, '0');
  });

  test('one failing, error or skipped case fails the complete selected chain and is counted', () => {
    for (const bad of ['failure', 'error', 'skipped']) {
      const r = merge({ mutate: ({ groups, xml }) => { groups[1][7].bad = bad; xml(1); } });
      assert.equal(r.code, 1, bad); assert.equal(r.values.failed, '1'); assert.equal(r.values.real_failed, '1');
      assert.equal(r.values.summary, '223/224 selected device tests');
    }
    assert.equal(merge({ instrumentation: 'failure' }).code, 1, 'green XML cannot hide a failed matrix leg');
  });

  test('missing leg, missing XML, missing same-class case and malformed XML cannot pass', () => {
    const mutations = [
      ({ dirs }) => rmSync(dirs[2], { recursive: true }),
      ({ dirs }) => rmSync(join(dirs[1], 'sample', 'outputs', 'TEST-fixture.xml')),
      ({ groups, xml }) => { groups[0].pop(); xml(0); },
      ({ dirs }) => writeFileSync(join(dirs[0], 'sample', 'outputs', 'TEST-fixture.xml'), '<broken'),
    ];
    for (const mutate of mutations) { const r = merge({ mutate }); assert.equal(r.code, 1, r.log); }
  });

  test('a failed case and a different shard without XML are both visible in focused and full failures', () => {
    for (const tests of [selected, '']) {
      const r = merge({ tests, instrumentation: 'failure', mutate: ({ dirs, groups, xml }) => {
        groups[0][0].bad = 'failure'; xml(0);
        rmSync(join(dirs[1], 'sample'), { recursive: true });
      } });
      assert.equal(r.code, 1); assert.equal(r.values.failed, '1'); assert.equal(r.values.real_failed, '1');
      assert.equal(r.values.case_note, '1 failed test case, no XML cases on shard 1');
    }
    assert.match(workflow, /case_note: \$\{\{ steps\.check\.outputs\.case_note \}\}/);
    assert.match(workflow, /CASE_NOTE: \$\{\{ needs\.merge\.outputs\.case_note \}\}/);
    const failures = workflow.split('\n').filter(line => line.trim().startsWith('status failure '));
    assert.equal(failures.length, 2);
    // Only evaluate the two status arguments. Do not invoke a GitHub client.
    for (const line of failures) {
      const result = spawnSync('/bin/bash', ['-eu', '-c', 'status() { printf "%s" "${2:0:140}"; }\n' + line], {
        encoding: 'utf8', env: { PATH: '', CHAIN: '2', ATTEMPT: '1', INSTRUMENTATION: 'failure', MERGE: 'failure',
          APK_SIZE: 'success', CASE_NOTE: '1 failed test case, no XML cases on shard 1', INFRA: 'x'.repeat(180) }
      });
      assert.equal(result.status, 0, result.stderr);
      assert.match(result.stdout, /1 failed test case, no XML cases on shard 1/);
      if (line.includes('$CHAIN')) assert.match(result.stdout, /^run 2 of 3 failed:/);
    }
  });

  test('duplicate, unrequested and substituted cases cannot satisfy the selected suite digest', () => {
    const mutations = [
      ({ groups, xml }) => { groups[1].push(groups[0][0]); xml(1); },
      ({ groups, xml }) => { groups[0].push(groups[0][0]); xml(0); },
      ({ groups, xml }) => { groups[0][0] = { cls: prefix + 'Unrequested', method: 'testOne' }; xml(0); },
      ({ groups, xml }) => { groups[0][0].method = 'testSubstituted'; xml(0); },
    ];
    for (const mutate of mutations) { const r = merge({ mutate }); assert.equal(r.code, 1, r.log); }
  });

  test('proof requires correct index, count, offset, chosen count, total and digest on every leg', () => {
    for (const change of [{ index: 0 }, { of: 2 }, { offset: 1 }, { selected: 1 }, { total: 223 }, { digest: '0'.repeat(64) },
        { index: 'invalid' }, { selected: '-1' }]) {
      const r = merge({ mutate: ({ proof }) => proof(1, change) }); assert.equal(r.code, 1, JSON.stringify(change));
    }
    for (const mutate of [
      ({ dirs }) => rmSync(join(dirs[0], 'shard.txt')),
      ({ dirs }) => { mkdirSync(join(dirs[0], 'extra')); writeFileSync(join(dirs[0], 'extra', 'shard.txt'), 'index=0'); },
      ({ dirs }) => writeFileSync(join(dirs[0], 'shard.txt'), 'index=0 index=0 of=3 offset=0 selected=75 total=224 digest=x'),
      ({ dirs }) => {
        const path = join(dirs[0], 'shard.txt'), first = readFileSync(path, 'utf8');
        writeFileSync(path, first + first.replace('total=224', 'total=223'));
      },
    ]) assert.equal(merge({ mutate }).code, 1);
  });

  test('moving a case to the wrong leg fails even with updated counts and identical complete union', () => {
    const r = merge({ mutate: ({ groups, xml, proof }) => {
      groups[1].push(groups[0].pop()); xml(0); xml(1); proof(0); proof(1);
    } });
    assert.equal(r.code, 1); assert.match(r.log, /wrong focused shard assignment/);
  });

  test('mixed sample and core selection runs every requested core case only in leg zero', () => {
    const guard = { cls: 'org.lemma.browser.core.Guard', method: 'testAllow' };
    const tests = `${selected},${fullName(guard)}`;
    const good = merge({ tests, core: [guard] }); assert.equal(good.code, 0, good.log);
    assert.equal(good.values.summary, '225/225 selected device tests');
    assert.equal(merge({ tests }).code, 1, 'missing requested core method fails the merged evidence');
    const wrongLeg = merge({ tests, mutate: ({ dirs }) => report(join(dirs[1], 'browser-core', 'outputs', 'TEST-core.xml'), [guard]) });
    assert.equal(wrongLeg.code, 1); assert.match(wrongLeg.log, /core selected tests must run only in shard 0/);
    const wrongApk = merge({ mutate: ({ dirs, groups }) => report(join(dirs[0], 'browser-core', 'outputs', 'TEST-core.xml'), [groups[0][0]]) });
    assert.equal(wrongApk.code, 1); assert.match(wrongApk.log, /wrong APK report/);
  });

  test('extra or duplicate artifact directories are refused instead of silently replacing evidence', () => {
    for (const name of ['extra-shard3', 'duplicate-shard0']) {
      const r = merge({ mutate: ({ cwd }) => mkdirSync(join(cwd, 'shards', name)) });
      assert.equal(r.code, 1); assert.match(r.log, /duplicate or unexpected/);
    }
  });

  test('infrastructure evidence does not hide an assertion failure on another working leg', () => {
    const r = merge({ instrumentation: 'failure', mutate: ({ dirs, groups, xml }) => {
      writeFileSync(join(dirs[2], 'infra.txt'), 'emulator lost');
      groups[1][0].bad = 'failure'; xml(1);
    } });
    assert.equal(r.code, 1); assert.equal(r.values.real_failed, '1'); assert.match(r.values.infra, /emulator lost/);
    assert.match(workflow, /\$\{REAL_FAILED:-1\} == 0 && \$ATTEMPT == 1/);
    assert.match(workflow, /\$INSTRUMENTATION == success && \$MERGE == success/);
    assert.match(workflow, /fail-fast: false/);
  });

  test('actual focused shell passes filtered suite to every sample shard and core only to leg zero', () => {
    const begin = workflow.indexOf('          # The class filter');
    // The comment is nested inside the selected branch; indentation is retained by Bash.
    const actualBegin = begin >= 0 ? begin : workflow.indexOf('            # The class filter');
    const finish = workflow.indexOf("          python3 - <<'PYTEST'", actualBegin);
    assert.ok(actualBegin > 0 && finish > actualBegin);
    const body = workflow.slice(actualBegin, finish).replace(/          fi\n\s*$/, '');
    for (const count of [1, 3]) for (let shard = 0; shard < count; shard++) scratch(cwd => {
      const trace = join(cwd, 'calls'); mkdirSync(join(cwd, 'evidence'));
      const proof = 'LemmaShard: index=0 of=3 offset=0 selected=75 total=224 digest=proof\n';
      writeFileSync(join(cwd, 'evidence', 'logcat.txt'), proof + proof.replace('total=224', 'total=223'));
      writeFileSync(join(cwd, 'gradlew'), '#!/usr/bin/env python3\nimport json,os,sys\nwith open(os.environ["TRACE"],"a") as f: f.write(json.dumps(sys.argv[1:])+"\\n")\n', { mode: 0o755 });
      const r = spawnSync('bash', ['-e', '-c', 'emulator_lost() { return 1; }\n' + body], { cwd, encoding: 'utf8', env: {
        ...process.env, TRACE: trace, TESTS: selected + ',org.lemma.browser.core.Guard#testAllow', SHARD: String(shard), FOCUSED_SHARDS: String(count) } });
      assert.equal(r.status, 0, r.stdout + r.stderr);
      const calls = readFileSync(trace, 'utf8').trim().split('\n').map(JSON.parse);
      const sample = calls.find(args => args.includes(':sample:connectedDebugAndroidTest'));
      assert.ok(sample.includes('-Pandroid.testInstrumentationRunnerArguments.class=' + selected));
      assert.equal(calls.some(args => args[1] === 'strict' && args[2] === ':browser-core:connectedDebugAndroidTest'), shard === 0);
      const shardArgs = sample.filter(arg => /Arguments\.(numShards|shardIndex|shardOffset)=/.test(arg));
      assert.equal(shardArgs.length, count === 1 ? 0 : 3);
      if (count > 1) assert.ok(shardArgs.includes('-Pandroid.testInstrumentationRunnerArguments.shardIndex=' + shard));
      if (count > 1) assert.equal(readFileSync(join(cwd, 'evidence/shard.txt'), 'utf8').trim().split('\n').length, 2,
        'capture must preserve duplicate or conflicting runner proofs for the merger to reject');
    });
  });

  test('per-leg check permits a valid subset only when the merged focused proof will be required', () => {
    for (const count of [1, 3]) scratch(cwd => {
      report(join(cwd, 'sample/build/outputs/androidTest-results/connected/TEST-fixture.xml'), [cases[0]]);
      mkdirSync(join(cwd, 'evidence')); writeFileSync(join(cwd, 'evidence/shard.txt'), 'index=0');
      const r = runPython(perLeg, cwd, { TESTS: selected, FOCUSED_SHARDS: String(count) });
      assert.equal(r.code, count === 3 ? 0 : 1, r.log);
    });
  });
}
