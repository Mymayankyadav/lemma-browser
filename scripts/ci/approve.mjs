// SPDX-License-Identifier: MPL-2.0
// Merge bot (review-merge.yml, lemma-control gate/SPEC.md). CI merges, agents do not. Squash-merges with CI_BOT_TOKEN
// when, on the current head H:
//   1. a `Ready · Head: H` comment (next line `Agent: <name>`) exists;
//   2. the required approvals exist: 2 for a task with lock: true, else 1. An approval is `Approve` then
//      `Order: <id> · Head: H · Agent: codex-<id>` (or `claude-<id>`), from an order-reviewer issue in lemma-control, by an agent with no
//      `Agent:` commit trailer in the PR, one per order; no standing Rework or Spec question on H;
//   3. `gate` and `pr-gate` are green on H, and the commit status `full-e2e` is success on H. When 1-2 hold and the
//      once-per-PR full run has not started for H, the bot dispatches full-e2e.yml for H, except on a PR whose body
//      has a `Focused tests:` line: there focused-e2e.yml starts the full run, only after three passing focused runs
//      on H (scripts/ci/focused.mjs), and the bot never starts one;
//   4. the PR has the `ready` label and no `hold` label, is open, not a draft, targets the default branch from this repo
//      or an integration/* branch (rules/integration-branches: no approval and no full run there; the gate and the three
//      focused runs must pass on H, and the PR needs a `Focused tests:` line);
//   5. it is a board task's PR, not a rules: PR (the Owner or Control merges those).
// Runs from the default branch only and never checks out or runs PR code. Without CI_BOT_TOKEN it refuses to merge.
import { appendFileSync, readFileSync } from 'node:fs';
import {
  CONFIG, api, paginate, repoPath, appendSummary, REPO, GhError, parseLine1, validAgentName, signalsFor, orderApprovals,
  commitTrailers, loadBoard, boardTaskFor, reviewerOrderIds, renderFeedback, upsertFeedback, parseReady, parseVerdict,
} from './lib.mjs';
import { parseFocused, parseChain, isIntegrationBase, FOCUSED, REPEATS } from './focused.mjs';
import { confirmed, history } from './parallel-focused.mjs';

export const E2E = 'full-e2e';
const STALE_E2E_MS = 2 * 3600e3; // a full run still pending after 2 hours lost its runner: one retry

/**
 * Pure. ctx = { pr: {number,title,body,draft,state,baseRef,headSha,headRepo,labels}, defaultBranch, repo, comments,
 *   checks: {gate, 'pr-gate'}, e2e: {state, description, updated_at} | null, board, boardError, orders: Set, trailers: Set,
 *   now } -> { merge, dispatchE2e, retryE2e, reasons, approvals, ready, attempted, task }
 */
