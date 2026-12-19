// SPDX-License-Identifier: MPL-2.0
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { checkRepairSequence } from '../integration-repairs.mjs';
import { repoPath } from '../lib.mjs';

const sha = n => n.toString(16).padStart(40, '0');
const anchor = sha(1), anchorTree = sha(11), agent = 'Agent: chat-912454#wnmf';
const file = (filename = 'sample/App.kt') => ({ filename, status: 'modified', sha: sha(50), patch: '@@\n+fixed' });
const commit = (id, parent) => ({ sha: id, parents: [{ sha: parent }],
  commit: { tree: { sha: sha(Number.parseInt(id, 16) + 10) }, message: `Fix persistence race\n\n${agent}` }, files: [file()] });
function fixture() {
  const details = new Map(), statuses = new Map(), runs = new Map(), other = new Map(), calls = [];
  const board = {
    B48: { repo: 'lemma-browser', scope_open: false, scope: ['agent/**', 'testing/**'] },
    B51: { repo: 'lemma-browser', scope_open: false, scope: ['sample/**'] },
    OPEN: { repo: 'lemma-browser', scope_open: true, scope: ['**'] },
    FOREIGN: { repo: 'lemma-android', scope_open: false, scope: ['**'] },
  };
  const commits = [];
  const treePath = id => `/git/trees/${id}?recursive=1`;
  other.set(treePath(anchorTree), { sha: anchorTree, tree: [entry('sample/App.kt', 49)], truncated: false });
  const add = (n, parent = commits.at(-1)?.sha || anchor) => {
    const c = commit(sha(n), parent);
    const before = details.get(parent)?.commit.tree.sha || anchorTree;
    const rows = other.get(treePath(before)).tree.map(e => e.path === 'sample/App.kt' ? entry(e.path, n + 100) : { ...e });
    c.files[0].sha = sha(n + 100);
    other.set(treePath(c.commit.tree.sha), { sha: c.commit.tree.sha, tree: rows, truncated: false });
    details.set(c.sha, c); commits.push({ sha: c.sha }); return c;
  };
  const cycle = (head = anchor, context = 'e2e-focused', state = 'failure') => {
    const id = 501 + statuses.size;
    const status = { id, context, state, description: 'run 2 of 3 failed: instrumentation failure, 1 failed (attempt 1)',
      target_url: `https://github.com/Mymayankyadav/lemma-browser/actions/runs/${id}` };
    statuses.set(head, { sha: head, statuses: [status] });
    const run = { id, repository: { id: 1479538172, full_name: 'Mymayankyadav/lemma-browser' }, workflow_id: 440950951,
      path: '.github/workflows/full-e2e.yml', event: 'workflow_dispatch',
      head_branch: context === 'full-e2e' ? 'integration/lemma-browser' : 'main',
      status: 'completed', conclusion: state };
    runs.set(String(id), run); return { status, run };
  };
  const read = async (method, url) => {
    assert.equal(method, 'GET'); assert.ok(url.startsWith(repoPath('') + '/'));
    const path = url.slice(repoPath('').length); calls.push(path);
    const statusHead = /\/commits\/([a-f0-9]{40})\/status$/.exec(path)?.[1];
    if (statusHead) return statuses.get(statusHead) || { sha: statusHead, statuses: [] };
    const id = /\/actions\/runs\/(\d+)$/.exec(path)?.[1];
    if (id) return runs.get(id);
    const commitSha = /^\/commits\/([a-f0-9]{40})$/.exec(path)?.[1];
    if (commitSha) return details.get(commitSha);
    assert.ok(other.has(path), path); return other.get(path);
  };
  const run = () => checkRepairSequence({ commits, board, componentIds: ['B48', 'B51'], anchor, anchorTree, read });
  return { details, statuses, runs, other, calls, board, commits, add, cycle, run,
    tree: id => other.get(treePath(id)) };
}

test('one arbitrary scoped repair follows a completed failed focused chain', async () => {
  const x = fixture(); const c = x.add(2); x.cycle();
  assert.deepEqual(await x.run(), { repairs: [c.sha], syncs: [] });
});

test('each repair needs its own completed parent cycle; two commits cannot consume one failure', async () => {
  const x = fixture(); const first = x.add(2); const second = x.add(3); x.cycle();
  assert.match((await x.run()).issue, /No completed CI cycle/);
  x.cycle(first.sha);
  assert.deepEqual(await x.run(), { repairs: [first.sha, second.sha], syncs: [] });
});

