// SPDX-License-Identifier: MPL-2.0
// Protected gate support for #120. PR text cannot authorize a repair or a main sync.
import { mergeMessage } from './approve.mjs';
import { CONFIG, dependencyChanges, matchesAny, orderSigned, repoPath, validAgentName } from './lib.mjs';

const SHA = /^[0-9a-f]{40}$/;
const REPOSITORY = 'Mymayankyadav/lemma-browser';
const REPOSITORY_ID = 1479538172;
const WORKFLOW_ID = 440950951;
// approve.mjs and focused.mjs dispatch focused runs on main and full runs on the PR's own head branch.
const FULL_BRANCH = 'integration/lemma-browser';
// Builders who may sign an integration repair: dot-control and wave 1 (Control, 19 Dec 2026).
// Each signs with its own name; nobody signs for another agent.
const AGENTS = new Set(['Agent: chat-912454#wnmf', 'Agent: chat-731283#c3dy']);

function signed(detail) {
  const message = String(detail?.commit?.message || '').trimEnd();
  return AGENTS.has(message.split(/\r?\n/).at(-1)) && message.match(/^Agent:/gim)?.length === 1 &&
    !/^Co-Authored-By:.*\b(?:GPT|ChatGPT|Claude|Gemini|Astra|Terra|Luna)\b/im.test(message);
}

function repairScope(files, board, componentIds) {
  const scopes = componentIds.flatMap(id => {
    const task = board[id];
    return task?.repo === CONFIG.repo && task.scope_open === false && Array.isArray(task.scope) ? task.scope : [];
  });
  if (!Array.isArray(files) || !files.length || files.length >= 300 ||
      new Set(files.map(f => f.filename)).size !== files.length || dependencyChanges(files).length) return false;
  return files.every(f => typeof f.filename === 'string' && SHA.test(f.sha || '') &&
    ['added', 'modified', 'removed'].includes(f.status) && !f.previous_filename &&
    !matchesAny(f.filename, CONFIG.protected) && matchesAny(f.filename, scopes));
}

// A failed focused chain is a completed cycle: it will never reach its full run.
// A completed full run also permits review rework. Three focused passes alone do not.
async function completedCycle(heads, read) {
  let latest;
  // A pure main sync may share a delivery with a repair, or may itself be the
  // tested head. Once a newer sync has any CI status, an older result cannot
  // authorize another repair while that newer cycle is still running.
  for (const head of [...heads].reverse()) {
    const data = await read('GET', repoPath(`/commits/${head}/status`));
    if (data?.sha !== head || !Array.isArray(data.statuses)) return false;
    const relevant = data.statuses.filter(s => ['e2e-focused', 'full-e2e'].includes(s.context));
    if (!relevant.length) continue;
    latest = relevant.sort((a, b) => Number(b.id) - Number(a.id))[0];
    break;
  }
  if (!latest || !['failure', 'success'].includes(latest.state)) return false;
  if (latest.context === 'e2e-focused' && (latest.state !== 'failure' ||
      !/^run [1-3] of 3 failed:/.test(latest.description || ''))) return false;
  return completedRun(latest, read);
}

async function completedRun(latest, read) {
  const match = /^https:\/\/github\.com\/Mymayankyadav\/lemma-browser\/actions\/runs\/(\d+)$/.exec(latest.target_url || '');
  if (!match) return false;
  const run = await read('GET', repoPath(`/actions/runs/${match[1]}`));
  return String(run?.id) === match[1] && run.repository?.id === REPOSITORY_ID &&
    run.repository?.full_name === REPOSITORY && run.workflow_id === WORKFLOW_ID &&
    run.path === '.github/workflows/full-e2e.yml' && run.event === 'workflow_dispatch' &&
    run.head_branch === (latest.context === 'full-e2e' ? FULL_BRANCH : 'main') && run.status === 'completed' &&
    (latest.state === 'success' ? run.conclusion === 'success' : ['failure', 'timed_out'].includes(run.conclusion));
}

const entryKey = e => e ? `${e.mode} ${e.type} ${e.sha}` : '';
async function treeEntries(sha, read, cache) {
  if (!SHA.test(sha || '')) throw new Error('Missing tree identity.');
  if (!cache.has(sha)) {
    const tree = await read('GET', repoPath(`/git/trees/${sha}?recursive=1`));
    if (tree?.sha !== sha || tree.truncated || !Array.isArray(tree.tree)) throw new Error('Incomplete tree.');
    const files = new Map();
    for (const e of tree.tree) {
      if (e.type === 'tree') continue;
      if (!['blob', 'commit'].includes(e.type) || !SHA.test(e.sha || '') || typeof e.path !== 'string' ||
          !e.path || e.path.startsWith('/') || e.path.split('/').some(p => !p || p === '.' || p === '..') ||
          files.has(e.path) || !/^(100644|100755|120000|160000)$/.test(e.mode || '')) throw new Error('Invalid tree entry.');
      files.set(e.path, e);
    }
    cache.set(sha, files);
  }
  return cache.get(sha);
}

