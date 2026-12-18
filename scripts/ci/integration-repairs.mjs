// SPDX-License-Identifier: MPL-2.0
// Protected gate support for #120. PR text cannot authorize a repair or a main sync.
import { CONFIG, dependencyChanges, matchesAny, repoPath } from './lib.mjs';

const SHA = /^[0-9a-f]{40}$/;
const REPOSITORY = 'Mymayankyadav/lemma-browser';
const REPOSITORY_ID = 1479538172;
const WORKFLOW_ID = 440950951;
const AGENT = 'Agent: chat-912454#wnmf';

function signed(detail) {
  const message = String(detail?.commit?.message || '').trimEnd();
  return message.split(/\r?\n/).at(-1) === AGENT && message.match(/^Agent:/gim)?.length === 1 &&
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
  const match = /^https:\/\/github\.com\/Mymayankyadav\/lemma-browser\/actions\/runs\/(\d+)$/.exec(latest.target_url || '');
  if (!match) return false;
  const run = await read('GET', repoPath(`/actions/runs/${match[1]}`));
  return String(run?.id) === match[1] && run.repository?.id === REPOSITORY_ID &&
    run.repository?.full_name === REPOSITORY && run.workflow_id === WORKFLOW_ID &&
    run.path === '.github/workflows/full-e2e.yml' && run.event === 'workflow_dispatch' &&
    run.head_branch === 'main' && run.status === 'completed' &&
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

/** Validate every commit after the previously sealed repair. The initial anchor
 * and original task squashes are independently checked by integrationGate. */
export async function checkRepairSequence({ commits, board, componentIds, anchor, anchorTree, read }) {
  const repairs = [], syncs = [], cache = new Map();
  let previous = anchor, previousTree = anchorTree, cycleHeads = [anchor];
  for (const { sha } of commits) {
    const detail = await read('GET', repoPath(`/commits/${sha}`));
    if (!SHA.test(sha || '') || detail?.sha !== sha || !SHA.test(detail.commit?.tree?.sha || '') ||
        !signed(detail) || ![1, 2].includes(detail.parents?.length) || detail.parents[0]?.sha !== previous) {
      return { issue: `Invalid repair identity, ordered parents, tree or Agent trailer at ${sha}.` };
    }
    if (detail.parents.length === 2) {
      try {
        if (!await mainSync(detail, previous, previousTree, read, cache)) return { issue: `Invalid approved-main sync at ${sha}.` };
      } catch (e) { return { issue: `Incomplete approved-main sync at ${sha}: ${e.message}` }; }
      syncs.push(sha);
      cycleHeads.push(sha);
    } else {
      if (!repairScope(detail.files, board, componentIds)) return { issue: `Repair files are incomplete, protected, dependencies or outside explicit component Scope at ${sha}.` };
      if (!await completedCycle(cycleHeads, read)) return { issue: `No completed CI cycle on preceding repair or main-sync heads ${cycleHeads.join(', ')}.` };
      repairs.push(sha);
      cycleHeads = [sha];
    }
    previous = sha;
    previousTree = detail.commit.tree.sha;
  }
  return { repairs, syncs };
}
