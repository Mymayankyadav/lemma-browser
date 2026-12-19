// SPDX-License-Identifier: MPL-2.0
// Only the default-branch evaluator writes the aggregate. Its per-PR concurrency group serializes
// reservations and reconciliation. Every evaluation reads all receipts, even after a coalesced wake.
import { createHash } from 'node:crypto';
import { api, repoPath, REPO } from './lib.mjs';

export const FOCUSED = 'e2e-focused';
export const SLOTS = [1, 2, 3];
const BOT = 'github-actions[bot]';
const fromCI = s => s?.creator?.login === BOT;
const WORKFLOW_ID = 440950951;
const MARK = /^parallel ([1-9]\d{0,6}) ([1-9]\d{0,16}) ([a-f0-9]{64})$/;
const hash = text => createHash('sha256').update(text).digest('hex');
const source = id => `https://github.com/${REPO}/actions/runs/${id}`;
const context = (b, n) => `${FOCUSED}/${b.pr}/${b.id}/${n}`;
const requestLine = b => 'requested ' + (b.digest || hash(b.tests));
const chain = (b, n, attempt) => `p${n}.${b.id}.${attempt}`;
const marker = b => `parallel ${b.pr} ${b.id} ${b.key}`;
const validId = id => /^[1-9]\d{0,16}$/.test(String(id)) && Number.isSafeInteger(Number(id));
const current = (s, aggregate) => s?.state === aggregate.state && s.description === aggregate.description &&
  s.target_url === aggregate.target_url && s.creator?.login === BOT;

export function selection(pr, tests) {
  const lines = String(pr.body || '').replace(/\r/g, '').split('\n').filter(l => l.startsWith('Focused tests:'));
  if (lines.length !== 1 || !tests || !/^[a-f0-9]{40}$/.test(pr.head.sha) || !/^[1-9]\d{0,6}$/.test(pr.number)) return null;
  return { pr: pr.number, sha: pr.head.sha, tests, key: hash(JSON.stringify([pr.number, pr.head.sha, lines[0], tests])) };
}

// The combined status endpoint drops superseded failures. Status IDs are monotonic in this repository.
// Deduplicate page overlap, reject truncation and preserve all previous attempts of the same slot.
export async function history(sha, read = api) {
  const rows = new Map();
  for (let i = 1; i <= 30; i++) {
    const page = await read('GET', repoPath(`/commits/${sha}/statuses?per_page=100&page=${i}`));
    if (!Array.isArray(page) || page.length > 100) throw Error('invalid status page');
    for (const s of page) {
      if (!Number.isSafeInteger(s?.id) || s.id <= 0 || typeof s.context !== 'string') throw Error('invalid status ID');
      if (rows.has(s.id) && JSON.stringify(rows.get(s.id)) !== JSON.stringify(s)) throw Error('ambiguous status history');
      rows.set(s.id, s);
    }
    if (page.length < 100) return [...rows.values()].sort((a, b) => b.id - a.id);
  }
  throw Error('incomplete focused status history');
}

export function reservation(rows, selected, number = selected?.pr) {
  rows = rows.filter(fromCI);
  const markers = rows.filter(s => s.context === FOCUSED && s.description?.startsWith('parallel '));
  const newest = markers.find(s => s.description.startsWith(`parallel ${number} `));
  if (!newest) {
    if (rows.some(s => s.context.startsWith(`${FOCUSED}/${number}/`))) return { blocked: 'missing reservation' };
    if (markers.length || rows.some(s => s.context.startsWith(FOCUSED + '/'))) return { changed:true };
    return rows.some(s => s.context === `${FOCUSED}-edited/${number}`) ? { changed: true } : null;
  }
  const m = MARK.exec(newest.description);
  if (!m || !validId(m[2]) || newest.state !== 'pending' || newest.creator?.login !== BOT ||
      newest.target_url !== source(m[2])) return { blocked: 'invalid reservation' };
  if (!selected || Number(m[1]) !== selected.pr || m[3] !== selected.key) return { changed: true };
  return { ...selected, id: m[2], start: newest.id };
}

