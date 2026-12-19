// SPDX-License-Identifier: MPL-2.0
// Required check `gate` (gate.yml, lemma-control gate/SPEC.md). Runs from the BASE branch on pull_request_target and
// reads the PR only through the API, so a PR can never change the code that judges it. On failure it writes one PR
// comment (edited in place) naming each failing rule and how to comply.
import { readFileSync } from 'node:fs';
import { parseFocused } from './focused.mjs';
import { checkRepairSequence } from './integration-repairs.mjs';
import {
  CONFIG, CONTROL_REPO, OWNER, api, paginate, repoPath, appendSummary, matchesAny, validAgentName, NAME_FORMATS,
  parseLine1, signalsFor, loadBoard, boardTaskFor, scopeFindings, dependencyChanges, renderFeedback, upsertFeedback,
} from './lib.mjs';

const fail = (rule, what, how) => ({ rule, msg: `[${rule}] ${what} To comply: ${how}` });

/**
 * Pure. ctx = { number, title, body, author (login), files: [{filename, status, patch, previous_filename}],
 *   board (tasks) | null, boardError, openPrs: [{number, title, body}] }. Returns { failures, warnings, task }.
 */
export function evaluateGate(ctx, cfg = CONFIG) {
  const failures = [];
  const warnings = [];
  const title = String(ctx.title || '').trim();
  const paths = (ctx.files || []).map((f) => f.filename);
  const touched = (ctx.files || []).flatMap((f) => [f.filename, f.previous_filename].filter(Boolean));

  // rules: PRs are Control's (rule 5): only the Owner's account opens them, and they skip the task rules
  if (/^rules:\s*\S/.test(title)) {
    if (ctx.author !== OWNER) failures.push(fail('RULES-AUTHOR', `A rules: PR must be opened by ${OWNER}; this one is by ${ctx.author}.`, 'retitle it with your task ID, or leave rules changes to Control.'));
    return { failures, warnings, task: null };
  }

  if (!ctx.board) {
    failures.push(fail('TASK-BOARD', `The task board could not be read (${ctx.boardError || 'no board'}).`, `nothing to change in the PR: push again or re-run gate later. If it persists, tell Control (${CONTROL_REPO}).`));
    return { failures, warnings, task: null };
  }
  const found = boardTaskFor(ctx.number, title, ctx.board, cfg.repo);
  const line1 = parseLine1(ctx.body);
  // rules 1-2: title `<ID> <title>`, line 1 `Task: <ID> · Agent: <name>`, a known open task of this repo
  if (!found) {
    const first = /^(\S+)/.exec(title)?.[1] ?? '';
    failures.push(fail('TASK-ID', `The title must start with a task ID of ${cfg.repo} on the board; "${first}" is not one.`,
      `title the PR "<ID> <spec title>" exactly as your prompt or order says (tasks: ${CONTROL_REPO} board/tasks.yaml).`));
    return { failures, warnings, task: null };
  }
  const task = ctx.board[found.id];
  if (task.done) failures.push(fail('TASK-DONE', `${found.id} is already done on the board.`, 'do not reopen finished work; tell Control if it is not really done.'));
  if (task.lane === 'control') failures.push(fail('TASK-CONTROL', `${found.id} is a Control-lane task.`, 'Control does it with the Owner as a rules: PR; take another prompt.'));
  if (found.via === 'title' && (!line1 || line1.legacy || line1.task !== found.id)) {
    failures.push(fail('BODY-LINE-1', `Line 1 of the PR body must be exactly "Task: ${found.id} · Agent: <your name>".`, `make the very first line "Task: ${found.id} · Agent: <your name>".`));
  }
  if (line1 && !validAgentName(line1.agent)) failures.push(fail('AGENT-NAME', `The Agent name "${line1.agent}" is not valid.`, `sign with ${NAME_FORMATS}.`));

  // rule 3: one open PR per task
  const dup = (ctx.openPrs || []).filter((p) => p.number !== ctx.number && boardTaskFor(p.number, p.title, ctx.board, cfg.repo)?.id === found.id);
  if (dup.length) failures.push(fail('ONE-PR-PER-TASK', `Task ${found.id} already has open PR(s): ${dup.map((p) => '#' + p.number).join(', ')}.`,
    'do not open a second PR for a task: close this one and continue the existing PR only if your prompt or order names it; otherwise take the next prompt.'));

  // rule 5: protected paths
  const hit = [...new Set(touched.filter((p) => matchesAny(p, cfg.protected)))];
  if (hit.length) failures.push(fail('PROTECTED-PATH', `This PR changes protected path(s): ${hit.join(', ')}.`,
    `remove those changes; only a rules: PR by ${OWNER} may change ${cfg.protected.join(', ')}. Put what you need in a "Notes for Control:" line in the PR body.`));

  // rule 4: Scope from the spec
  const sc = scopeFindings(task, found.id, paths);
  if (sc.outside.length && sc.hint) {
    warnings.push(`Outside ${found.id}'s Scope as parsed (its Scope line also says: ${task.scope_unreadable.join('; ')}): ${sc.outside.join(', ')}. Reviewer: check these belong to the task.`);
  } else if (sc.outside.length) {
    failures.push(fail('TASK-SCOPE', `This PR changes path(s) outside ${found.id}'s Scope (${(task.scope || []).join(', ') || 'none'}): ${sc.outside.join(', ')}.`,
      'remove those changes; if the task truly needs them, add one line "Notes for Control: <path> because <reason>" to the PR body and leave them out until Control widens the spec.'));
  }

  // rule 6: dependencies only when the spec names them under `Dependencies:`
  const deps = dependencyChanges(ctx.files, cfg);
  if (deps.length && !(task.dependencies || []).length) {
    failures.push(fail('DEPENDENCIES', `This PR changes dependencies in ${deps.join(', ')}, but ${found.id}'s spec lists none under "Dependencies:".`,
      'remove the dependency change; if the task needs it, write "Notes for Control: dependency <name> because <reason>" in the PR body.'));
  } else if (deps.length) {
    warnings.push(`Dependency change in ${deps.join(', ')}. The spec allows: ${task.dependencies.join(', ')}. Reviewer: check nothing else was added.`);
  }
  return { failures, warnings, task: found.id };
}

