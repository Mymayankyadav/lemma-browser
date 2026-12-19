// SPDX-License-Identifier: MPL-2.0
// Run: node --test scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { evaluateGate, integrationGate, isIntegrationPR } from '../gate.mjs';
import { CONFIG, repoPath, matches, parseLine1, validAgentName, boardTaskFor, scopeFindings, dependencyChanges, loadBoard, BOARD_URL } from '../lib.mjs';

const R = CONFIG.repo;
const BOARD = {
  T1: { repo: R, title: 'Engine', lane: 'roadmap', lock: true, done: false, scope: ['engine/**', 'tests/**', '**/src/test/**'], scope_open: false, scope_unreadable: [], dependencies: [], pr: null },
  T2: { repo: R, title: 'Shell', lane: 'roadmap', lock: false, done: false, scope: ['shell/**'], scope_open: false, scope_unreadable: ['the settings screens'], dependencies: [], pr: 4 },
  T3: { repo: R, title: 'Deps', lane: 'roadmap', lock: false, done: false, scope: ['**'], scope_open: false, scope_unreadable: [], dependencies: ['okio'], pr: null },
  OLD: { repo: R, title: 'Done', lane: 'roadmap', lock: false, done: true, scope: ['x/**'], scope_open: false, scope_unreadable: [], dependencies: [], pr: null },
  CTL: { repo: R, title: 'Control', lane: 'control', lock: false, done: false, scope: [], scope_open: false, scope_unreadable: [], dependencies: [], pr: null },
  BUG9: { repo: R, title: 'Fix bug', lane: 'bugs', lock: false, done: false, scope: [], scope_open: true, scope_unreadable: [], dependencies: [], pr: null },
  OTHER: { repo: 'somewhere-else', title: 'x', lane: 'roadmap', lock: false, done: false, scope: ['**'], scope_open: false, scope_unreadable: [], dependencies: [], pr: null },
};
const f = (filename, status = 'added', patch = '@@\n+x') => ({ filename, status, patch });
const ctx = (over = {}) => ({ number: 20, title: 'T1 Engine', body: 'Task: T1 · Agent: chat-2#k7q3\n\nbody', author: 'crew-bot', board: BOARD,
  files: [f('engine/a.kt'), f('tests/a.kt')], openPrs: [], ...over });
const rules = (c) => evaluateGate(c).failures.map((x) => x.rule);

