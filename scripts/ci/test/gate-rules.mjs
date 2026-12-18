// SPDX-License-Identifier: MPL-2.0
// Run: node --test scripts/ci/test/gate-rules.mjs scripts/ci/test/merge-rules.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { evaluateGate, integrationGate, isIntegrationPR } from '../gate.mjs';
import { CONFIG, matches, parseLine1, validAgentName, boardTaskFor, scopeFindings, dependencyChanges, loadBoard, BOARD_URL } from '../lib.mjs';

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
  return { pr, board, closed, commits, files, comments, detail, reads,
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