export function isIntegrationPR(pr) {
  return pr.base.ref === 'main' && pr.head.ref === 'integration/' + CONFIG.repo &&
    !!pr.base.repo?.id && pr.head.repo?.id === pr.base.repo.id;
}

// The historical repair remains sealed. Later repairs follow completed CI cycles;
// all six original components still pass their own Scope and signed Ready checks.
const REPAIR_120 = '98d832ac1b5df7f251c9735256b2ca9087248b00';
const COMPONENTS_120 = [
  [103, 'B49',   '81dbe64b40fb1df1d6e585fe78a338db4f10afe0'],
  [106, 'B51',   'd226b279f9447701a4e1fec1f2969b5886bddd90'],
  [94,  'B48',   '5bb1ab82badac3cd43175ba8a05ff14a48e66239'],
  [105, 'B50',   '2617835cd11d3c3c20e1ecd0fdb769d060a7dc02'],
  [102, 'B52',   '72cafab943cb17925e8277106f919859b799c971'],
  [123, 'B52-K', '973972a4a5fae0b38276baca2c90b8b14148b838'],
];
const FILES_120 = new Map([
  ['agent/DriveStep.kt', '49ba84dfa8242dfd0184ca2461fdfb983b2193a1'],
  ['agent/GeckoDriveBrowser.kt', '741b2123fd662c4301eec48ae53b8eaf8b4a9460'],
  ['testing/src/test/presentation/kotlin/org/lemma/browser/approvals/B40DrivePresentationCheck.kt', 'c7dbeef71ba5e5bc0b56082a9073ce2477a0e69f'],
]);