test('a task PR inside its Scope passes; docs/current/<ID>.md and NEXT.md are always allowed', () => {
  assert.deepEqual(rules(ctx({ files: [f('engine/a.kt'), f('docs/current/T1.md'), f('NEXT.md', 'modified')] })), []);
  assert.equal(evaluateGate(ctx()).task, 'T1');
});
test('rule 1: title and line 1', () => {
  assert.deepEqual(rules(ctx({ title: 'Engine work' })), ['TASK-ID']);
  assert.deepEqual(rules(ctx({ body: 'Agent: chat-2#k7q3 · Item: T1' })), ['BODY-LINE-1']);
  assert.deepEqual(rules(ctx({ body: 'Task: T2 · Agent: chat-2#k7q3' })), ['BODY-LINE-1']);
  assert.deepEqual(rules(ctx({ body: 'Task: T1 · Agent: someone' })), ['AGENT-NAME']);
});
test('rule 2: unknown, other-repo, done and Control-lane tasks fail; an unreadable board fails', () => {
  assert.deepEqual(rules(ctx({ title: 'T99 nothing', body: 'Task: T99 · Agent: chat-2#k7q3' })), ['TASK-ID']);
  assert.deepEqual(rules(ctx({ title: 'OTHER x', body: 'Task: OTHER · Agent: chat-2#k7q3' })), ['TASK-ID']);
  assert.deepEqual(rules(ctx({ title: 'OLD Done', body: 'Task: OLD · Agent: chat-2#k7q3', files: [f('x/a')] })), ['TASK-DONE']);
  assert.deepEqual(rules(ctx({ title: 'CTL Control', body: 'Task: CTL · Agent: chat-2#k7q3', files: [] })), ['TASK-CONTROL']);
  const r = evaluateGate(ctx({ board: null, boardError: 'HTTP 404' }));
  assert.deepEqual(r.failures.map((x) => x.rule), ['TASK-BOARD']);
  assert.match(r.failures[0].msg, /HTTP 404/);
});
test('an in-flight PR named as the task PR keeps its title and body', () => {
  assert.deepEqual(rules(ctx({ number: 4, title: 'T2 · Add the shell', body: '## Scope\nstuff', files: [f('shell/a.kt')] })), []);
  assert.deepEqual(boardTaskFor(4, 'anything', BOARD), { id: 'T2', via: 'pr' });
});
test('rule 3: one open PR per task', () => {
  const r = evaluateGate(ctx({ openPrs: [{ number: 5, title: 'T1 Engine', body: '' }, { number: 20, title: 'T1 Engine', body: '' }] }));
  assert.deepEqual(r.failures.map((x) => x.rule), ['ONE-PR-PER-TASK']);
  assert.match(r.failures[0].msg, /#5/);
  assert.doesNotMatch(r.failures[0].msg, /#20/);
  assert.deepEqual(rules(ctx({ title: 'T2 x', body: 'Task: T2 · Agent: chat-2#k7q3', files: [f('shell/a')], openPrs: [{ number: 4, title: 'old title', body: '' }] })), ['ONE-PR-PER-TASK']);
});
test('rule 4: Scope fails outside paths, warns when the Scope line has prose, is open for bugs', () => {
  const r = evaluateGate(ctx({ files: [f('engine/a.kt'), f('README.md')] }));
  assert.deepEqual(r.failures.map((x) => x.rule), ['TASK-SCOPE']);
  assert.match(r.failures[0].msg, /README\.md/);
  assert.match(r.failures[0].msg, /Notes for Control/);
  const h = evaluateGate(ctx({ title: 'T2 Shell', body: 'Task: T2 · Agent: chat-2#k7q3', number: 21, files: [f('shell/a'), f('settings/b')] }));
  assert.deepEqual(h.failures, []);
  assert.match(h.warnings.join(' '), /the settings screens.*settings\/b/);
  assert.deepEqual(rules(ctx({ title: 'BUG9 Fix bug', body: 'Task: BUG9 · Agent: codex-B-BUG9-1', files: [f('anything/x.kt')] })), []);
  assert.deepEqual(scopeFindings(BOARD.T1, 'T1', ['docs/current/T1.md', 'NEXT.md', 'engine/x', 'z']), { outside: ['z'], hint: false });
});
test('rule 5: protected paths, and rules: PRs only from the Owner', () => {
  const p = CONFIG.protected.find((g) => g.startsWith('.github')).replace('**', 'workflows/x.yml');
  assert.ok(rules(ctx({ files: [f('engine/a'), f(p)] })).includes('PROTECTED-PATH'));
  assert.ok(rules(ctx({ files: [f('engine/a'), f('AGENTS.md', 'modified')] })).includes('PROTECTED-PATH'));
  assert.deepEqual(rules(ctx({ title: 'rules: v4', body: '', author: CONFIG.owner, files: [f(p)] })), []);
  assert.deepEqual(rules(ctx({ title: 'rules: v4', body: '', author: 'crew-bot', files: [f(p)] })), ['RULES-AUTHOR']);
});
test('rule 6: dependency changes need the spec\'s Dependencies line', () => {
  const g = CONFIG.manifests.gradle.includes('**/*.gradle') ? 'engine/build.gradle' : 'build.gradle';
  const dep = f(g, 'modified', "@@\n+    implementation 'com.squareup.okio:okio:3.9.0'");
  assert.ok(rules(ctx({ files: [f('engine/a'), { ...dep, filename: 'engine/build.gradle' }] })).includes('DEPENDENCIES'));
  const other = f('engine/build.gradle', 'modified', "@@\n+    namespace = \"x\"\n-    minSdk = 26\n+    implementation project(':browser-core')\n+    classpath = sourceSets.test.runtimeClasspath");
  assert.deepEqual(rules(ctx({ files: [other] })), []);
  const allowed = evaluateGate(ctx({ title: 'T3 Deps', body: 'Task: T3 · Agent: chat-2#k7q3', files: [{ ...dep, filename: 'engine/build.gradle' }] }));
  assert.deepEqual(allowed.failures, []);
  assert.match(allowed.warnings.join(' '), /okio/);
  for (const whole of CONFIG.manifests.whole) {
    const name = whole.replace('**/', 'x/');
    assert.deepEqual(dependencyChanges([f(name, 'modified', '@@\n+anything')]), [name], whole);
  }
  if (CONFIG.manifests.npm.length) {
    assert.deepEqual(dependencyChanges([f('package.json', 'modified', '@@\n+    "left-pad": "^1.3.0",')]), ['package.json']);
    assert.deepEqual(dependencyChanges([f('package.json', 'modified', '@@\n+    "lint": "eslint ."')]), []);
  }
  assert.deepEqual(dependencyChanges([{ filename: 'engine/build.gradle', status: 'modified' }]), ['engine/build.gradle']); // patch too large to show
  for (const line of ["implementation('org.jetbrains.kotlin:kotlin-stdlib') {", "api libs.okio", "id 'com.android.library' version '8.11.1'", 'alias(libs.plugins.kotlin)', "classpath 'com.android.tools.build:gradle:8.11.1'"]) {
    assert.deepEqual(dependencyChanges([f('a/build.gradle', 'modified', `@@\n+    ${line}`)]), ['a/build.gradle'], line);
  }
});
test('helpers: globs, names, line 1', () => {
  assert.ok(matches('a/b/c.kt', 'a/**'));
  assert.ok(matches('x/y/z.test.kt', '*.test.*'));
  assert.ok(!matches('a/b', 'b/**'));
  for (const n of ['chat-2#k7q3', 'codex-B-A9-1', 'codex-R-B11-b08f629-2', 'codex-C-OS-L6-1']) assert.ok(validAgentName(n), n);
  for (const n of ['lemma-1', 'chat-2', 'codex-x', 'priority']) assert.ok(!validAgentName(n), n);
  for (const n of ['claude-R-BF2-5a47d52-1', 'claude-C-OS-L28-1']) assert.ok(validAgentName(n), n);
  for (const n of ['claude', 'claude-x', 'claude-Z-A9-1']) assert.ok(!validAgentName(n), n);
  assert.deepEqual(parseLine1('Task: B11 · Agent: chat-2#k7q3\nx'), { task: 'B11', agent: 'chat-2#k7q3' });
  assert.deepEqual(parseLine1('Agent: chat-438003#abf8 · Item: B11'), { task: 'B11', agent: 'chat-438003#abf8', legacy: true });
  assert.equal(parseLine1('## Scope'), null);
});
test('the board is read from lemma-control, with CI_BOT_TOKEN as the fallback', async () => {
  const ok = (tasks) => ({ ok: true, status: 200, json: async () => ({ version: 1, tasks }) });
  assert.deepEqual(await loadBoard(async (u) => { assert.equal(u, BOARD_URL); return ok({ A: 1 }); }, ''), { A: 1 });
  const seen = [];
  assert.deepEqual(await loadBoard(async (u, o) => { seen.push(o.headers.authorization); return u === BOARD_URL ? { ok: false, status: 404 } : ok({ B: 2 }); }, 'tok'), { B: 2 });
  assert.deepEqual(seen, [undefined, 'Bearer tok']);
  await assert.rejects(loadBoard(async () => ({ ok: false, status: 404 }), ''), /HTTP 404/);
});

const integration = { number: 121, commits: 1, base: { ref: 'main', repo: { id: 1 } },
  head: { ref: 'integration/' + CONFIG.repo, repo: { id: 1 }, sha: 'a'.repeat(40) } };

test('integration requires exact branch, same repository and main', () => {
  assert.ok(isIntegrationPR(integration));
  for (const head of [{ ref: 'integration/other' }, { ref: integration.head.ref + '-test' }, { repo: { id: 2 } }]) {
    assert.equal(isIntegrationPR({ ...integration, head: { ...integration.head, ...head } }), false);
  }
  assert.equal(isIntegrationPR({ ...integration, base: { ...integration.base, ref: 'dev' } }), false);
});

test('integration lists only included tasks and checks every original head and scope', async () => {
  const head = 'b'.repeat(40);
  const ready = { author_association: 'OWNER', body: 'Ready · Head: ' + head + '\nAgent: chat-405693#y7zy' };
  const task = { number: 31, title: 'T1 Engine', body: 'Task: T1 · Agent: chat-405693#y7zy',
    base: { ref: integration.head.ref }, head: { sha: head }, merged_at: '2026-12-17', merge_commit_sha: integration.head.sha };
  const closed = [task, { ...task, number: 30, merge_commit_sha: 'old' }];
  const commits = [{ sha: integration.head.sha }];
  const ctx = { board: { T1: { repo: CONFIG.repo, done: true, scope: ['engine/**'] } } };
  let comments = [ready], filename = 'engine/test.js';
  const run = () => integrationGate(integration, ctx, async path => {
    if (path.endsWith('/commits')) return commits;
    if (path.includes('/pulls?state=closed&base=integration%2F')) return closed;
    if (path.endsWith('/files')) return [{ filename }];
    if (path.endsWith('/comments')) return comments;
    assert.fail(path);
  });
  const ok = await run();
  assert.deepEqual(ok.failures, []);
  assert.deepEqual(ok.tasks, ['#31 — T1 at ' + head]);
  for (const invalid of [[], [{ ...ready, body: ready.body.replace(head, integration.head.sha) }],
    [{ ...ready, author_association: 'NONE' }], [{ ...ready, body: ready.body + '\nrelay' }]]) {
    comments = invalid;
    assert.equal((await run()).failures[0].rule, 'INTEGRATION-READY');
  }
  comments = [ready];
  filename = 'outside.js';
  assert.ok((await run()).failures.some(f => f.rule === 'TASK-SCOPE'));
  filename = 'engine/test.js';
  commits.unshift({ sha: 'first' });
  assert.equal((await run()).failures[0].rule, 'INTEGRATION-HISTORY');
  integration.commits = 2;
  assert.equal((await run()).failures[0].rule, 'INTEGRATION-PR');
  closed.push({ ...task, number: 32, title: 'Unknown task', merge_commit_sha: 'first', head: { sha: 'c'.repeat(40) } });
  assert.deepEqual((await run()).failures.map(f => f.rule), ['TASK-ID', 'INTEGRATION-READY']);
});

// API fixtures. The six landed tasks use separate heads, file lists and Ready comments.
// The repair is checked via the commit endpoint, never via a seventh task PR.
function browserRepair() {
  const components = [
    [103, 'B49', '81dbe64b40fb1df1d6e585fe78a338db4f10afe0'],
    [106, 'B51', 'd226b279f9447701a4e1fec1f2969b5886bddd90'],
    [94, 'B48', '5bb1ab82badac3cd43175ba8a05ff14a48e66239'],
    [105, 'B50', '2617835cd11d3c3c20e1ecd0fdb769d060a7dc02'],
    [102, 'B52', '72cafab943cb17925e8277106f919859b799c971'],
    [123, 'B52-K', '973972a4a5fae0b38276baca2c90b8b14148b838'],
  ];
  const sha = '98d832ac1b5df7f251c9735256b2ca9087248b00';
  const repo = { id: 1479538172, full_name: 'Mymayankyadav/lemma-browser' };
  const pr = { number: 120, user: { login: 'Mymayankyadav' }, title: 'Integration: lemma-browser', commits: 7,
    base: { ref: 'main', repo: { ...repo } }, head: { ref: 'integration/lemma-browser', sha, repo: { ...repo } } };
  const board = {}, closed = [], files = {}, comments = {}, reads = [];
  const commits = components.map(([, , sha]) => ({ sha })).concat({ sha });
  for (const [number, id, merge_commit_sha] of components) {
    const head = String(number).padStart(40, '0');
    board[id] = { repo: R, done: true, scope: [id + '/**'], scope_open: false };
    closed.push({ number, title: id + ' Component', body: 'Task: ' + id + ' · Agent: chat-2#k7q3',
      head: { sha: head }, base: { ref: pr.head.ref }, merged_at: '2026-12-18', merge_commit_sha });
    files[number] = [f(id + '/code.kt')];
    comments[number] = [{ author_association: 'OWNER', body: 'Ready · Head: ' + head + '\nAgent: chat-2#k7q3' }];
  }
  board.B48.scope.push('agent/**', 'testing/**');
  const detail = { sha, parents: [commits[5]], commit: { tree: { sha: 'be06507489f14ca1c7f6ee04862c34311c3dddaf' },
    message: 'Defer driving caption lookups during held clicks\n\nAgent: chat-912454#wnmf' }, files: [
    { ...f('agent/DriveStep.kt', 'modified'), sha: '49ba84dfa8242dfd0184ca2461fdfb983b2193a1' },
    { ...f('agent/GeckoDriveBrowser.kt', 'modified'), sha: '741b2123fd662c4301eec48ae53b8eaf8b4a9460' },
    { ...f('testing/src/test/presentation/kotlin/org/lemma/browser/approvals/B40DrivePresentationCheck.kt', 'modified'),
      sha: 'c7dbeef71ba5e5bc0b56082a9073ce2477a0e69f' },
  ] };
  const list = async path => {
    if (path.endsWith('/commits')) return commits;
    if (path.includes('/pulls?state=closed&base=')) return closed;
    const [, number, kind] = path.match(/\/(\d+)\/(files|comments)$/);
    return (kind === 'files' ? files : comments)[number] || [];
  };
  const read = async (method, path) => {
    assert.equal(method, 'GET');
    assert.ok(path.endsWith('/commits/' + sha));
    reads.push(path);
    return detail;
  };
  return { pr, board, closed, commits, files, comments, detail, reads, list,
    run: () => integrationGate(pr, { board }, list, read) };
}

test('the sealed #120 repair follows six individually verified tasks and confers no task identity', async () => {
  const x = browserRepair();
  const result = await x.run();
  assert.deepEqual(result.failures, []);
  assert.equal(result.repair, x.pr.head.sha);
  assert.equal(result.tasks.length, 6);
  assert.equal(boardTaskFor(120, x.pr.title, x.board), null);
  assert.equal(x.reads.length, 1);
  for (const p of x.closed) {
    const [ready] = x.comments[p.number].splice(0);
    assert.ok((await x.run()).failures.some(f => f.rule === 'INTEGRATION-READY'), p.title);
    x.comments[p.number].push(ready);
    const previous = x.files[p.number];
    x.files[p.number] = [f('outside/another.kt')];
    assert.ok((await x.run()).failures.some(f => f.rule === 'TASK-SCOPE'), p.title);
    x.files[p.number] = previous;
  }
});

test('the exception rejects changed identity, history, task provenance, commit, Agent, paths and Scope', async () => {
  const changes = [
    x => x.pr.number++, x => x.pr.user.login = 'other', x => x.pr.base.ref = 'dev',
    x => x.pr.title = 'B48 Renamed integration', x => x.board.B48.pr = 120,
    x => { x.board.B48.pr = 94; x.closed[2].title = 'rules: renamed component'; },
    x => x.pr.head.ref += '-other', x => x.pr.head.repo.full_name = 'other/lemma-browser',
    x => x.pr.head.repo.id++, x => x.pr.head.repo.id = ++x.pr.base.repo.id,
    x => x.closed.pop(), x => x.closed.push(x.closed[0]), x => x.closed[1].merged_at = null,
    x => x.closed[2].number++, x => x.closed[2].title = 'B50 Another task',
    x => x.closed.push({ ...x.closed[0], merge_commit_sha: x.detail.sha }),
    x => x.commits.splice(0, 2, x.commits[1], x.commits[0]), x => x.commits[0] = x.commits[1],
    x => { x.commits.shift(); x.pr.commits--; }, x => { x.commits.push(x.commits.at(-1)); x.pr.commits++; },
    x => x.detail.sha = 'a'.repeat(40), x => x.detail.commit.tree.sha = 'b'.repeat(40),
    x => x.detail.parents.pop(), x => x.detail.parents.push(x.commits[0]), x => x.detail.parents[0] = x.commits[4],
    x => x.detail.commit.message = 'No signature', x => x.detail.commit.message += '\nAgent: chat-912454#wnmf',
    x => x.detail.commit.message += '\nOther line', x => x.detail.commit.message = 'Agent: chat-2#k7q3',
    x => x.detail.files.pop(), x => x.detail.files.push(f('agent/Other.kt')),
    x => x.detail.files[0] = x.detail.files[1], x => x.detail.files[0].status = 'added',
    x => x.detail.files[0].previous_filename = 'ci/gate.json', x => x.detail.files[1].sha = 'c'.repeat(40),
    x => x.detail.files[0].filename = 'agent/Other.kt', x => x.detail.files[2].filename = 'scripts/ci/gate.mjs',
    x => x.detail.files[0].filename = 'gradle/verification-metadata.xml',
    x => x.board.B48.scope.pop(), x => x.board.B48.scope_open = true,
  ];
  for (const change of changes) {
    const x = browserRepair();
    change(x);
    const result = await x.run();
    assert.ok(result.failures.some(f => ['INTEGRATION-REPAIR', 'INTEGRATION-HISTORY'].includes(f.rule)), String(change));
    assert.ok(!result.repair);
  }
});

test('a different direct commit cannot opt in by copying the trailer or title', async () => {
  const x = browserRepair();
  x.pr.head.sha = x.commits.at(-1).sha = 'f'.repeat(40);
  x.commits.at(-1).commit = x.detail.commit;
  assert.deepEqual((await x.run()).failures.map(f => f.rule), ['INTEGRATION-REPAIR', 'INTEGRATION-PR']);
  assert.equal(x.reads.length, 0);
});

// One PR, one validated squash, and independently attributed integration cycles.
// Keep the task-head tree distinct so an unchanged earlier integration path
// cannot be sourced from an older task base.
function sequence() {
  const x = browserRepair(), endpoints = new Map(), calls = [];
  const sha = n => n.toString(16).padStart(40, '0');
  const set = (url, data) => { endpoints.set(url, data); return data; };
  const user = { login: 'Mymayankyadav', id: 69465219, type: 'User' };
  const entry = (path, id) => ({ path, mode: '100644', type: 'blob', sha: sha(id) });
  const tree = (id, rows) => set('/git/trees/' + id + '?recursive=1', { sha: id, truncated: false, tree: rows });
  const initial = entry('agent/Existing.kt', 30);
  let state = tree(x.detail.commit.tree.sha, [initial]);
  const append = (n, message, rows) => {
    const id = sha(n), root = sha(n + 1000);
    const detail = set('/commits/' + id, { sha: id, parents: [{ sha: x.pr.head.sha }],
      commit: { message, tree: { sha: root }, verification: { verified: true }, committer: { name: 'GitHub' } } });
    state = tree(root, structuredClone(rows));
    x.commits.push({ sha: id });
    x.pr.head.sha = id;
    x.pr.commits++;
    return detail;
  };
  const cycle = (head, n, passed = false) => {
    const status = { id: n, context: 'e2e-focused', created_at: '2026-12-19T01:03:00Z', state: passed ? 'success' : 'failure',
      description: passed ? '3 of 3 passed (attempt 1)' : 'run 2 of 3 failed: instrumentation failure',
      target_url: 'https://github.com/Mymayankyadav/lemma-browser/actions/runs/' + n };
    set('/commits/' + head + '/status', { sha: head, statuses: [status] });
    const run = set('/actions/runs/' + n, { id: n, repository: x.pr.head.repo, workflow_id: 440950951,
      path: '.github/workflows/full-e2e.yml', head_branch: 'main', event: 'workflow_dispatch',
      status: 'completed', conclusion: passed ? 'success' : 'failure' });
    return { run, status };
  };
  const task = (n = 130, id = 'B53') => {
    const title = id + ' Later board task', head = sha(n + 500), agent = 'chat-474196#jo2d';
    const path = 'docs/current/' + id + '.md', addition = entry(path, n + 600);
    x.board[id] = { repo: R, done: true, scope_open: false, scope: [path], pr: null, lane: 'roadmap' };
    const message = title + ' (#' + n + ')\n\nTask: ' + id + '\nAgent: ' + agent +
      '\nApproved by: no review (integration branch: gate and three focused runs passed)\nMerged by CI (scripts/ci/approve.mjs).';
    const detail = append(n, message, [...state.tree, addition]);
    const row = { number: n, title, body: 'Task: ' + id + ' · Agent: ' + agent + '\n\nFocused tests: FixtureTest',
      head: { sha: head, ref: 'task/' + id, repo: { ...x.pr.head.repo } },
      base: { ref: x.pr.head.ref, repo: { ...x.pr.head.repo } }, user: { ...user },
      state: 'closed', merged_at: '2026-12-19T01:05:00Z', merge_commit_sha: detail.sha };
    x.closed.push(row);
    const actual = set('/pulls/' + n, { ...structuredClone(row), merged: true, merged_by: { ...user }, changed_files: 1 });
    const source = tree(sha(n + 900), [structuredClone(addition)]);
    const original = set('/git/commits/' + head, { sha: head, tree: { sha: source.sha } });
    const file = { ...f(path), sha: addition.sha };
    x.files[n] = [file];
    const ready = { author_association: 'OWNER', body: 'Ready · Head: ' + head + '\nAgent: chat-912454#wnmf',
      created_at: '2026-12-19T01:01:00Z' };
    x.comments[n] = [ready];
    return { detail, row, actual, file, ready, source, original, landed: state, ...cycle(head, n + 700, true) };
  };
  const repair = (n, path = 'agent/Existing.kt') => {
    const updated = entry(path, n + 800);
    const detail = append(n, 'Repair\n\nAgent: chat-912454#wnmf',
      [...state.tree.filter(r => r.path !== path), updated]);
    detail.files = [{ ...f(path, 'modified'), sha: updated.sha }];
    return detail;
  };
  const sync = n => {
    const previous = x.pr.head.sha, main = sha(3100), base = sha(3200), mainTree = sha(3300);
    const rule = entry('scripts/ci/approved.mjs', 3400);
    const detail = append(n, 'Sync approved rules\n\nAgent: chat-912454#wnmf', [...state.tree, rule]);
    detail.parents.push({ sha: main });
    set('/git/ref/heads/main', { ref: 'refs/heads/main', object: { sha: main } });
    set('/compare/' + previous + '...' + main, { base_commit: { sha: previous },
      merge_base_commit: { commit: { tree: { sha: base } } } });
    set('/git/commits/' + main, { sha: main, tree: { sha: mainTree } });
    tree(base, [initial]);
    tree(mainTree, [initial, rule]);
    return { detail, landed: state };
  };
  const read = async (method, url) => {
    assert.equal(method, 'GET');
    const path = url.slice(repoPath('').length);
    calls.push(path);
    if (path === '/commits/' + x.detail.sha) return x.detail;
    if (path.endsWith('/status') && !endpoints.has(path)) return { sha: path.split('/')[2], statuses: [] };
    assert.ok(endpoints.has(path), path);
    return endpoints.get(path);
  };
  return { ...x, endpoints, calls, task, repair, cycle, initial, sync,
    run: () => integrationGate(x.pr, { board: x.board }, x.list, read) };
}

test('later squashes before, after and between repairs use only already-landed Scopes', async () => {
  const x = sequence();
  x.cycle(x.detail.sha, 401);
  const first = x.repair(400), b53 = x.task();
  x.cycle(b53.detail.sha, 402);
  const second = x.repair(403, b53.file.filename);
  x.task(131, 'B54');
  const result = await x.run();
  assert.deepEqual(result.failures, []);
  assert.deepEqual(result.repairs, [first.sha, second.sha]);
  assert.deepEqual(result.syncs, []);
  assert.equal(result.tasks.length, 8);
  assert.equal(result.tasks[6], '#130 — B53 at ' + b53.row.head.sha);
  assert.equal(result.repair, x.detail.sha);
  const y = sequence();
  y.cycle(y.detail.sha, 411);
  y.repair(410, 'docs/current/B53.md');
  y.task();
  assert.match((await y.run()).failures[0].msg, /outside explicit component Scope/);
});

test('the task head and a prior cycle cannot authorize a repair after a new squash', async () => {
  const x = sequence();
  x.cycle(x.detail.sha, 601);
  const task = x.task();
  x.repair(450, task.file.filename);
  assert.match((await x.run()).failures[0].msg, /No completed CI cycle/);
  x.cycle(task.detail.sha, 602);
  assert.deepEqual((await x.run()).failures, []);
  x.repair(451);
  assert.match((await x.run()).failures[0].msg, /No completed CI cycle/);
});

test('later task requires a unique actual owner merge into the same integration and an unambiguous task', async () => {
  const invalid = [
    (t,x) => x.closed.push(t.row), (t,x) => x.closed.push({ ...t.row, number: 132 }),
    (t,x) => x.task(131, 'B53'), (t,x) => x.board.B53.repo = 'lemma-android',
    (t,x) => x.board.B53.pr = 131, (t,x) => x.board.B53.lane = 'control',
    t => t.actual.merged = false, t => t.actual.state = 'open', t => t.actual.merged_at = null,
    t => t.actual.merged_by.id++, t => t.actual.merged_by.login = 'other', t => t.actual.merged_by.type = 'Bot',
    t => t.actual.user.id++, t => t.actual.number++, t => t.actual.head.sha = 'a'.repeat(40),
    t => t.actual.head.ref += '-other', t => t.actual.head.ref = t.row.head.ref = 'rules/other',
    (t,x) => { x.board.B53.pr = 130; x.board.B54 = { ...x.board.B53 }; },
    t => t.actual.head.repo.id++, t => t.actual.base.repo.full_name = 'other/repo',
    t => t.actual.merge_commit_sha = 'a'.repeat(40), t => t.row.base.ref = 'main',
    t => t.actual.title = 'rules: pretend', t => t.actual.body = t.row.body = 'Task: B54 · Agent: chat-2#k7q3',
    t => t.actual.body = t.row.body = 'Task: B53 · Agent: bad\nFocused tests: FixtureTest',
    t => t.actual.body = t.row.body = 'Task: B53 · Agent: chat-2#k7q3',
    (t,x) => { x.board.B53.pr = 130; t.actual.title = t.row.title = 'B48 Another task'; },
  ];
  for (const change of invalid) {
    const x = sequence(), t = x.task(); change(t,x);
    const result = await x.run();
    assert.ok(result.failures.length, String(change));
    assert.ok(!result.repair && !result.repairs.length, String(change));
  }
});

test('complete task files and the trusted original-head Ready are required even with scope_open', async () => {
  const invalid = [
    (t,x) => x.files[130] = [], (t,x) => x.files[130].push(t.file),
    t => t.actual.changed_files++, (t,x) => x.board.B53.scope = [],
    (t,x) => { x.board.B53.scope_open = true; t.file.filename = 'agent/AnotherTask.kt'; },
    t => t.file.previous_filename = 'other/Outside.kt', t => t.file.previous_filename = 'ci/gate.json',
    (t,x) => { x.board.B53.scope = ['**']; t.file.filename = 'scripts/ci/focused.mjs'; },
    (t,x) => { x.board.B53.scope = ['**']; t.file.filename = 'gradle/libs.versions.toml'; },
    (t,x) => { x.board.B53.scope = ['**']; t.file.previous_filename = 'agent/build.gradle'; t.file.status = 'renamed'; },
    (t,x) => x.comments[130] = [], t => t.ready.author_association = 'NONE',
    t => t.ready.body = t.ready.body.replace(t.row.head.sha, t.detail.sha),
    t => t.ready.updated_at = '2026-12-19T01:03:00Z', t => t.ready.created_at = '2026-12-19T01:06:00Z',
  ];
  for (const change of invalid) {
    const x = sequence(), t = x.task(); change(t,x);
    assert.ok((await x.run()).failures.length, String(change));
    assert.ok(!x.calls.includes('/commits/' + t.detail.sha), String(change));
  }
});

test('the actual CI squash, task focused run and complete ordered tree transition are mandatory', async () => {
  const invalid = [
    t => t.detail.parents[0].sha = '9'.repeat(40), t => t.detail.parents.push({ sha: t.row.head.sha }),
    t => t.detail.commit.verification.verified = false, t => t.detail.commit.committer.name = 'other',
    t => t.detail.commit.message += '\nAgent: chat-912454#wnmf',
    t => t.detail.commit.message = t.detail.commit.message.replace('chat-474196#jo2d', 'chat-912454#wnmf'),
    t => t.detail.commit.message = t.detail.commit.message.replace('(#130)', '(#131)'),
    t => t.detail.commit.message = t.detail.commit.message.replace('Merged by CI', 'Manual merge'),
    t => t.status.state = 'pending', t => t.status.description = '2 of 3 passed (attempt 1)',
    t => t.status.created_at = '2026-12-19T02:00:00Z', t => delete t.status.created_at,
    (t,x) => x.endpoints.get('/commits/' + t.row.head.sha + '/status').statuses.push({ ...t.status, state: 'pending' }),
    t => t.status.target_url += '?other', t => t.run.status = 'in_progress', t => t.run.workflow_id++,
    t => t.run.repository = { ...t.run.repository, id: 42 }, t => t.run.conclusion = 'failure',
    t => t.original.sha = 'f'.repeat(40), t => t.file.sha = 'f'.repeat(40),
    t => t.source.tree[0].sha = 'f'.repeat(40), t => t.source.tree[0].mode = '100755',
    t => t.landed.tree[0].mode = '100755', t => t.landed.tree.pop(), t => t.landed.truncated = true,
    t => t.landed.tree.push({ ...t.landed.tree[1], path: '.github/workflows/hidden.yml' }),
    t => t.landed.tree.push(t.landed.tree[1]), t => t.file.status = 'modified',
  ];
  for (const change of invalid) {
    const x = sequence(), t = x.task(); change(t,x);
    assert.ok((await x.run()).failures.some(f => f.rule === 'INTEGRATION-REPAIR'), String(change));
  }
});

test('approved-main sync preserves a later task and resets repair authority at the most recently tested head', async () => {
  const x = sequence(), task = x.task();
  const sync = x.sync(300);
  x.cycle(task.detail.sha, 901);
  const after = x.cycle(sync.detail.sha, 902);
  x.repair(301, task.file.filename);
  const pass = await x.run();
  assert.deepEqual(pass.failures, []);
  assert.deepEqual(pass.syncs, [sync.detail.sha]);
  after.status.state = 'pending';
  assert.match((await x.run()).failures[0].msg, /No completed CI cycle/);
  after.status.state = 'failure';
  sync.landed.tree[1].mode = '100755';
  assert.match((await x.run()).failures[0].msg, /approved-main sync/);
});

test('a task may follow a pure main sync without using or inheriting its CI result', async () => {
  const x = sequence(), sync = x.sync(302);
  x.cycle(sync.detail.sha, 904);
  x.task();
  const pass = await x.run();
  assert.deepEqual(pass.failures, []);
  assert.deepEqual(pass.syncs, [sync.detail.sha]);
  assert.deepEqual(pass.repairs, []);
  x.repair(303);
  assert.match((await x.run()).failures[0].msg, /No completed CI cycle/);
});

test('verified changes, renames and removals must preserve exact task blobs and modes', async () => {
  for (const op of ['modified', 'renamed', 'removed']) {
    const x = sequence(), t = x.task(), existing = x.initial.path;
    x.board.B53.scope.push(existing);
    t.file.status = op;
    if (op === 'renamed') {
      t.file.previous_filename = existing;
      t.landed.tree.shift();
    } else {
      t.file.filename = existing;
      if (op === 'modified') {
        t.source.tree[0].path = existing;
        t.landed.tree.shift();
        t.landed.tree[0].path = existing;
      } else {
        t.file.sha = x.initial.sha;
        t.source.tree = [];
        t.landed.tree = [];
      }
    }
    assert.deepEqual((await x.run()).failures, [], op);
    t.file.sha = 'e'.repeat(40);
    assert.ok((await x.run()).failures.length, op);
  }
});

test('a later PR must have an independent recorded head, distinct from every squash, repair and task head', async () => {
  for (const kind of ['squash','repair','original','repeat']) {
    const x = sequence(), t = x.task();
    const other = kind === 'repeat' ? x.task(131, 'B54') : t;
    const head = { squash: x.commits[2].sha, repair: x.detail.sha, original: x.closed[0].head.sha,
      repeat: t.row.head.sha }[kind];
    other.row.head.sha = other.actual.head.sha = head;
    assert.ok((await x.run()).failures.some(f => f.rule === 'INTEGRATION-PR'), kind);
  }
});

test('the optional CI approval spelling accepts only distinct order-signed agents', async () => {
  const x = sequence(), t = x.task();
  const initial = t.detail.commit.message;
  const approved = 'codex-R-B53-1 (order R-B53-1), claude-R-B53-2 (order R-B53-2)';
  const replace = value => { t.detail.commit.message = initial.replace(/^Approved by: .*$/m, 'Approved by: ' + value); };
  replace(approved);
  assert.deepEqual((await x.run()).failures, []);
  for (const line of [approved + ', ' + approved, 'editor (order R-B53-1)', 'codex-R-B53-2 (order R-B53-1)', '']) {
    replace(line);
    assert.ok((await x.run()).failures.length, line);
  }
});

test('a later task cannot conceal an unreported protected path in its next repair', async () => {
  const x = sequence(), task = x.task();
  x.cycle(task.detail.sha, 981);
  const repair = x.repair(510);
  const tree = x.endpoints.get('/git/trees/' + repair.commit.tree.sha + '?recursive=1');
  tree.tree.push({ path: 'scripts/ci/affected.mjs', type: 'blob', mode: '100644', sha: 'c'.repeat(40) });
  assert.match((await x.run()).failures[0].msg, /complete tree delta/);
});

test('a squash identical to the reviewed task tree may preserve a reviewed executable mode change', async () => {
  const x = sequence(), t = x.task();
  x.board.B53.scope.push(x.initial.path);
  t.file.filename = x.initial.path;
  t.file.status = 'modified';
  t.landed.tree = [{ ...x.initial, sha: t.file.sha, mode: '100755' }];
  t.original.tree.sha = t.landed.sha;
  assert.deepEqual((await x.run()).failures, []);
});
