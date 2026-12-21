// SPDX-License-Identifier: MPL-2.0
// Focused runs before the full run (focused-e2e.yml; Mayank, 17 Dec 2026: "Can ci bot not start it according to our
// rules rather than relying of us"). The rule it applies (lemma-control notes/control-lessons.md):
//   - a PR body line `Focused tests: FixtureTest#testName, FixtureTest` names the tests (classes or class#method,
//     comma-separated; a bare class name means org.lemma.browser.sample.<name>);
//   - once `gate` (which includes the task's Scope) is green on the PR's current head H, CI runs full-e2e.yml with just
//     those tests three times in parallel, and posts the aggregate result as the commit status `e2e-focused` on H;
//   - only when all three pass does CI start the full run on H (status `full-e2e`, which the merge bot reads);
//     if one fails there is no full run on H, and a new head starts again;
//   - nothing is cancelled or stopped early: every run finishes and shows every failing test;
//   - a PR with no such line gets nothing automatic from here (the merge bot's full run at Ready is unchanged).
// New launches bind each selection to the exact head and PR. Existing serial runs can finish.
// Runs from the default branch only and never checks out or runs PR code.
import { api, appendSummary, repoPath, REPO } from './lib.mjs';

import { FOCUSED, SLOTS, confirmed, legacyStatus, history, selection, reservation, inspect, launch } from './parallel-focused.mjs';
export { FOCUSED };
export const E2E = 'full-e2e';
export const REPEATS = 3;
/** Pure. A PR into integration/<name> (rules/integration-branches) gets the same three focused runs and no full run. */
export function isIntegrationBase(baseRef) {
  return /^integration\//.test(String(baseRef ?? ''));
}
// A run still queued or running after 3 hours lost its runner or was dropped from the queue: one restart, as attempt 2
// (which full-e2e.yml never retries again), so a chain run is started at most twice.
const STALE_MS = 3 * 3600e3;
const SAMPLE_PACKAGE = 'org.lemma.browser.sample';