async function checkRepair120(pr, board, commits, landed, read) {
  if (!isIntegrationPR(pr) || pr.number !== 120 || pr.user?.login !== OWNER ||
      pr.title !== 'Integration: lemma-browser' || boardTaskFor(pr.number, pr.title, board) ||
      pr.head.repo.id !== 1479538172 || pr.head.repo.full_name !== 'Mymayankyadav/lemma-browser' ||
      commits.length < COMPONENTS_120.length + 1 || commits[COMPONENTS_120.length]?.sha !== REPAIR_120 ||
      landed.some(p => p.merge_commit_sha === REPAIR_120)) return 'Unexpected PR, repository or repair history.';

  for (const [i, [number, id, sha]] of COMPONENTS_120.entries()) {
    const matches = landed.filter(p => p.merge_commit_sha === sha);
    if (commits[i].sha !== sha || matches.length !== 1 || matches[0].number !== number ||
        /^rules:/.test(String(matches[0].title).trim()) ||
        boardTaskFor(number, matches[0].title, board)?.id !== id) return 'Expected the original six task squashes in order.';
  }
  // The PR file list includes every task. Check the sealed commit's own delta instead.
  const detail = await read('GET', repoPath('/commits/' + REPAIR_120));
  const message = detail?.commit?.message?.trimEnd() || '';
  if (detail?.sha !== REPAIR_120 || detail.commit?.tree?.sha !== 'be06507489f14ca1c7f6ee04862c34311c3dddaf' ||
      detail.parents?.length !== 1 || detail.parents[0].sha !== COMPONENTS_120.at(-1)[2] ||
      message.split(/\r?\n/).at(-1) !== 'Agent: chat-912454#wnmf' ||
      message.match(/^Agent:/gim)?.length !== 1) return 'Unexpected repair identity, parent, tree or Agent trailer.';

  const { files } = detail;
  const task = board.B48;
  if (!Array.isArray(files) || files.length !== FILES_120.size || new Set(files.map(f => f.filename)).size !== files.length ||
      task.scope_open !== false || !Array.isArray(task.scope) || dependencyChanges(files).length ||
      files.some(f => f.status !== 'modified' || f.previous_filename || !FILES_120.has(f.filename) ||
        FILES_120.get(f.filename) !== f.sha || matchesAny(f.filename, CONFIG.protected) ||
        !matchesAny(f.filename, task.scope))) return 'Expected exactly the three approved B48-scoped file revisions.';
  return null;
}

const SHA = /^[0-9a-f]{40}$/;
const sameRepo = repo => repo?.id === 1479538172 && repo.full_name === 'Mymayankyadav/lemma-browser';

// The closed list identifies candidates only. Re-read each PR and require the
// same landed squash, task head and full task identity on both responses.
async function laterTask(pr, row, board, sha, read) {
  const id = boardTaskFor(row.number, row.title, board)?.id;
  const task = board[id];
  const line = parseLine1(row.body);
  const focused = parseFocused(row.body);
  if (!id || boardTaskFor(null, row.title, board)?.id !== id || task.lane === 'control' ||
      (task.pr != null && Number(task.pr) !== row.number) ||
      Object.entries(board).some(([key, t]) => key !== id && t?.repo === CONFIG.repo && Number(t.pr) === row.number) ||
      !Number.isSafeInteger(row.number) || row.number <= 0 || row.number === pr.number ||
      !line || line.legacy || line.task !== id || !validAgentName(line.agent) || !focused?.tests ||
      /^rules:/.test(row.title.trim()) || !Array.isArray(task.scope) || !task.scope.length ||
      task.scope.some(s => typeof s !== 'string' || !s)) return null;
  const valid = p => p?.state === 'closed' && p.number === row.number &&
    p.user?.login === OWNER && p.user.id === 69465219 && p.title === row.title && p.body === row.body &&
    p.merged_at === row.merged_at && Number.isFinite(Date.parse(p.merged_at)) &&
    p.merge_commit_sha === sha && p.base?.ref === pr.head.ref && sameRepo(p.base.repo) &&
    sameRepo(p.head?.repo) && /^task\/.+/.test(p.head.ref) && p.head.ref === row.head.ref &&
    SHA.test(p.head.sha) &&
    p.head.sha !== sha && p.head.sha === row.head.sha;
  if (!valid(row)) return null;
  const actual = await read('GET', repoPath('/pulls/' + row.number));
  if (!valid(actual) || actual.merged !== true || actual.merged_by?.login !== OWNER ||
      actual.merged_by.id !== 69465219 || actual.merged_by.type !== 'User') return null;
  return { id, pr: actual };
}