function trusted(run, url) {
  return validId(run?.id) && url === source(run.id) && run.repository?.full_name === REPO && run.repository?.id === 1479538172 &&
    run.workflow_id === WORKFLOW_ID && run.path === '.github/workflows/full-e2e.yml' &&
    run.event === 'workflow_dispatch' && run.head_branch === 'main' && run.actor?.login === BOT &&
    run.run_attempt === 1 && run.triggering_actor?.login === BOT;
}
function childOK(run, b, n, url, attempt) {
  return trusted(run, url) && run.display_title === `focus-${b.pr}-${b.sha}-${chain(b, n, attempt)}`;
}

// Each launch is reserved before its POST. A definite HTTP refusal may be retried on a later wake.
// A timeout or other ambiguous response is not evidence of rejection. Never duplicate a possibly live slot.
export async function launch(selected, rows, ref, id, request = api) {
  rows = rows.filter(fromCI);
  let b = reservation(rows, selected);
  if (b?.blocked || !selected || ref !== 'main' || !validId(id)) throw Error('invalid parallel launch');
  const post = body => request('POST', repoPath('/statuses/' + selected.sha), body);
  if (!b || b.changed) {
    if (rows.some(s => s.context === FOCUSED && s.target_url === source(id))) throw Error('reused generation');
    b = { ...selected, id: String(id) };
    await post({ context: FOCUSED, state: 'pending', description: marker(b), target_url: source(b.id) });
  }
  const attempts = await Promise.allSettled(SLOTS.map(async n => {
    const slot = context(b, n);
    const prior = rows.filter(s => s.context === slot);
    if (prior.length && !(prior.length === 2 && prior[0].description === 'dispatch refused' &&
        prior[0].state === 'error' && prior[1].description === requestLine(b) && prior[1].state === 'pending' &&
        prior.every(s => s.creator?.login === BOT && s.target_url === source(b.id)))) return;
    const record = (state, description) => post({ context: slot, state, description, target_url: source(b.id) });
    await record('pending', requestLine(b));
    try {
      await request('POST', repoPath('/actions/workflows/full-e2e.yml/dispatches'), {
        ref, inputs: { sha: b.sha, pr: String(b.pr), tests: b.tests, chain: String(n), batch: b.id, attempt: '1' },
      });
    } catch (e) {
      if ([400, 403, 404, 422, 429].includes(e.status)) await record('error', 'dispatch refused');
      throw e;
    }
  }));
  if (attempts.some(a => a.status === 'rejected')) throw Error('incomplete parallel dispatch; check the reserved slots');
}

// A real case failure is terminal. Only the original full-e2e infrastructure
// branch may authorize attempt two in the same slot, with a fresh run ID.
async function receipt(b, n, records, read) {
  const digest = b.digest || hash(b.tests);
  if (!records.length) return { missing: true };
  if (records.some(s => s.creator?.login !== BOT || s.id <= b.start)) return {};
  const claim = (state, description) => records[0]?.target_url === source(b.id) &&
    records[0].state === state && records[0].description === description;
  if (!claim('pending', requestLine(b))) return {};
  records.shift();
  if (claim('error', 'dispatch refused')) {
    records.shift();
    if (!records.length) return { missing: true };
    if (!claim('pending', requestLine(b))) return {};
    records.shift();
  }
  const ids = [];
  for (const attempt of [1, 2]) {
    const [start, end] = records.splice(0, 2);
    const url = start?.target_url, id = url?.split('/').at(-1);
    if (!validId(id) || source(id) !== url || ids.includes(id) || start.state !== 'pending' ||
        start.description !== `running ${attempt} ${digest}` || !end || end.target_url !== url) return {};
    ids.push(id);
    const run = await read('GET', repoPath('/actions/runs/' + id));
    if (!childOK(run, b, n, url, attempt)) return {};
    // report dispatches the evaluator just before the workflow itself completes.
    if (run.status !== 'completed') return { finishing: true };
    if (end.state === 'failure' && end.description?.startsWith(`run ${n} of 3 failed:`) &&
        ['failure', 'timed_out'].includes(run.conclusion)) {
      return { failure: { context: FOCUSED, state: 'failure', target_url: url, description: end.description } };
    }
    if (attempt === 1 && end.state === 'pending' && end.description === `retrying 1 ${digest}` &&
        run.conclusion === 'failure') continue;
    if (records.length || run.conclusion !== 'success' || end.state !== 'success' ||
        end.description !== `passed ${attempt} ${digest}`) return {};
    return { ids, url, attempt };
  }
  return {};
}