// Only an exact, conflict-free inheritance of protected files already on main is a
// sync. A merge cannot hide an application repair, drop a file, or edit an inherited rule.
async function mainSync(detail, previous, previousTree, read, cache) {
  const main = detail.parents[1]?.sha;
  if (!SHA.test(main || '') || main === previous) return false;
  const ref = await read('GET', repoPath('/git/ref/heads/main'));
  if (ref?.ref !== 'refs/heads/main' || !SHA.test(ref.object?.sha || '')) return false;
  if (ref.object.sha !== main) {
    const ancestry = await read('GET', repoPath(`/compare/${main}...${ref.object.sha}`));
    if (ancestry?.base_commit?.sha !== main || ancestry.merge_base_commit?.sha !== main ||
        ancestry.behind_by !== 0 || !['ahead', 'identical'].includes(ancestry.status)) return false;
  }
  const comparison = await read('GET', repoPath(`/compare/${previous}...${main}`));
  if (comparison?.base_commit?.sha !== previous || !SHA.test(comparison.merge_base_commit?.commit?.tree?.sha || '')) return false;
  const mainCommit = await read('GET', repoPath(`/git/commits/${main}`));
  if (mainCommit?.sha !== main) return false;
  const before = await treeEntries(previousTree, read, cache);
  const base = await treeEntries(comparison.merge_base_commit.commit.tree.sha, read, cache);
  const incoming = await treeEntries(mainCommit.tree?.sha, read, cache);
  const actual = await treeEntries(detail.commit.tree.sha, read, cache);
  const expected = new Map(before);
  let changed = 0;
  for (const path of new Set([...base.keys(), ...incoming.keys()])) {
    if (entryKey(base.get(path)) === entryKey(incoming.get(path))) continue;
    if (!matchesAny(path, CONFIG.protected) ||
        entryKey(before.get(path)) !== entryKey(base.get(path)) && entryKey(before.get(path)) !== entryKey(incoming.get(path))) return false;
    if (entryKey(before.get(path)) !== entryKey(incoming.get(path))) changed++;
    if (incoming.has(path)) expected.set(path, incoming.get(path));
    else expected.delete(path);
  }
  return changed > 0 && expected.size === actual.size &&
    [...expected].every(([path, e]) => entryKey(e) === entryKey(actual.get(path)));
}

// Recreate the approve.mjs message, including any optional order-signed approvals.
function botMessage(message, id, pr) {
  const body = String(message || '').replace(/\r\n/g, '\n').trimEnd();
  const approved = body.split('\n')[4]?.match(/^Approved by: (.+)$/)?.[1];
  const approvals = [];
  if (approved && approved !== 'no review (integration branch: gate and three focused runs passed)') {
    for (const row of approved.split(', ')) {
      const m = /^(\S+) \(order ([A-Za-z0-9][A-Za-z0-9.-]*)\)$/.exec(row);
      if (!m || !validAgentName(m[1]) || !orderSigned(m[1], m[2]) || approvals.some(a => a.order === m[2])) return false;
      approvals.push({ agent: m[1], order: m[2] });
    }
  }
  return body === `${pr.title} (#${pr.number})\n\n${mergeMessage({ task: id, approvals }, pr.body)}`;
}

// Check the actual head's focused run, independently of any integration cycle.
async function taskSquash({ id, pr, files }, detail, previousTree, read, cache) {
  if (detail.parents.length !== 1 || !botMessage(detail.commit.message, id, pr) ||
      detail.commit.tree.sha === previousTree || detail.commit.verification?.verified !== true ||
      detail.commit.committer?.name !== 'GitHub') return false;
  const status = await read('GET', repoPath(`/commits/${pr.head.sha}/status`));
  if (status?.sha !== pr.head.sha || !Array.isArray(status.statuses)) return false;
  const chain = status.statuses.filter(s => s.context === 'e2e-focused');
  const focused = chain[0];
  if (chain.length !== 1 || !(Date.parse(focused.created_at) <= Date.parse(pr.merged_at)) ||
      focused.state !== 'success' || !/^3 of 3 passed \(attempt [12]\)$/.test(focused.description || '') ||
      !await completedRun(focused, read)) return false;

  const head = await read('GET', repoPath('/git/commits/' + pr.head.sha));
  if (head?.sha !== pr.head.sha) return false;
  const before = await treeEntries(previousTree, read, cache);
  const source = await treeEntries(head.tree?.sha, read, cache);
  const landed = await treeEntries(detail.commit.tree.sha, read, cache);
  return exactDelta(files, before, landed, source);
}