function completeScope(p, files, scope) {
  return Array.isArray(files) && files.length > 0 && files.length === p.changed_files &&
    new Set(files.map(f => f.filename)).size === files.length &&
    files.every(f => [f.filename, ...(f.previous_filename ? [f.previous_filename] : [])]
      .every(path => typeof path === 'string' && matchesAny(path, scope) && !matchesAny(path, CONFIG.protected)));
}

// Task PRs are squash-merged by approve.mjs. Match only commits in this PR,
// excluding previous integrations and closed PRs that were never merged.
export async function integrationGate(pr, ctx, list = paginate, read = api) {
  const failures = [], warnings = [], tasks = [];
  const commits = await list(repoPath(`/pulls/${pr.number}/commits`));
  if (!commits.length || commits.length !== pr.commits || commits.at(-1).sha !== pr.head.sha ||
      new Set(commits.map(c => c.sha)).size !== commits.length) {
    failures.push(fail('INTEGRATION-HISTORY', 'Empty, incomplete or changed integration history.', 'verify the PR head and commit list.'));
    return { failures, warnings, tasks };
  }
  const closed = await list(repoPath('/pulls?state=closed&base=' + encodeURIComponent(pr.head.ref)));
  const landed = closed.filter(p => p.merged_at && p.base.ref === pr.head.ref);
  const merged = new Map(landed.map(p => [p.merge_commit_sha, p]));
  const repair = pr.number === 120 || commits.some(c => c.sha === REPAIR_120);
  const extra = repair ? commits.slice(COMPONENTS_120.length + 1) : [];
  const later = new Map();
  const ids = COMPONENTS_120.map(([, id]) => id);
  if (repair) {
    const issue = await checkRepair120(pr, ctx.board, commits, landed, read);
    if (issue) failures.push(fail('INTEGRATION-REPAIR', issue, 'verify the protected #120 repair record and original task PRs.'));
    else {
      const used = new Set(ids);
      const heads = new Set([...commits.map(c => c.sha),
        ...COMPONENTS_120.map(([, , sha]) => merged.get(sha).head.sha)]);
      for (const { sha } of extra) {
        const rows = closed.filter(p => p.merge_commit_sha === sha && (p.merged_at || p.merged));
        if (!rows.length) continue; // Direct entry: must pass the repair or approved-main checks below.
        const row = rows[0];
        const task = rows.length === 1 && landed.filter(p => p.number === row.number).length === 1 &&
          await laterTask(pr, row, ctx.board, sha, read);
        if (!task || used.has(task.id) || heads.has(task.pr.head.sha)) {
          failures.push(fail('INTEGRATION-PR', `Invalid or duplicate later task squash at ${sha}.`, 'verify the merged board task and its recorded head.'));
          break;
        }
        used.add(task.id);
        heads.add(task.pr.head.sha);
        later.set(sha, task);
      }
    }
  }
  const suffix = new Set([REPAIR_120, ...extra.map(c => c.sha)]);
  for (const { sha } of commits) {
    const added = later.get(sha);
    if (repair && suffix.has(sha) && !added) continue;
    const p = added?.pr || merged.get(sha);
    if (!p) {
      failures.push(fail('INTEGRATION-PR', `No merged task PR for ${sha}.`, 'use the task PR merge bot.'));
      continue;
    }
    const task = boardTaskFor(p.number, p.title, ctx.board, CONFIG.repo);
    tasks.push(`#${p.number} — ${task?.id ?? 'unknown task'} at ${p.head.sha}`);
    if (!task) {
      failures.push(fail('TASK-ID', `#${p.number} has no matching board task for ${CONFIG.repo}.`, 'check the task board and PR title.'));
    } else {
      // The foreman marks tasks done after their merge. Apply the original
      // task checks to each component, never a union of everyone's scope.
      const board = { ...ctx.board, [task.id]: { ...ctx.board[task.id], done: false } };
      const files = await list(repoPath(`/pulls/${p.number}/files`));
      if (added) {
        if (!completeScope(p, files, board[task.id].scope)) {
          failures.push(fail('TASK-SCOPE', `#${p.number} lacks a complete file list inside ${task.id}'s explicit Scope.`,
            'verify all paths including the source of a rename.'));
          continue;
        }
        added.files = files;
      }
      // A rename out of a dependency manifest also removes the old manifest.
      const renamed = added ? files.filter(f => f.previous_filename)
        .map(f => ({ filename: f.previous_filename, status: 'removed' })) : [];
      const result = evaluateGate({ ...ctx, board, number: p.number, title: p.title,
        body: p.body, author: p.user?.login, files: files.concat(renamed) });
      for (const f of result.failures) failures.push({ ...f, msg: `#${p.number}: ${f.msg}` });
      warnings.push(...result.warnings.map(w => `#${p.number}: ${w}`));
    }
    const comments = await list(repoPath(`/issues/${p.number}/comments`));
    const eligible = added ? comments.filter(c => Date.parse(c.created_at) <= Date.parse(p.merged_at)) : comments;
    if (!signalsFor(eligible, p.head.sha).ready) {
      failures.push(fail('INTEGRATION-READY', `#${p.number} lacks Ready for ${p.head.sha}.`, 'provide the signed Ready comment on that task PR.'));
    }
  }
  let verified = { repairs: [], syncs: [] };
  if (repair && !failures.length) {
    verified = await checkRepairSequence({ commits: extra, board: ctx.board, componentIds: ids,
      anchor: REPAIR_120, anchorTree: 'be06507489f14ca1c7f6ee04862c34311c3dddaf', read, taskSquashes: later });
    if (verified.issue) failures.push(fail('INTEGRATION-REPAIR', verified.issue,
      'verify each task squash, completed repair cycle and approved-main sync.'));
  }
  return { failures, warnings, tasks, repair: repair && !failures.length ? REPAIR_120 : null,
    repairs: !failures.length ? verified.repairs : [], syncs: !failures.length ? verified.syncs : [] };
}