test('completed full failures and successful full runs permit a repair or review rework', async () => {
  for (const state of ['failure', 'success']) {
    const x = fixture(); x.add(2); x.cycle(anchor, 'full-e2e', state);
    assert.equal((await x.run()).issue, undefined, state);
  }
});

test('missing, pending, partial, mismatched, cancelled and unrelated cycles fail closed', async () => {
  const invalid = [
    (x, s, r) => x.statuses.delete(anchor),
    (x, s, r) => x.statuses.get(anchor).sha = sha(999),
    (x, s, r) => s.state = 'pending', (x, s, r) => s.state = 'error',
    (x, s, r) => s.state = 'success', (x, s, r) => s.description = '2 of 3 passed',
    (x, s, r) => s.context = 'e2e-check', (x, s, r) => s.description = 'run 4 of 3 failed:',
    (x, s, r) => s.target_url += '?forged=1',
    (x, s, r) => s.target_url = s.target_url.replace('lemma-browser', 'lemma-android'),
    (x, s, r) => r.id++, (x, s, r) => r.repository.id++,
    (x, s, r) => r.repository.full_name = 'someone/lemma-browser',
    (x, s, r) => r.workflow_id++, (x, s, r) => r.path = '.github/workflows/gate.yml',
    (x, s, r) => r.event = 'pull_request', (x, s, r) => r.head_branch = 'task/forged',
    (x, s, r) => r.status = 'in_progress', (x, s, r) => r.conclusion = 'cancelled',
    (x, s, r) => r.conclusion = 'success',
    (x, s, r) => x.statuses.get(anchor).statuses.push({ ...s, id: s.id + 1, context: 'full-e2e', state: 'pending' }),
  ];
  for (const change of invalid) {
    const x = fixture(); x.add(2); const { status, run } = x.cycle(); change(x, status, run);
    assert.match((await x.run()).issue, /No completed CI cycle/, String(change));
  }
});

test('a full run counts only from the integration branch and a focused run only from main', async () => {
  const full = fixture(); full.add(2); full.cycle(anchor, 'full-e2e', 'failure').run.head_branch = 'main';
  assert.match((await full.run()).issue, /No completed CI cycle/);
  const focused = fixture(); focused.add(2); focused.cycle().run.head_branch = 'integration/lemma-browser';
  assert.match((await focused.run()).issue, /No completed CI cycle/);
  const ok = fixture(); const c = ok.add(2); ok.cycle(anchor, 'full-e2e', 'failure');
  assert.deepEqual(await ok.run(), { repairs: [c.sha], syncs: [] });
});

test('a full success does not count when its run failed', async () => {
  const x = fixture(); x.add(2); x.cycle(anchor, 'full-e2e', 'success').run.conclusion = 'failure';
  assert.match((await x.run()).issue, /No completed CI cycle/);
});

test('repair identity, direct parent, tree and the unique final Agent are mandatory', async () => {
  const invalid = [
    c => c.sha = sha(999), c => c.commit.tree.sha = 'bad', c => c.parents = [],
    c => c.parents[0].sha = sha(999), c => c.parents.push({ sha: sha(4) }, { sha: sha(5) }),
    c => c.commit.message = 'Unsigned', c => c.commit.message += '\nextra text',
    c => c.commit.message = 'Agent: chat-2#abcd', c => c.commit.message += '\n' + agent,
    c => c.commit.message = 'Co-Authored-By: GPT Model <fixture@invalid>\n\n' + agent,
  ];
  for (const change of invalid) {
    const x = fixture(); const c = x.add(2); x.cycle(); change(c);
    assert.match((await x.run()).issue, /identity, ordered parents, tree or Agent/, String(change));
  }
});

test('wave 1 may sign a repair with its own name; other chats may not', async () => {
  const ok = fixture(); const c = ok.add(2); ok.cycle(); c.commit.message = 'Fix fixture\n\nAgent: chat-731283#c3dy';
  assert.deepEqual(await ok.run(), { repairs: [c.sha], syncs: [] });
  for (const name of ['chat-731283#c3dz', 'chat-2#abcd', 'claude-control']) {
    const x = fixture(); const d = x.add(2); x.cycle(); d.commit.message = `Fix fixture\n\nAgent: ${name}`;
    assert.match((await x.run()).issue, /identity, ordered parents, tree or Agent/, name);
  }
});