export function evaluateMerge(ctx, cfg = CONFIG) {
  const { pr } = ctx;
  const reasons = [];
  const labels = new Set(pr.labels || []);
  if (pr.state !== 'open') reasons.push('the PR is not open');
  if (pr.draft) reasons.push('the PR is a draft (mark it ready for review)');
  const intoIntegration = isIntegrationBase(pr.baseRef);
  if (pr.baseRef !== ctx.defaultBranch && !intoIntegration) reasons.push(`the base branch is ${pr.baseRef}, not ${ctx.defaultBranch}`);
  if (pr.headRepo && pr.headRepo !== ctx.repo) reasons.push('the head branch is in another repository');
  if (/^rules:/.test(String(pr.title))) reasons.push('a rules: PR is merged by the Owner or Control, not by CI');
  const found = boardTaskFor(pr.number, pr.title, ctx.board, cfg.repo);
  const task = found ? ctx.board[found.id] : null;
  if (!ctx.board) reasons.push(`the task board could not be read (${ctx.boardError || 'no board'}); the next event retries`);
  else if (!task) reasons.push('this PR is not a task on the board');
  const line1 = parseLine1(pr.body);
  if (line1 && !validAgentName(line1.agent)) reasons.push(`the PR's Agent name "${line1.agent}" is not valid`);
  if (!labels.has('ready')) reasons.push('the ready label is missing (the builder adds it with Ready)');
  if (labels.has('hold')) reasons.push('the hold label is on: the Owner or Control is holding this PR');

  const sig = signalsFor(ctx.comments, pr.headSha);
  const attempted = (ctx.comments || []).some((c) => parseReady(c.body) || parseVerdict(c.body));
  if (!sig.ready) reasons.push(`there is no "Ready · Head: ${pr.headSha}" comment (with "Agent: <name>" on the next line)`);
  const changes = sig.verdicts.filter((v) => v.kind === 'changes');
  const needed = intoIntegration ? 0 : task?.lock ? 2 : 1;
  const { ok: approvals, ignored } = orderApprovals({ verdicts: sig.verdicts, head: pr.headSha, orders: ctx.orders, trailers: ctx.trailers });
  const waitingForApproval = [];
  if (changes.length) reasons.push(`${changes[0].agent} answered ${changes[0].verdict} on this head${changes[0].what ? `: ${changes[0].what.split('\n')[0]}` : ''}`);
  else if (approvals.length < needed) {
    waitingForApproval.push(`${approvals.length} of ${needed} order-signed approval(s) on ${pr.headSha.slice(0, 7)}${task?.lock ? ' (a 🔒 task needs 2, from different orders)' : ''}`);
    waitingForApproval.push(...ignored, ...sig.ignored);
  }
  for (const n of cfg.requiredChecks) if (ctx.checks?.[n] !== 'success') reasons.push(`${n} is ${ctx.checks?.[n] ?? 'missing'} on the current head (it must be green)`);

  // Once-per-head full run. Mayank, 9 Dec 2026: it starts as soon as everything except the approvals holds (Ready on
  // the head, green gate and pr-gate, no Rework), so it runs while the review does instead of after it. A head that
  // changes after review is a new head and gets its own run, as before.
  let dispatchE2e = false;
  let retryE2e = false;
  const blocked = reasons.length > 0;
  reasons.push(...waitingForApproval);
  if (intoIntegration) {
    // rules/integration-branches: no approval and no full run; the three focused runs are the tests here.
    const list = parseFocused(pr.body);
    const f = ctx.focused;
    const c = f && f.state === 'success' ? parseChain(f.description) : null;
    if (!list || list.problem) reasons.push(`a PR into ${pr.baseRef} needs a valid "Focused tests:" line: its focused runs are its only tests`);
    else if (!(c && c.phase === 'passed' && c.run >= REPEATS)) reasons.push(`${FOCUSED} must read "${REPEATS} of ${REPEATS} passed" on this head (status success)`);
  } else if (!blocked) {
    const e = ctx.e2e;
    const focused = parseFocused(pr.body);
    if (!e && focused?.problem) reasons.push(`${E2E} has not started: ${focused.problem}; fix the line or remove it`);
    else if (!e && focused) reasons.push(`${E2E} starts on this head only after three passing focused runs (status e2e-focused, focused-e2e.yml)`);
    else if (!e) { dispatchE2e = true; reasons.push(`${E2E} has not run on this head: CI starts it now`); }
    else if (e.state === 'pending') {
      const stale = ctx.now - Date.parse(e.updated_at) > STALE_E2E_MS;
      if (stale && !/attempt 2/.test(e.description || '')) { retryE2e = true; reasons.push(`${E2E} has been pending for over 2 hours (lost runner): CI retries it once`); }
      else reasons.push(`${E2E} is running on this head`);
    } else if (e.state !== 'success') reasons.push(`${E2E} is ${e.state} on this head: ${e.description || 'see the run'}`);
  }
  return { merge: reasons.length === 0, dispatchE2e, retryE2e, reasons, approvals, ready: sig.ready, attempted, task: found?.id ?? null };
}

/** Pure: the squash commit message. */
export function mergeMessage(res, prBody) {
  const author = parseLine1(prBody)?.agent ?? 'unknown';
  return `Task: ${res.task}\nAgent: ${author}\nApproved by: ${res.approvals.length ? res.approvals.map((a) => `${a.agent} (order ${a.order})`).join(', ') : 'no review (integration branch: gate and three focused runs passed)'}\nMerged by CI (scripts/ci/approve.mjs).`;
}