async function main() {
  const event = process.env.GITHUB_EVENT_PATH ? JSON.parse(readFileSync(process.env.GITHUB_EVENT_PATH, 'utf8')) : {};
  const number = Number(process.env.PR_NUMBER || event.pull_request?.number);
  if (!number) throw new Error('PR_NUMBER missing');
  const pr = await api('GET', repoPath(`/pulls/${number}`));
  let board = null;
  let boardError = null;
  try { board = await loadBoard(); } catch (e) { boardError = e.message; console.log(`::warning::${e.message}`); }
  const ctx = {
    number, title: pr.title, body: pr.body || '', author: pr.user?.login, board, boardError,
    files: await paginate(repoPath(`/pulls/${number}/files`)),
    openPrs: (await paginate(repoPath('/pulls?state=open'))).map((p) => ({ number: p.number, title: p.title, body: p.body || '' })),
  };
  const res = board && isIntegrationPR(pr) ? await integrationGate(pr, ctx) : evaluateGate(ctx);
  const ok = res.failures.length === 0;
  const lines = [`## gate: ${ok ? 'passed' : 'FAILED'}`, '', `PR #${number} "${pr.title}" (task: ${res.task ?? '-'})`, ''];
  for (const task of res.tasks || []) { lines.push(`- ${task}`); console.log(`Integration task ${task}`); }
  if (res.repair) lines.push(`- Verified #120 integration repair ${res.repair}`);
  for (const sha of res.repairs || []) lines.push(`- Verified repair after completed CI cycle ${sha}`);
  for (const sha of res.syncs || []) lines.push(`- Verified exact approved-main CI sync ${sha}`);
  for (const f of res.failures) { lines.push(`- ❌ ${f.msg}`); console.log(`::error title=gate ${f.rule}::${f.msg}`); }
  for (const w of res.warnings) { lines.push(`- ⚠️ ${w}`); console.log(`::warning title=gate review hint::${w}`); }
  if (ok && !res.warnings.length) lines.push('- ✅ all gate rules satisfied');
  appendSummary(lines.join('\n'));
  try {
    const text = renderFeedback({ gate: 'gate', sha: pr.head.sha, ok, items: res.failures.map((f) => f.msg), note: res.warnings.length ? `Reviewer hints: ${res.warnings.join(' ')}` : 'Nothing to do.' });
    await upsertFeedback({ pr: number, gate: 'gate', text, createIfMissing: !ok });
  } catch (e) { console.log(`feedback not written: ${e.message}`); }
  if (!ok) process.exit(1);
}

if (import.meta.url === `file://${process.argv[1]}`) main().catch((e) => { console.error(e); process.exit(1); });