/** Pure. The PR body's `Focused tests:` line -> { tests } (comma-joined, fully qualified), { problem }, or null. */
export function parseFocused(body) {
  const lines = String(body ?? '').replace(/\r/g, '').split('\n').filter(l => l.startsWith('Focused tests:'));
  if (lines.length > 1) return { problem: 'expected a single Focused tests line' };
  const line = lines[0];
  if (line === undefined) return null;
  const raw = line.replace(/^Focused tests:/, '').replace(/[\s`]/g, '');
  if (!raw) return null;
  if (!/^[A-Za-z0-9_.#,]{1,500}$/.test(raw)) {
    return { problem: "the 'Focused tests:' line may hold only class or class#method names separated by commas (at most 500 characters)" };
  }
  const tests = raw.split(',').filter(Boolean).map((t) => (t.includes('.') ? t : `${SAMPLE_PACKAGE}.${t}`));
  if (!tests.length) return null;
  const expanded = tests.join(',');
  if (expanded.length > 1000) return { problem: 'the expanded selection exceeds the runner limit of 1000 characters' };
  return { tests: expanded, count: tests.length };
}

/** Pure. A status description written by this bot or by full-e2e.yml for the chain -> { run, phase } or null. */
export function parseChain(description) {
  const d = String(description ?? '');
  let m = /^run ([1-9]) of \d+ (queued|running|retrying)/.exec(d);
  if (m) return { run: Number(m[1]), phase: m[2] === 'queued' ? 'queued' : 'running', again: /\bagain\b|attempt 2/.test(d) };
  m = /^([1-9]) of \d+ passed/.exec(d);
  if (m) return { run: Number(m[1]), phase: 'passed' };
  m = /^run ([1-9]) of \d+ failed/.exec(d);
  if (m) return { run: Number(m[1]), phase: 'failed' };
  return null;
}

/**
 * Pure. ctx = { pr: {number, body, draft, state, baseRef, headSha, headRepo, labels}, defaultBranch, repo,
 *   checks: {gate, 'pr-gate'}, focused: {state, description, updated_at} | null, e2e: {state} | null, now }
 *   -> { action: 'none' | 'focused' | 'full', run, again, tests, reasons }
 * checks values: 'success', 'failure', 'pending', 'skipped', 'missing', ... (the newest check run's state).
 */
export function evaluateFocused(ctx) {
  const { pr } = ctx;
  const none = (...reasons) => ({ action: 'none', run: 0, again: false, tests: '', reasons });
  if (pr.state !== 'open') return none('the PR is not open');
  if (pr.draft) return none('the PR is a draft');
  if (pr.headRepo && pr.headRepo !== ctx.repo) return none('the head branch is in another repository');
  const integration = isIntegrationBase(pr.baseRef);
  if (pr.baseRef !== ctx.defaultBranch && !integration) return none(`the base branch is ${pr.baseRef}, not ${ctx.defaultBranch}`);
  if ((pr.labels || []).includes('hold')) return none('the hold label is on');
  const list = parseFocused(pr.body);
  if (!list) return none('no "Focused tests:" line in the PR body: nothing runs automatically');
  if (list.problem) return none(list.problem);
  if (ctx.e2e) return none(`${E2E} has already started on this head`);
  if (ctx.checks?.gate !== 'success') return none(`gate is ${ctx.checks?.gate ?? 'missing'} on this head: focused runs start once it is green`);
  if (ctx.checks?.['pr-gate'] === 'failure') return none('pr-gate failed on this head: push a fix');

  const f = ctx.focused;
  const go = (action, run, again, reason) => ({ action, run, again, tests: list.tests, reasons: [reason] });
  if (!f) return { ...go('focused', 1, false, `three parallel focused runs (${list.count} test(s))`), slots: SLOTS };
  // Continue the previous protocol for unmodified serial chains already in flight.
  if (f.parallelWaiting) return none(f.description);
  const c = parseChain(f.description);
  if (!c) return none(`${FOCUSED} on this head has a description this bot does not know (${f.description}); Control decides`);
  if (f.state === 'failure' || f.state === 'error' || c.phase === 'failed') {
    return none(`focused run ${c.run} of ${REPEATS} failed on this head: no full run on it (a new head starts again)`);
  }
  if (f.state === 'success') {
    if (c.phase === 'passed' && c.run >= REPEATS) {
      if (integration) return none(`all ${REPEATS} focused runs passed: a PR into ${pr.baseRef} gets no full run`);
      return go('full', 0, false, `all ${REPEATS} focused runs passed: starting ${E2E}`);
    }
    return none(`${FOCUSED} is success with an unexpected description (${f.description}); Control decides`);
  }
  // pending
  if (c.phase === 'passed') {
    if (c.run >= REPEATS) return none(`${FOCUSED} says ${c.run} passed but is still pending; Control decides`);
    return go('focused', c.run + 1, false, `focused run ${c.run} of ${REPEATS} passed: starting run ${c.run + 1}`);
  }
  const stale = ctx.now - Date.parse(f.updated_at) > STALE_MS;
  if (stale && !c.again) return go('focused', c.run, true, `focused run ${c.run} of ${REPEATS} has been ${c.phase} for over 3 hours: starting it again, once`);
  if (stale) return none(`focused run ${c.run} of ${REPEATS} is stuck after one restart; Control decides`);
  return none(`focused run ${c.run} of ${REPEATS} is ${c.phase}`);
}

async function checkStates(sha) {
  const runs = [];
  for (let page = 1; page <= 10; page++) {
    const r = await api('GET', repoPath(`/commits/${sha}/check-runs?per_page=100&page=${page}`));
    runs.push(...(r.check_runs || []));
    if ((r.check_runs || []).length < 100) break;
  }
  const out = {};
  for (const name of ['gate', 'pr-gate']) {
    const mine = runs.filter((r) => r.name === name).sort((a, b) => new Date(b.started_at) - new Date(a.started_at));
    out[name] = mine[0] ? (mine[0].status === 'completed' ? mine[0].conclusion : 'pending') : 'missing';
  }
  return out;
}

export async function handle(number) {
  const pr = await api('GET', repoPath(`/pulls/${number}`));
  const defaultBranch = (await api('GET', repoPath(''))).default_branch;
  const sha = pr.head.sha;
  if (pr.number !== number || pr.head.repo?.full_name !== REPO || pr.base.repo?.full_name !== REPO ||
      defaultBranch !== 'main' || REPO !== 'Mymayankyadav/lemma-browser') throw Error('unexpected pull request');
  const statuses = await history(sha);
  const ctx = {
    pr: { number, body: pr.body || '', draft: pr.draft, state: pr.state, baseRef: pr.base.ref, headSha: sha, headRef: pr.head.ref, headRepo: pr.head.repo?.full_name, labels: pr.labels.map((l) => l.name) },
    defaultBranch, repo: REPO, checks: await checkStates(sha),
    focused: statuses.find((s) => s.context === FOCUSED && s.creator?.login === 'github-actions[bot]') || null, e2e: statuses.find((s) => s.context === E2E) || null,
    now: Date.now(),
  };
  const selected = selection(pr, parseFocused(pr.body)?.tests);
  const batch = reservation(statuses, selected, pr.number);
  const unchanged = async () => {
    const last = await api('GET', repoPath('/pulls/' + number));
    if (!selected || last.state !== 'open' || last.head.repo?.full_name !== REPO || last.base.repo?.full_name !== REPO ||
        last.base.ref !== pr.base.ref || last.base.sha !== pr.base.sha || last.head.ref !== pr.head.ref ||
        last.draft !== pr.draft || last.labels.some(l => l.name === 'hold') !== pr.labels.some(l => l.name === 'hold') ||
        selection(last, parseFocused(last.body)?.tests)?.key !== selected.key) throw Error('PR changed during evaluation');
    return last;
  };
  if (batch?.blocked) throw Error(batch.blocked);
  if (batch?.changed) ctx.focused = null;
  else if (!batch) ctx.focused = await legacyStatus(statuses, api, ms => new Promise(resolve => setTimeout(resolve,ms)));
  else {
    let result = await inspect(batch, statuses);
    // A report posts its terminal receipt just before GitHub completes the workflow.
    for (let i = 0; result.finishing && i < 8; i++) {
      await new Promise(resolve => setTimeout(resolve, 3000));
      result = await inspect(batch, statuses);
    }
    if (result.finishing) throw Error('terminal receipt still lacks a completed workflow');
    if (result.state === 'pending') {
      if (ctx.focused?.state === 'success') {
        await unchanged();
        await api('POST', repoPath('/statuses/' + sha), {context:FOCUSED, state:'pending', description:result.reason});
      }
      ctx.focused = result.missing ? null : { state:'pending', description:result.reason, parallelWaiting:true };
    } else {
      const f = ctx.focused;
      if (f?.state !== result.state || f.description !== result.description || f.target_url !== result.target_url) {
        const live = await unchanged();
        await api('POST', repoPath('/statuses/' + sha), result);
        // Ready and the gate can both arrive before the last receipt. A status
        // published by Actions does not necessarily trigger a merge evaluation.
        // Notify once, on publication only. Never authorize the merge here.
        if (result.state === 'success' && live.base.ref === 'integration/lemma-browser' &&
            live.head.ref.startsWith('task/') && !live.draft && live.labels.some(l => l.name === 'ready') &&
            !live.labels.some(l => l.name === 'hold')) {
          await api('POST', repoPath('/actions/workflows/review-merge.yml/dispatches'), {
            ref: 'main', inputs: { pr: String(number), focus_head: sha },
          });
        }
      }
      ctx.focused = result;
    }
  }
  const res = evaluateFocused(ctx);
  console.log(`#${number} ${sha}: ${res.action} ${JSON.stringify(res.reasons)}`);
  if (res.action !== 'none') {
    const fresh = await unchanged();
    if (res.action === 'full') {
      const proof = await confirmed(fresh, res.tests, await history(sha));
      if (!proof) return { ...res, action:'none', reasons:['the focused proof is no longer sufficient on this head'] };
    }
  }
  if (res.action === 'focused' && res.slots) {
    await launch(selected, statuses, defaultBranch, process.env.GITHUB_RUN_ID);
  } else if (res.action === 'focused') {
    const description = `run ${res.run} of ${REPEATS} queued${res.again ? ' again' : ''}`;
    await api('POST', repoPath(`/statuses/${sha}`), { state: 'pending', context: FOCUSED, description });
    await api('POST', repoPath('/actions/workflows/full-e2e.yml/dispatches'), {
      ref: defaultBranch, inputs: { pr: String(number), sha, attempt: res.again ? '2' : '1', tests: res.tests, chain: String(res.run) },
    });
  } else if (res.action === 'full') {
    // The same dispatch the merge bot makes (scripts/ci/approve.mjs), so the full run is the one it would have started.
    await api('POST', repoPath('/actions/workflows/full-e2e.yml/dispatches'), { ref: ctx.pr.headRef, inputs: { pr: String(number), sha, attempt: '1' } });
    await api('POST', repoPath(`/statuses/${sha}`), { state: 'pending', context: E2E, description: `queued after ${REPEATS} passing focused runs (attempt 1)` });
  }
  return res;
}

async function main() {
  const number = Number(process.env.PR_NUMBER);
  if (!Number.isInteger(number) || number <= 0) throw new Error('PR_NUMBER must be a pull request number');
  const r = await handle(number);
  appendSummary(`## focused-e2e\n\n- #${number}: ${r.action}${r.run ? ` (run ${r.run})` : ''} — ${r.reasons.join('; ')}`);
}

if (import.meta.url === `file://${process.argv[1]}`) main().catch((e) => { console.error(e); process.exit(1); });