function exactDelta(files, before, landed, reviewed = null) {
  const source = reviewed ?? landed;
  // Overlay the complete PR delta on the previous integration tree. An older
  // task base need not include other tasks that landed while this PR was open.
  const expected = new Map(before);
  const regular = e => e?.type === 'blob' && ['100644', '100755'].includes(e.mode);
  for (const f of files) {
    const name = f.filename, old = f.previous_filename || name;
    const a = before.get(old), b = source.get(name);
    if (!['added', 'modified', 'removed', 'renamed'].includes(f.status) ||
        (f.status === 'renamed') !== !!f.previous_filename ||
        (f.status === 'added' ? !!a : !regular(a)) ||
        (f.status === 'removed' ? !!b : !regular(b)) ||
        f.sha !== (b || a).sha || entryKey(before.get(name)) === entryKey(b)) return false;
    // A direct repair has no reviewed PR tree to vouch for an executable bit change.
    if (!reviewed && a && b && a.mode !== b.mode) return false;
    if (f.previous_filename) {
      if (source.has(old) || before.has(name) || !expected.delete(old)) return false;
    }
    if (b) expected.set(name, b);
    else expected.delete(name);
  }
  return expected.size === landed.size &&
    [...expected].every(([path, e]) => entryKey(e) === entryKey(landed.get(path)));
}

/** Validate every commit after the previously sealed repair. The initial anchor
 * and original task squashes are independently checked by integrationGate. */
export async function checkRepairSequence({ commits, board, componentIds, anchor, anchorTree, read, taskSquashes = new Map() }) {
  const scopes = [...componentIds];
  const repairs = [], syncs = [], cache = new Map();
  let previous = anchor, previousTree = anchorTree, cycleHeads = [anchor];
  for (const { sha } of commits) {
    const task = taskSquashes.get(sha);
    const detail = await read('GET', repoPath(`/commits/${sha}`));
    if (!SHA.test(sha || '') || detail?.sha !== sha || !SHA.test(detail.commit?.tree?.sha || '') ||
        (!task && !signed(detail)) || ![1, 2].includes(detail.parents?.length) || detail.parents[0]?.sha !== previous) {
      return { issue: `Invalid repair identity, ordered parents, tree or Agent trailer at ${sha}.` };
    }
    if (task) {
      try {
        if (!await taskSquash(task, detail, previousTree, read, cache)) return { issue: `Invalid task squash at ${sha}.` };
      } catch (e) { return { issue: `Incomplete task squash at ${sha}: ${e.message}` }; }
      // The task's focused status is for its own branch. The integration squash
      // must complete its own cycle before another repair may use that Scope.
      scopes.push(task.id);
      cycleHeads = [sha];
    } else if (detail.parents.length === 2) {
      try {
        if (!await mainSync(detail, previous, previousTree, read, cache)) return { issue: `Invalid approved-main sync at ${sha}.` };
      } catch (e) { return { issue: `Incomplete approved-main sync at ${sha}: ${e.message}` }; }
      syncs.push(sha);
      cycleHeads.push(sha);
    } else {
      if (!repairScope(detail.files, board, scopes)) return { issue: `Repair files are incomplete, protected, dependencies or outside explicit component Scope at ${sha}.` };
      try {
        const before = await treeEntries(previousTree, read, cache);
        const after = await treeEntries(detail.commit.tree.sha, read, cache);
        if (!exactDelta(detail.files, before, after)) return { issue: `Repair files do not match the complete tree delta at ${sha}.` };
      } catch (e) { return { issue: `Incomplete repair tree at ${sha}: ${e.message}` }; }
      if (!await completedCycle(cycleHeads, read)) return { issue: `No completed CI cycle on preceding repair or main-sync heads ${cycleHeads.join(', ')}.` };
      repairs.push(sha);
      cycleHeads = [sha];
    }
    previous = sha;
    previousTree = detail.commit.tree.sha;
  }
  return { repairs, syncs };
}