async function checkStates(sha, recovery) {
  const runs = await paginate(repoPath(`/commits/${sha}/check-runs`));
  const out = {};
  for (const name of CONFIG.requiredChecks) {
    const mine = runs.filter((r) => r.name === name).sort((a, b) => new Date(b.started_at) - new Date(a.started_at));
    if (recovery && (runs.length >= 3000 || mine.some(r => r.head_sha !== sha || r.app?.slug !== 'github-actions' ||
        r.status !== 'completed' || !Number.isFinite(Date.parse(r.started_at))) ||
        (mine.length > 1 && Date.parse(mine[0].started_at) === Date.parse(mine[1].started_at)))) return {};
    out[name] = mine[0] ? (mine[0].status === 'completed' ? mine[0].conclusion : 'pending') : 'missing';
  }
  return out;
}

async function matchesFocus(pr, focused) {
  const result = await confirmed(pr, parseFocused(pr.body)?.tests, await history(pr.head.sha));
  return result && result.id === focused.id && result.description === focused.description &&
    result.state === focused.state && result.target_url === focused.target_url;
}

// A late older callback or selection edit invalidates an earlier decision.
async function currentProof({pr, focused}) {
  if (!await matchesFocus({number:pr.number, body:pr.body, head:{sha:pr.headSha}},focused)) return false;
  return unchanged(await api('GET', repoPath('/pulls/' + pr.number)), pr);
}

async function loadContext(number, recovery = false) {
  const pr = await api('GET', repoPath(`/pulls/${number}`));
  if (recovery && (pr.number !== number || !eligible(pr))) return null;
  let board = null;
  let boardError = null;
  try { board = await loadBoard(); } catch (e) { boardError = e.message; }
  const combined = await api('GET', repoPath(`/commits/${pr.head.sha}/status`));
  if (recovery && (combined.sha !== pr.head.sha || combined.statuses.filter(s => s.context === FOCUSED).length !== 1)) return null;
  let focused = (combined.statuses || []).find(s => s.context === FOCUSED) || null;
  if (isIntegrationBase(pr.base.ref) && focused?.state === 'success') {
    if (!await matchesFocus(pr, focused)) focused = null;
  }
  const e2e = (combined.statuses || []).find((s) => s.context === E2E) || null; // newest first
  return {
    pr: { number, title: pr.title, body: pr.body || '', draft: pr.draft, state: pr.state, baseRef: pr.base.ref, baseSha: pr.base.sha, baseRepo: pr.base.repo?.full_name, headSha: pr.head.sha, headRef: pr.head.ref, headRepo: pr.head.repo?.full_name, labels: pr.labels.map((l) => l.name) },
    defaultBranch: process.env.DEFAULT_BRANCH || (await api('GET', repoPath(''))).default_branch, repo: REPO,
    comments: await paginate(repoPath(`/issues/${number}/comments`)), checks: await checkStates(pr.head.sha, recovery), e2e,
    focused,
    board, boardError,
    orders: boardTaskFor(number, pr.title, board) ? await reviewerOrderIds() : new Set(),
    trailers: commitTrailers(await paginate(repoPath(`/pulls/${number}/commits`))),
    now: Date.now(),
  };
}

async function dispatchE2e(ctx, attempt) {
  await api('POST', repoPath(`/actions/workflows/full-e2e.yml/dispatches`), { ref: ctx.pr.headRef, inputs: { pr: String(ctx.pr.number), sha: ctx.pr.headSha, attempt: String(attempt) } });
  await api('POST', repoPath(`/statuses/${ctx.pr.headSha}`), { state: 'pending', context: E2E, description: `queued by the merge bot (attempt ${attempt})` });
  console.log(`#${ctx.pr.number}: ${E2E} dispatched for ${ctx.pr.headSha} (attempt ${attempt})`);
}

function squash(ctx, res, token) {
  const { number } = ctx.pr;
  return api('PUT', repoPath(`/pulls/${number}/merge`), { merge_method: 'squash', sha: ctx.pr.headSha, commit_title: `${ctx.pr.title} (#${number})`, commit_message: mergeMessage(res, ctx.pr.body) }, { token });
}