async function assess(b, rows, read) {
  const pending = reason => ({ state: 'pending', reason });
  if (!b || b.blocked || b.changed) return pending('no matching generation');
  const checks = await Promise.allSettled(SLOTS.map(n => receipt(b, n, rows.filter(s => s.context === context(b, n)).reverse(), read)));
  const slots = checks.filter(r => r.status === 'fulfilled').map(r => r.value);
  const failure = slots.find(s => s.failure);
  if (failure) return failure.failure;
  const unavailable = checks.find(r => r.status === 'rejected');
  if (unavailable) throw unavailable.reason;
  if (slots.some(s => s.missing)) return { ...pending('unclaimed slot or refused dispatch'), missing: true };
  if (slots.some(s => s.finishing)) return { ...pending('waiting for workflow completion'), finishing: true };
  const ids = slots.flatMap(s => s.ids || []);
  if (slots.some(s => !s.url) || new Set(ids).size !== ids.length) return pending('no proof of three independent passing runs');
  const last = slots[2];
  return { context: FOCUSED, state: 'success', description: `3 of 3 passed (attempt ${last.attempt})`, target_url: last.url };
}

// A live serial result needs all three ordered passes. A replacement batch
// may also supersede a completed prefix but receives no credit from it.
// Inspect every old URL before deciding, so a missing runner cannot hide a red.
async function serialEvidence(rows, read, final = null) {
  const child = new Set(rows.filter(s => s.context.startsWith(FOCUSED + '/')).map(s => s.target_url).filter(Boolean));
  const old = rows.filter(s => s.context === FOCUSED && !child.has(s.target_url) &&
    /^(?:run [123] of 3 (?:queued|running|retrying|failed:)|[123] of 3 passed)/.test(s.description)).reverse();
  const wait = { state:'pending', reason:'waiting for earlier serial focused evidence' };
  const urls = [...new Set(old.map(s => s.target_url).filter(Boolean))];
  const runs = new Map();
  const outcomes = await Promise.allSettled(urls.map(async url => {
    const id = url.split('/').at(-1);
    if (!validId(id) || source(id) !== url) return wait;
    const run = await read('GET', repoPath('/actions/runs/' + id));
    if (!trusted(run, url) || run.display_title !== 'full-e2e') return wait;
    const list = old.filter(s => s.target_url === url);
    const failure = list.find(s => s.state === 'failure' && /^run [123] of 3 failed:/.test(s.description));
    if (run.status !== 'completed') return { ...wait, finishing:Boolean(failure ||
      list.some(s => /^[123] of 3 passed/.test(s.description))) };
    if (failure && ['failure','timed_out'].includes(run.conclusion)) {
      return { context:FOCUSED, state:'failure', target_url:url, description:failure.description };
    }
    runs.set(url,run);
    return { state:'success' };
  }));
  const failed = outcomes.find(r => r.value?.state === 'failure');
  if (failed) return failed.value;
  if (outcomes.some(r => r.value?.finishing)) return { ...wait, finishing:true };
  if (outcomes.some(r => r.value?.state !== 'success')) return wait;
  let completed = 0;
  while (old.length) {
    const n = completed + 1, queue = old.shift();
    if (n > 3 || queue.state !== 'pending' || queue.target_url ||
        queue.description !== `run ${n} of 3 queued`) return wait;
    for (const attempt of [1,2]) {
      const start = old.shift(), end = old.shift();
      const run = runs.get(start?.target_url);
      if (!run || start.state !== 'pending' || start.description !== `run ${n} of 3 running (attempt ${attempt})` ||
          !end || start.target_url !== end.target_url) return wait;
      runs.delete(start.target_url);
      if (attempt === 1 && run.conclusion === 'failure' && end.state === 'pending' &&
          end.description.startsWith(`run ${n} of 3 retrying after an infrastructure failure (`) &&
          end.description.endsWith('), attempt 2')) continue;
      if (run.conclusion !== 'success' || end.state !== (n === 3 ? 'success' : 'pending') ||
          end.description !== `${n} of 3 passed (attempt ${attempt})` || (n === 3 && final && end !== final)) return wait;
      completed++;
      break;
    }
  }
  return !runs.size && (!final || completed === 3) ? {state:'success'} : wait;
}