test('explicit component Scope only; no protected paths, dependencies, renames, empty or truncated file list', async () => {
  const invalid = [
    x => x.details.get(sha(2)).files = [],
    x => x.details.get(sha(2)).files = Array.from({ length: 300 }, (_, n) => file(`sample/${n}.kt`)),
    x => x.details.get(sha(2)).files.push(file()),
    x => x.details.get(sha(2)).files[0].sha = 'bad',
    x => x.details.get(sha(2)).files[0].filename = 'outside.kt',
    x => x.details.get(sha(2)).files[0].filename = 'scripts/ci/gate.mjs',
    x => { x.board.B51.scope.push('gradle/**'); x.details.get(sha(2)).files[0].filename = 'gradle/libs.versions.toml'; },
    x => x.details.get(sha(2)).files[0].previous_filename = 'ci/gate.json',
    x => x.details.get(sha(2)).files[0].status = 'renamed',
    x => x.board.B51.scope_open = true,
    x => x.board.B51.repo = 'lemma-android',
  ];
  for (const change of invalid) {
    const x = fixture(); x.add(2); x.cycle(); change(x);
    assert.match((await x.run()).issue, /Repair files/, String(change));
  }
});

const entry = (path, id, mode = '100644') => ({ path, sha: sha(id), mode, type: 'blob' });
function withSync() {
  const x = fixture(), sync = x.add(2), main = sha(90), baseTree = sha(91), mainTree = sha(92);
  sync.parents.push({ sha: main });
  x.other.set('/git/ref/heads/main', { ref: 'refs/heads/main', object: { sha: main } });
  x.other.set(`/compare/${anchor}...${main}`, { base_commit: { sha: anchor },
    merge_base_commit: { sha: sha(80), commit: { tree: { sha: baseTree } } } });
  x.other.set(`/git/commits/${main}`, { sha: main, tree: { sha: mainTree } });
  const app = entry('sample/App.kt', 51), oldApp = entry('sample/App.kt', 50), oldRule = entry('scripts/ci/gate.mjs', 60), newRule = entry('scripts/ci/gate.mjs', 61);
  const trees = new Map([
    [anchorTree, [app, oldRule]], [baseTree, [oldApp, oldRule]], [mainTree, [oldApp, newRule]],
    [sync.commit.tree.sha, [{ ...app }, { ...newRule }]],
  ]);
  for (const [id, entries] of trees) x.other.set(`/git/trees/${id}?recursive=1`, { sha: id, truncated: false, tree: entries });
  return { ...x, sync, main, baseTree, mainTree, trees };
}

test('pure approved-main CI sync preserves app bytes and does not spend another repair allowance', async () => {
  const x = withSync(); const repair = x.add(3); x.cycle();
  assert.deepEqual(await x.run(), { repairs: [repair.sha], syncs: [x.sync.sha] });
  assert.ok(x.calls.some(p => p === `/commits/${x.sync.sha}/status`));
});

test('a tested sync supersedes older failure evidence, including a still-running sync', async () => {
  const x = withSync(); x.add(3); x.cycle();
  const { status } = x.cycle(x.sync.sha);
  status.state = 'pending';
  assert.match((await x.run()).issue, /No completed CI cycle/);
  status.state = 'success'; status.description = '3 of 3 passed (attempt 1)';
  assert.match((await x.run()).issue, /No completed CI cycle/);
  status.state = 'failure'; status.description = 'run 1 of 3 failed: instrumentation failure, 1 failed (attempt 1)';
  assert.equal((await x.run()).issue, undefined);
});

test('a repair followed by a tested main sync can consume that sync cycle once', async () => {
  const x = withSync(), first = commit(sha(4), anchor);
  first.commit.tree.sha = sha(14);
  first.files[0].sha = sha(52);
  x.details.set(first.sha, first); x.commits.unshift({ sha: first.sha });
  x.sync.parents[0].sha = first.sha;
  x.other.set(`/compare/${first.sha}...${x.main}`, { base_commit: { sha: first.sha },
    merge_base_commit: { sha: sha(80), commit: { tree: { sha: x.baseTree } } } });
  x.other.set(`/git/trees/${first.commit.tree.sha}?recursive=1`, { sha: first.commit.tree.sha,
    truncated: false, tree: [entry('sample/App.kt', 52), entry('scripts/ci/gate.mjs', 60)] });
  x.trees.get(x.sync.commit.tree.sha)[0] = entry('sample/App.kt', 52);
  const second = x.add(5); x.cycle(); x.cycle(x.sync.sha);
  assert.deepEqual(await x.run(), { repairs: [first.sha, second.sha], syncs: [x.sync.sha] });
  x.add(6);
  assert.match((await x.run()).issue, /No completed CI cycle/);
});