// One bounded, oldest-first list page and one rotating candidate per ten-minute slot.
// Discovery confers no merge credit. Re-use the ordinary live context and decision,
// but never its dispatch, retry, or PR feedback paths.
const target = `integration/${CONFIG.repo}`;
const sha = /^[a-f0-9]{40}$/;
function eligible(p) {
  const labels = p?.labels?.map(l => l.name) ?? [];
  return Number.isSafeInteger(p?.number) && p.number > 0 && p.state === 'open' && p.draft === false &&
    p.base?.repo?.full_name === REPO && p.head?.repo?.full_name === REPO &&
    p.base.ref === target && p.base.sha !== p.head.sha && sha.test(p.base.sha) && sha.test(p.head.sha) &&
    /^task\/[A-Za-z0-9][A-Za-z0-9._-]*$/.test(p.head.ref) && !p.head.ref.includes('..') &&
    labels.includes('ready') && !labels.includes('hold');
}
function unchanged(row, pr) {
  return eligible(row) && row.number === pr.number && row.head.sha === pr.headSha &&
    row.head.ref === pr.headRef && row.head.repo.full_name === pr.headRepo &&
    row.base.sha === pr.baseSha && row.base.ref === pr.baseRef && row.base.repo.full_name === pr.baseRepo &&
    row.title === pr.title && row.body === pr.body;
}
async function reconcileReady() {
  const { CI_BOT_TOKEN: token, GITHUB_EVENT_NAME: event, GITHUB_REF: ref } = process.env;
  if (!token || REPO !== `${CONFIG.owner}/${CONFIG.repo}` || ref !== 'refs/heads/main' ||
      event !== 'schedule') throw Error('Expected a trusted main reconciliation');
  return reconcileWaiting(token);
}

async function reconcileWaiting(token) {
  const list = await api('GET', repoPath(`/pulls?state=open&base=${encodeURIComponent(target)}&sort=created&direction=asc&per_page=100&page=1`));
  if (!Array.isArray(list) || list.length > 100) throw Error('Unexpected candidate page');
  const rows = list.filter(eligible).sort((a,b) => a.number - b.number);
  if (!rows.length) return;
  const row = rows[Math.floor(Date.now() / 600000) % rows.length];
  return reconcileOne(row, token);
}

async function reconcileOne(row, token) {
  const ctx = await loadContext(row.number, true);
  if (!ctx || ctx.defaultBranch !== 'main' || !unchanged(row,ctx.pr) || ctx.comments.length >= 3000) return;
  const res = evaluateMerge(ctx);
  console.log(`#${row.number}: evaluateMerge=${res.merge} ${JSON.stringify(res.reasons)}`);
  if (!res.merge || res.dispatchE2e || res.retryE2e) return;
  // A recovery pass only handles unambiguous current board tasks and the exact
  // terminal status written by full-e2e.yml. Leave every other case to normal events.
  const ready = ctx.comments.find(c => c.id === res.ready?.id);
  if (!Number.isSafeInteger(ready?.id) || !Number.isFinite(Date.parse(ready.created_at)) ||
      ready.created_at !== ready.updated_at) return;
  const task = ctx.board[res.task];
  if (task.done !== false || (task.pr != null && Number(task.pr) !== row.number) ||
      parseLine1(ctx.pr.body)?.task !== res.task || ctx.pr.body.match(/^Focused tests:/gm)?.length !== 1 ||
      !/^3 of 3 passed \(attempt [12]\)$/.test(ctx.focused.description)) return;
  // A retarget, edited task, hold, or label change during the reads invalidates this probe.
  if (!await currentProof(ctx)) return;
  const result = await squash(ctx, res, token);
  if (!result?.merged) throw Error('GitHub did not accept the exact-head squash');
  console.log(`#${row.number}: squash-merged`);
}