export async function legacyStatus(rows, read = api, pause = null) {
  const trustedRows = rows.filter(fromCI);
  const f = trustedRows.find(s => s.context === FOCUSED);
  if (f?.state !== 'success') return f;
  if (trustedRows.some(s => s.context === FOCUSED && ['failure','error'].includes(s.state))) {
    return {state:'failure', description:'earlier focused failure on this head'};
  }
  let result = await serialEvidence(trustedRows,read,f);
  for (let i = 0; pause && result.finishing && i < 8; i++) {
    await pause(3000);
    result = await serialEvidence(trustedRows,read,f);
  }
  return result.state === 'success' ? f : {...result,description:result.reason,parallelWaiting:true};
}

// Re-read every launch on this PR and SHA. Never discard older red, active,
// incomplete or unreadable runs merely because an edit started three more.
export async function inspect(b, rows, read = api) {
  const unresolved = { state:'pending', reason:'waiting for earlier focused evidence on this head' };
  if (!b || b.blocked || b.changed) return unresolved;
  rows = rows.filter(fromCI);
  const ids = new Set([b.id]);
  const others = [];
  for (const row of rows) {
    if (row.id >= b.start || row.context !== FOCUSED || !row.description?.startsWith('parallel ')) continue;
    const m = MARK.exec(row.description);
    if (m && Number(m[1]) !== b.pr) continue;
    if (!m || row.state !== 'pending' || !validId(m[2]) ||
        row.target_url !== source(m[2]) || row.creator?.login !== BOT || ids.has(m[2])) {
      others.push(null);
      continue;
    }
    ids.add(m[2]);
    const old = { id:m[2], pr:b.pr, sha:b.sha, start:row.id };
    const claim = rows.find(s => s.target_url === row.target_url && SLOTS.some(n => s.context === context(old,n)) &&
      s.state === 'pending' && /^requested [0-9a-f]{64}$/.test(s.description));
    others.push(claim ? { ...old, digest:claim.description.slice(10) } : null);
  }
  const orphan = rows.some(s => s.context.startsWith(`${FOCUSED}/${b.pr}/`) && !ids.has(s.context.split('/')[2]));
  const proofs = await Promise.allSettled([assess(b,rows,read), serialEvidence(rows,read),
    ...others.map(old => old ? assess(old,rows,read) : unresolved)]);
  const failure = proofs.find(p => p.value?.state === 'failure');
  if (failure) return failure.value;
  const unavailable = proofs.find(p => p.status === 'rejected');
  if (unavailable) throw unavailable.reason;
  if (proofs.some(p => p.value.finishing)) return { ...unresolved, finishing:true };
  if (proofs[0].value.state === 'success' && (orphan || proofs.some(p => p.value.state !== 'success'))) return unresolved;
  return proofs[0].value;
}

// Legacy serial receipts stay readable while they finish. Once a parallel
// generation exists a generic status alone cannot grant merge credit.
export async function confirmed(pr, tests, rows, read = api) {
  rows = rows.filter(fromCI);
  const f = rows.find(s => s.context === FOCUSED);
  const b = reservation(rows, selection(pr, tests), pr.number);
  if (!b) {
    if (f?.state !== 'success' || !/^3 of 3 passed \(attempt [12]\)$/.test(f.description)) return null;
    return selection(pr,tests) && await legacyStatus(rows,read) === f ? f : null;
  }
  if (!f || b.changed || b.blocked || f.state !== 'success' || f.id <= b.start) return null;
  const result = await inspect(b, rows, read);
  return result.state === 'success' && current(f, result) ? f : null;
}