test('a previously approved main ancestor may be synchronized without trusting PR text', async () => {
  const x = withSync(); const live = sha(93);
  x.other.get('/git/ref/heads/main').object.sha = live;
  x.other.set(`/compare/${x.main}...${live}`, { base_commit: { sha: x.main }, merge_base_commit: { sha: x.main }, behind_by: 0, status: 'ahead' });
  assert.deepEqual(await x.run(), { repairs: [], syncs: [x.sync.sha] });
  x.other.get(`/compare/${x.main}...${live}`).behind_by = 1;
  assert.match((await x.run()).issue, /Invalid approved-main sync/);
});

test('sync rejects hidden app changes, missing files, modes, conflicts, unrelated main and incomplete trees', async () => {
  const invalid = [
    x => x.trees.get(x.sync.commit.tree.sha)[0].sha = sha(999),
    x => x.trees.get(x.sync.commit.tree.sha).pop(),
    x => x.trees.get(x.sync.commit.tree.sha).push(entry('sample/Hidden.kt', 99)),
    x => x.trees.get(x.sync.commit.tree.sha)[1] = entry('scripts/ci/gate.mjs', 61, '100755'),
    x => x.trees.get(anchorTree)[1] = entry('scripts/ci/gate.mjs', 99),
    x => x.trees.get(x.mainTree)[0] = entry('sample/App.kt', 99),
    x => x.other.get('/git/ref/heads/main').ref = 'refs/heads/other',
    x => x.other.get(`/git/commits/${x.main}`).sha = sha(999),
    x => x.other.get(`/compare/${anchor}...${x.main}`).base_commit.sha = sha(999),
    x => x.other.get(`/git/trees/${x.mainTree}?recursive=1`).truncated = true,
    x => x.other.get(`/git/trees/${x.mainTree}?recursive=1`).sha = sha(999),
    x => x.trees.get(x.mainTree).push(entry('../escape', 99)),
  ];
  for (const change of invalid) {
    const x = withSync(); change(x);
    assert.match((await x.run()).issue, /(Invalid|Incomplete) approved-main sync/, String(change));
  }
});

test('sync includes approved deletions and additions exactly and refuses a redundant merge', async () => {
  const x = withSync();
  x.trees.get(x.mainTree).splice(1, 1, entry('scripts/ci/new.mjs', 70));
  x.trees.get(x.sync.commit.tree.sha).splice(1, 1, entry('scripts/ci/new.mjs', 70));
  assert.equal((await x.run()).issue, undefined);
  const y = withSync(); y.trees.get(y.mainTree)[1] = entry('scripts/ci/gate.mjs', 60);
  y.trees.get(y.sync.commit.tree.sha)[1] = entry('scripts/ci/gate.mjs', 60);
  assert.match((await y.run()).issue, /Invalid approved-main sync/);
});

test('direct repair files must account for the complete path, blob and mode delta', async () => {
  const invalid = [
    (before, after) => after.tree.push(entry('scripts/ci/hidden.mjs', 70)),
    (before, after) => after.tree.push(entry('sample/Second.kt', 70)),
    (before, after) => before.tree.push(entry('sample/Deleted.kt', 70)),
    (before, after) => { before.tree.push(entry('sample/Old.kt', 70)); after.tree.push(entry('sample/New.kt', 70)); },
    (before, after) => after.tree[0].sha = sha(107),
    (before, after) => after.tree[0].mode = '100755',
    (before, after) => after.tree[0].mode = '120000',
    (before, after) => after.truncated = true,
    (before, after) => { before.tree.push(entry('agent/Mode.kt', 90)); after.tree.push(entry('agent/Mode.kt', 90, '100755')); },
    (before, after) => before.tree[0].sha = after.tree[0].sha,
    (before, after) => before.tree = [],
    (before, after) => after.tree = [],
    (before, after) => after.tree.push(after.tree[0]),
  ];
  for (const mutate of invalid) {
    const x = fixture(), repair = x.add(2); x.cycle();
    mutate(x.tree(anchorTree), x.tree(repair.commit.tree.sha));
    assert.match((await x.run()).issue, /tree/, String(mutate));
  }
});

test('an explicitly declared scoped repair addition or deletion still verifies', async () => {
  const x = fixture(), add = x.add(2), remove = x.add(3);
  x.cycle(); x.cycle(add.sha);
  add.files[0].status = 'added';
  x.tree(anchorTree).tree = [];
  remove.files[0] = { ...add.files[0], status: 'removed' };
  x.tree(remove.commit.tree.sha).tree = [];
  assert.deepEqual(await x.run(), { repairs: [add.sha, remove.sha], syncs: [] });
});