// A bot-dispatched gate can finish without a workflow_run notification.
// Bind this independent wake to the dispatch ID, never the newest run on a branch.
const browserRepo = r => r?.full_name === REPO && r.id === 1479538172;
const actionsBot = a => a?.login === 'github-actions[bot]' && a.id === 41898282;
const positive = s => /^[1-9]\d*$/.test(s) && Number.isSafeInteger(Number(s));
// Completion is only a signal to read the current decision. Reuse the same
// strict Ready, board, gate, receipt and last-minute PR checks as recovery.
async function completionRecheck() {
  const { CI_BOT_TOKEN: token, GITHUB_EVENT_NAME: event, GITHUB_REF: ref,
    GITHUB_RUN_ATTEMPT: attempt, PR_NUMBER: number, FOCUS_HEAD: head } = process.env;
  if (!token || REPO !== 'Mymayankyadav/lemma-browser' || ref !== 'refs/heads/main' ||
      attempt !== '1') throw Error('Expected a trusted main completion');
  const payload = JSON.parse(readFileSync(process.env.GITHUB_EVENT_PATH, 'utf8'));
  if (!browserRepo(payload.repository) || payload.repository.default_branch !== 'main') {
    throw Error('Unexpected completion repository');
  }
  if (event === 'workflow_dispatch' && process.env.GITHUB_ACTOR === 'github-actions[bot]' &&
      actionsBot(payload.sender) && positive(number) && sha.test(head) &&
      payload.inputs?.pr === number && payload.inputs.focus_head === head &&
      !payload.inputs.gate_run && !payload.inputs.gate_head) {
    const row = await api('GET', repoPath('/pulls/' + number));
    if (eligible(row) && row.number === Number(number) && row.head.sha === head &&
        browserRepo(row.base.repo) && browserRepo(row.head.repo)) return reconcileOne(row, token);
    return;
  }
  const rules = payload.pull_request;
  if (event === 'pull_request_target' && payload.action === 'closed' && rules?.merged === true &&
      rules.base?.ref === 'main' && browserRepo(rules.base.repo) && browserRepo(rules.head?.repo) &&
      /^rules\//.test(rules.head.ref) && /^rules:/.test(rules.title)) return reconcileWaiting(token);
  throw Error('Invalid completion signal');
}

function completionInputs(env) {
  const { GATE_HEAD: head, PR_NUMBER: pr, GATE_RUN: run } = env;
  if (REPO !== 'Mymayankyadav/lemma-browser' || env.GITHUB_REF !== 'refs/heads/main' ||
      env.GITHUB_EVENT_NAME !== 'workflow_dispatch' || env.GITHUB_ACTOR !== 'github-actions[bot]' ||
      env.GITHUB_RUN_ATTEMPT !== '1' || !positive(pr) || !positive(run) || !sha.test(head)) {
    throw Error('Invalid gate completion request');
  }
  return {pr:Number(pr),run:Number(run),head};
}

async function gateState({pr,run,head},request,prior=null) {
  const row = prior ?? await request('GET',repoPath('/pulls/'+pr));
  if (!eligible(row) || row.number !== pr || row.head.sha !== head ||
      !browserRepo(row.head.repo) || !browserRepo(row.base.repo)) return null;
  const gate = await request('GET',repoPath('/actions/runs/'+run));
  if (gate.id !== run || gate.workflow_id !== 440848897 || gate.path !== '.github/workflows/pr-gate.yml' ||
      gate.event !== 'workflow_dispatch' || gate.head_sha !== head || gate.head_branch !== row.head.ref ||
      !browserRepo(gate.repository) || !browserRepo(gate.head_repository) || gate.run_attempt !== 1 ||
      !actionsBot(gate.actor) || !actionsBot(gate.triggering_actor)) return null;
  if (gate.status === 'completed') return gate.conclusion === 'success' ? {row,green:true} : null;
  if (!['requested','queued','waiting','pending','in_progress'].includes(gate.status) || gate.conclusion !== null) return null;
  return {row,green:false};
}

// Keep one watcher for this exact run. A slow queue can outlive a job, so pass
// a still-live watch to the next main job in the same non-cancelling group.
// This code has no merge credential. It never starts another PR gate.
export async function watchGate(env, request=api, delay=ms=>new Promise(resolve=>setTimeout(resolve,ms))) {
  const target = completionInputs(env);
  let prior=null;
  for (let i=0;i<=40;i++) {
    if (i) await delay(60000);
    // One run read per minute. Refresh the PR at least every five minutes,
    // at handoff, and again without any cached state in the credentialed step.
    const state = await gateState(target,request,i%5===0 ? null : prior);
    if (!state) return false;
    if (state.green) return true;
    prior=state.row;
  }
  await request('POST',repoPath('/actions/workflows/review-merge.yml/dispatches'),{
    ref:'main',inputs:{pr:String(target.pr),gate_run:String(target.run),gate_head:target.head},
  });
  return false;
}

async function completedGate() {
  const token = process.env.CI_BOT_TOKEN;
  if (!token) throw Error('No merge credential configured');
  // Independently recheck the exact run and current task. A skipped pr-gate,
  // stale result, hold or missing Ready still fails the original strict recovery.
  const state = await gateState(completionInputs(process.env),api);
  if (state?.green) return reconcileOne(state.row,token);
}

async function handle(number) {
  const ctx = await loadContext(number);
  const res = evaluateMerge(ctx);
  console.log(`#${number}: merge=${res.merge} ${JSON.stringify(res.reasons)}`);
  if (ctx.pr.state !== 'open') return res;
  if (res.dispatchE2e) await dispatchE2e(ctx, 1);
  if (res.retryE2e) await dispatchE2e(ctx, 2);
  if (!res.merge) {
    if (res.attempted) await upsertFeedback({ pr: number, gate: 'merge', text: renderFeedback({ gate: 'merge', sha: ctx.pr.headSha, ok: false, items: res.reasons }) });
    return res;
  }
  const token = process.env.CI_BOT_TOKEN;
  if (!token) {
    await upsertFeedback({ pr: number, gate: 'merge', text: renderFeedback({ gate: 'merge', sha: ctx.pr.headSha, ok: false, items: ['CI_BOT_TOKEN is not configured, so CI will not merge. Ask the Owner.'] }) });
    return { ...res, merge: false };
  }
  if (isIntegrationBase(ctx.pr.baseRef) && !await currentProof(ctx)) {
    throw Error('PR changed during focused verification');
  }
  try {
    await squash(ctx, res, token);
    console.log(`#${number}: squash-merged`);
    await upsertFeedback({ pr: number, gate: 'merge', text: renderFeedback({ gate: 'merge', sha: ctx.pr.headSha, ok: true, note: `Merged by CI after ${res.approvals.length ? `the approval by ${res.approvals.map((a) => a.agent).join(', ')}` : 'the gate and three focused runs (integration branch, no review)'}.` }), createIfMissing: false });
  } catch (e) {
    const why = e instanceof GhError && [405, 409].includes(e.status) ? `GitHub did not merge yet (${e.message.slice(0, 200)}); the next event retries` : `merge failed: ${e.message.slice(0, 200)}`;
    await upsertFeedback({ pr: number, gate: 'merge', text: renderFeedback({ gate: 'merge', sha: ctx.pr.headSha, ok: false, items: [why] }) });
    console.log(`::warning::#${number}: ${why}`);
    return { ...res, merge: false };
  }
  return res;
}

async function prNumbers() {
  const event = process.env.GITHUB_EVENT_PATH ? JSON.parse(readFileSync(process.env.GITHUB_EVENT_PATH, 'utf8')) : {};
  if (process.env.PR_NUMBER) return [Number(process.env.PR_NUMBER)];
  if (event.issue?.pull_request) return [event.issue.number];
  if (event.pull_request) return [event.pull_request.number];
  const sha = event.workflow_run?.head_sha;
  if (sha) return (await api('GET', repoPath(`/commits/${sha}/pulls`))).filter((p) => p.state === 'open').map((p) => p.number);
  return [];
}

async function main() {
  if (process.argv[2] === '--completion-recheck') return completionRecheck();
  if (process.argv[2] === '--watch-gate') {
    if (await watchGate(process.env)) appendFileSync(process.env.GITHUB_OUTPUT,'green=true\n');
    return;
  }
  if (process.argv[2] === '--completed-gate') return completedGate();
  if (process.argv[2] === '--reconcile-ready') return reconcileReady();
  const numbers = await prNumbers();
  const lines = ['## review-merge', ''];
  for (const n of numbers) {
    const r = await handle(n);
    lines.push(`- #${n}: ${r.merge ? 'merged' : 'not merged'}${r.reasons.length ? ' — ' + r.reasons.join('; ') : ''}`);
  }
  if (!numbers.length) lines.push('- no pull request for this event');
  appendSummary(lines.join('\n'));
}

if (import.meta.url === `file://${process.argv[1]}`) main().catch((e) => { console.error(e); process.exit(1); });
