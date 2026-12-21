// SPDX-License-Identifier: MPL-2.0
// Run only with local fixtures. The controller's fetch calls and both workflow gh commands are intercepted.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';

const repo = 'Mymayankyadav/lemma-browser', sha = 'a'.repeat(40);
const bot = {login: 'github-actions[bot]'}, runURL = id => `https://github.com/${repo}/actions/runs/${id}`;
process.env.GITHUB_REPOSITORY = repo;
process.env.GITHUB_TOKEN = 'intercepted';
process.env.GITHUB_RUN_ID = '900';
const { confirmed, history, inspect, launch, selection, reservation, FOCUSED } = await import('../parallel-focused.mjs');
const { handle, parseFocused } = await import('../focused.mjs');
const pr = {
  number: 123, state: 'open', draft: false, labels: [], body: 'Task: B55 · Agent: chat-2#k7q3\n\nFocused tests: ExampleTest, OtherTest#run',
  head: {repo:{full_name:repo}, ref:'task/B55-example', sha},
  base: {repo:{full_name:repo}, ref:'integration/lemma-browser', sha:'b'.repeat(40)},
};
const tests = parseFocused(pr.body).tests, selected = selection(pr, tests);
const digest = createHash('sha256').update(tests).digest('hex');
const workflow = file => readFileSync(new URL(`../../../.github/workflows/${file}.yml`, import.meta.url), 'utf8');
const child = workflow('full-e2e'), evaluator = workflow('focused-e2e');

function harness() {
  const rows = [], dispatch = [], runs = new Map(), writes = [];
  function add(x) { rows.unshift({ id:(rows[0]?.id || 0)+1, creator:bot, ...x }); }
  const slot = n => `${FOCUSED}/123/900/${n}`;
  function event(n, kind, attempt = 1, id = 1000 + 10*n + attempt, batch = 900, payload = digest) {
    const target_url = runURL(id);
    const addStatus = (state, description) => add({state, description, context:`${FOCUSED}/123/${batch}/${n}`, target_url});
    addStatus('pending', `running ${attempt} ${payload}`);
    if (kind === 'pass') addStatus('success', `passed ${attempt} ${payload}`);
    if (kind === 'infra') addStatus('pending', `retrying ${attempt} ${payload}`);
    if (kind === 'fail') addStatus('failure', `run ${n} of 3 failed: instrumentation failure, shard check failure (attempt ${attempt})`);
    runs.set(String(id), {id, event:'workflow_dispatch', path:'.github/workflows/full-e2e.yml',
      repository:{id:1479538172, full_name:repo}, workflow_id:440950951, head_branch:'main', actor:bot, triggering_actor:bot,
      display_title:`focus-123-${sha}-p${n}.${batch}.${attempt}`, run_attempt:1, status:'completed', conclusion:kind==='pass'?'success':'failure'});
  }
  async function request(method, path, payload) {
    const url = path.slice(('/repos/'+repo).length);
    if (method === 'GET' && url.startsWith('/actions/runs/')) return runs.get(url.split('/').at(-1));
    if (method === 'GET' && url === '') return {default_branch:'main'};
    if (method === 'GET' && url === '/pulls/123') return pr;
    if (method === 'GET' && url === `/commits/${sha}/statuses?per_page=100&page=1`) return rows;
    if (method === 'GET' && url === `/commits/${sha}/check-runs?per_page=100&page=1`)
      return {check_runs:[{name:'gate',status:'completed',conclusion:'success'}]};
    if (method === 'POST') {
      writes.push({url,payload});
      if (url === '/statuses/'+sha) { add(payload); return rows[0]; }
      if (url === '/actions/workflows/full-e2e.yml/dispatches') { dispatch.push(payload); return null; }
    }
    throw Error('unexpected operation '+method+' '+url);
  }
  return { rows, dispatch, runs, writes, event, add, request, slot,
    launch: () => launch(selected, rows, 'main', 900, request),
    inspect: () => inspect(reservation(rows, selected), rows, request),
    confirmed: (p = pr) => confirmed(p, parseFocused(p.body)?.tests, rows, request),
  };
}

test('reserve once and issue all three requests concurrently, without waiting on a sibling', async () => {
  const h = harness();
  const waiting = [];
  const invoke = launch(selected, h.rows, 'main', 900, async (m,p,x) => {
    await h.request(m,p,x);
    if (p.endsWith('/dispatches')) await new Promise(resolve => waiting.push(resolve));
  });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(waiting.length, 3);
  assert.deepEqual(h.dispatch.map(x=>x.inputs.chain).sort(), ['1','2','3']);
  for (const {ref,inputs} of h.dispatch) {
    assert.equal(ref,'main');
    assert.deepEqual({...inputs,chain:undefined},{pr:'123',sha,tests,batch:'900',chain:undefined,attempt:'1'});
  }
  assert.equal(h.writes[0].payload.context,FOCUSED);
  assert.equal(h.writes[0].payload.state,'pending');
  waiting.forEach(done => done());
  await invoke;
  await h.launch();
  assert.equal(h.dispatch.length,3);
});

test('a refused slot alone can be reissued once, while an ambiguous transport failure is never duplicated', async () => {
  for (const status of [422, 503]) {
    const h = harness();
    await assert.rejects(launch(selected, h.rows, 'main', 900, async (m,p,x)=>{
      if (x.inputs?.chain === '2') throw Object.assign(Error('intercepted'), {status});
      return h.request(m,p,x);
    }), /incomplete/);
    assert.equal(h.dispatch.length,2);
    await h.launch(); await h.launch();
    assert.equal(h.dispatch.length,status === 422 ? 3 : 2);
    for (const n of [1,2,3]) h.event(n,'pass');
    assert.equal((await h.inspect()).state,'success');
  }
});

test('receipt checks bind PR, SHA, exact selection, expanded tests, all three bot runs, and aggregate URL', async () => {
  const h = harness(); await h.launch();
  for (const n of [3,1]) h.event(n,'pass');
  assert.equal((await h.inspect()).state,'pending');
  h.event(2,'pass');
  const result = await h.inspect();
  assert.deepEqual(result,{state:'success',description:'3 of 3 passed (attempt 1)',context:FOCUSED,target_url:runURL(1031)});
  assert(!await h.confirmed());
  h.add(result);
  assert.equal((await h.confirmed()).id,h.rows[0].id);
  assert(await h.confirmed({...pr, body:'Different prose\n'+pr.body}));
  for (const p of [{number:456}, {head:{sha:'e'.repeat(40)}}, {body:pr.body+' '}, {body:pr.body+'\nFocused tests: ExampleTest'},
    {body:pr.body.replace('ExampleTest','SecondTest')}, {body:'no selection'}]) assert(!await h.confirmed({...pr,...p}));
  assert(!await confirmed(pr,tests+',More',h.rows,h.request));
  h.add({...result,target_url:runURL(1011)});
  assert(!await h.confirmed());
});

test('a failed slot remains failed after late passes, including an unauthorized attempt 2', async () => {
  const h = harness(); await h.launch();
  h.event(2,'fail');
  assert.equal((await h.inspect()).state,'failure');
  h.event(1,'pass'); h.event(3,'pass'); h.event(2,'pass',2);
  const result = await h.inspect();
  assert.equal(result.state,'failure'); assert.equal(result.target_url,runURL(1021));
  h.add({...result,state:'success',description:'3 of 3 passed (attempt 1)'});
  assert(!await h.confirmed());
});

test('each slot permits a single explicit infrastructure retry with a distinct, bound run', async () => {
  const h = harness(); await h.launch();
  h.event(1,'pass'); h.event(2,'pass'); h.event(3,'infra');
  assert.equal((await h.inspect()).state,'pending');
  h.event(3,'pass',2);
  assert.deepEqual(await h.inspect(),{context:FOCUSED,state:'success',description:'3 of 3 passed (attempt 2)',target_url:runURL(1032)});
  h.event(3,'pass',2,1033);
  assert.equal((await h.inspect()).state,'pending');
});

test('reject mismatched workflow metadata, tampered or duplicate evidence, and untrusted status creators', async () => {
  const h = harness(); await h.launch();
  for (const n of [1,2,3]) h.event(n,'pass');
  const run=h.runs.get('1021');
  for (const patch of [{id:1011},{workflow_id:0},{path:'other.yml'},{event:'workflow_run'},{head_branch:'task/B55'},
     {actor:{login:'else'}},{triggering_actor:{}},{repository:{full_name:repo,id:0}},{display_title:run.display_title+'x'},
     {run_attempt:2},{conclusion:'cancelled'},{status:'queued'}]) {
    h.runs.set('1021',{...run,...patch});
    assert.equal((await h.inspect()).state,'pending',JSON.stringify(patch));
  }
  h.runs.set('1021',run);
  const good = h.rows[0];
  for (const patch of [{description:'passed 1 wrong'}, {creator:{}}, {target_url:runURL(1021)}, {state:'pending'}]) {
    h.rows[0]={...good,...patch}; assert.equal((await h.inspect()).state,'pending');
  }
  h.rows[0]=good;
  h.add({...good,id:999});
  assert.equal((await h.inspect()).state,'pending');
});

function serial(h,retry=0) {
  for (const n of [1,2,3]) {
    h.add({context:FOCUSED,state:'pending',description:`run ${n} of 3 queued`});
    for (const a of retry===n?[1,2]:[1]) {
      const id=n*100+a, failed=retry===n&&a===1;
      const add=(description,state='pending')=>h.add({context:FOCUSED,state,description,target_url:runURL(id)});
      add(`run ${n} of 3 running (attempt ${a})`);
      if (failed) add(`run ${n} of 3 retrying after an infrastructure failure (boot), attempt 2`);
      else add(`${n} of 3 passed (attempt ${a})`,n===3?'success':'pending');
      h.runs.set(String(id),{id,actor:bot,triggering_actor:bot,run_attempt:1,event:'workflow_dispatch',
        head_branch:'main',status:'completed',conclusion:failed?'failure':'success',
        repository:{id:1479538172,full_name:repo},workflow_id:440950951,path:'.github/workflows/full-e2e.yml',
        display_title:'full-e2e'});
    }
  }
}

test('serial 3/3 requires three distinct ordered authenticated runs, including the original infrastructure attempt',async()=>{
  for(const retry of [0,1,2,3]){
    const h=harness();serial(h,retry);assert.equal((await h.confirmed()).id,retry?11:9);
    if(retry){
      h.runs.get(String(retry*100+1)).conclusion='success';
      assert(!await h.confirmed());
    }
  }
  for(const mutate of [
    h=>h.rows.splice(1), h=>h.rows[0].target_url=null, h=>h.rows[3].target_url=null,
    h=>h.rows.splice(6,1),h=>h.rows.splice(4,1),h=>h.rows.splice(8,1),
    h=>h.rows[3].description='1 of 3 passed (attempt 1)',
    h=>h.rows[3].target_url=h.rows[4].target_url=h.rows[6].target_url,
    h=>h.rows[0].description='3 of 3 passed (attempt 2)',
    h=>h.rows[0].creator={login:'other'},h=>h.runs.delete('101'),
    h=>h.runs.get('201').actor={login:'other'},h=>h.runs.get('101').run_attempt++,
    h=>h.runs.get('301').display_title='another workflow',h=>h.runs.get('101').status='in_progress',
    h=>h.runs.get('201').conclusion='failure',h=>h.runs.get('201').workflow_id++,
    h=>h.runs.get('301').triggering_actor={login:'outside'},
  ]){
    const h=harness();serial(h);mutate(h);assert(!await h.confirmed(),String(mutate));
  }
});

test('legacy serial results stay usable only until a durable changed-line mark or reservation', async () => {
  const h = harness();
  serial(h);
  assert.equal((await h.confirmed()).id,9);
  h.add({context:FOCUSED+'-edited/123',state:'success',description:'Focused selection change recorded'});
  h.add({...h.rows[1],id:11});
  assert(!await h.confirmed());
  await h.launch();
  assert.equal(h.dispatch.length,3);
  h.add({...h.rows.at(-1),id:18});
  assert(!await h.confirmed());
});

test('full status history deduplicates overlaps, rejects contradictory evidence and stops at the page bound', async () => {
  const page=Array.from({length:100},(_,i)=>({id:101-i,context:'example'}));
  let reads=0;
  const rows=await history(sha,async()=>++reads===1?page:[page.at(-1),{id:1,context:'old'}]);
  assert.equal(rows.length,101);assert.equal(rows.at(-1).id,1);
  reads=0;
  await assert.rejects(history(sha,async()=>++reads===1?page:[{id:2,context:'changed'}]), /ambiguous/);
  await assert.rejects(history(sha,async()=>[{id:0}]), /invalid/);
  reads=0;
  await assert.rejects(history(sha,async()=>{reads++;return page;}), /incomplete/);
  assert.equal(reads,30);
});

function intercepted(t,h,override=()=>undefined) {
  t.mock.method(globalThis,'fetch',async (url,opts={})=>{
    const path=new URL(url).pathname+new URL(url).search;
    const body=opts.body && JSON.parse(opts.body);
    const answer=override(opts.method,path,body) ?? await h.request(opts.method,path,body);
    return new Response(JSON.stringify(answer),{status:200});
  });
}

test('production handler launches a parallel batch, tolerates report-before-completion and never starts full on integration', async t => {
  const h=harness(); let finishing=true;
  intercepted(t,h,(_m,p)=>{
    if (p.endsWith('/actions/runs/1031') && finishing) {
      finishing=false;
      return {...h.runs.get('1031'),status:'in_progress',conclusion:null};
    }
  });
  let waits=0;
  t.mock.method(globalThis,'setTimeout',(resolve,ms)=>{assert.equal(ms,3000);waits++;resolve();});
  assert.deepEqual((await handle(123)).slots,[1,2,3]);
  await handle(123);
  assert.equal(h.dispatch.length,3);
  h.event(3,'pass');
  await handle(123);
  assert.equal(waits,1);
  assert.equal(h.rows.find(x=>x.context===FOCUSED).state,'pending');
  h.event(2,'pass');h.event(1,'pass');
  await handle(123);
  assert.equal(h.rows[0].description,'3 of 3 passed (attempt 1)');
  assert.equal(h.dispatch.length,3);
  const num=h.writes.length;
  await handle(123);
  assert.equal(h.writes.length,num);
});

test('the last passing receipt wakes an already Ready integration task once, after publishing the aggregate', async t => {
  const h=harness(), calls=[];
  let live={...pr,labels:[{name:'ready'}]};
  intercepted(t,h,(method,path,body)=>{
    if(path.endsWith('/pulls/123')) return live;
    if(method==='POST') calls.push([path,body]);
    if(path.endsWith('/review-merge.yml/dispatches')) return {};
  });
  const wakes=()=>calls.filter(([p])=>p.endsWith('/review-merge.yml/dispatches'));
  await handle(123);
  h.event(3,'pass'); h.event(2,'pass');
  await handle(123);
  assert.deepEqual(wakes(),[]);
  h.event(1,'pass');
  await handle(123);
  assert.equal(calls.at(-2)[0],'/repos/'+repo+'/statuses/'+sha);
  assert.equal(calls.at(-2)[1].state,'success');
  assert.deepEqual(wakes(),[['/repos/'+repo+'/actions/workflows/review-merge.yml/dispatches',
    {ref:'main',inputs:{pr:'123',focus_head:sha}}]]);
  await handle(123);
  assert.equal(wakes().length,1);
  assert.equal(h.dispatch.length,3);
  for (const delta of [{labels:[]},{labels:[{name:'ready'},{name:'hold'}]},{draft:true},
      {head:{...pr.head,ref:'rules/sample'}},{base:{...pr.base,ref:'integration/other'}}]) {
    live={...pr,labels:[{name:'ready'}],...delta};
    h.rows.splice(0,1);
    await handle(123);
    assert.equal(wakes().length,1);
  }
});

test('full starts exactly once after verified 3/3 on main, and never on an early failed slot', async t => {
  const h=harness();
  intercepted(t,h,(_m,p)=>p.endsWith('/pulls/123') ? {...pr,base:{...pr.base,ref:'main'}} : undefined);
  await handle(123);
  h.event(3,'pass');h.event(1,'pass');
  await handle(123);
  assert.equal(h.dispatch.length,3);
  h.event(2,'fail'); await handle(123);
  assert.equal(h.rows[0].state,'failure');assert.equal(h.dispatch.length,3);
  // Replace the fixture with a clean status history for an independent success path.
  h.rows.length=0;h.dispatch.length=0;
  await handle(123);
  for (const n of [3,1,2]) h.event(n,'pass');
  await handle(123);await handle(123);
  assert.equal(h.dispatch.length,4);
  assert.deepEqual(h.dispatch[3],{ref:pr.head.ref,inputs:{sha,pr:'123',attempt:'1'}});
});

test('production handler refuses to publish a result across a head, base, selection or hold race', async t => {
  const h=harness();await h.launch();
  for(const n of [1,2,3]) h.event(n,'pass');
  let current=pr, reads=0;
  intercepted(t,h,(_m,p)=>p.endsWith('/pulls/123') && ++reads%2===0 ? current : undefined);
  for(const patch of [{head:{...pr.head,sha:'e'.repeat(40)}},{base:{...pr.base,sha:'f'.repeat(40)}},
    {body:pr.body+' '},{labels:[{name:'hold'}]}]) {
    current={...pr,...patch};
    await assert.rejects(handle(123),/PR changed/);
  }
  assert.equal(h.writes.length,7);
});

const start=child.split('      - name: Mark full-e2e as running\n')[1].split('        run: |\n')[1].split('      - name: Plan the shards')[0];
const report=child.split('\n  report:\n')[1].split('        run: |\n')[1];
const edited=evaluator.split('  selection-edited:\n')[1].split('        run: |\n')[1].split('\n  focused:\n')[0];
function shell(block, over={}, input='') {
  const fn=`gh() {
    if [[ "$*" == *' --jq .default_branch' ]]; then printf 'main'; return; fi
    printf '%s ' "$@"; printf '\\n'
  }\n`;
  const proc=spawnSync('/bin/bash',['--noprofile','--norc','-eu','-o','pipefail','-c',fn+block],{
    encoding:'utf8',timeout:5000,input,
    env:{PATH:process.env.PATH,PR:'123',SHA:sha,BATCH:'900',CHAIN:'2',TESTS:tests,ATTEMPT:'1',
      GITHUB_RUN_ATTEMPT:'1',GITHUB_ACTOR:bot.login,GITHUB_REF:'refs/heads/main',GITHUB_REF_NAME:'main',
      GITHUB_REPOSITORY:repo,URL:runURL(1021),CONTEXT:FOCUSED,INSTRUMENTATION:'success',MERGE:'success',
      APK_SIZE:'skipped',INFRA:'',REAL_FAILED:'0',CASE_NOTE:'',SUMMARY:'',SHARD_OFFSET:'0',GITHUB_EVENT_PATH:'-',...over},
  });
  assert.ifError(proc.error);
  return proc;
}
test('workflow writes only the current slot, preserves the single infrastructure retry, and directly wakes the controller',()=>{
  assert.match(child,/format\('-focus-\{0\}-\{1\}', inputs\.batch, inputs\.chain\)/);
  assert.match(child,/format\('focus-\{0\}-\{1\}-p\{2\}\.\{3\}\.\{4\}', inputs\.pr, inputs\.sha, inputs\.chain, inputs\.batch, inputs\.attempt\)/);
  assert.match(child,/fail-fast: false/);
  for (const slot of ['1','2','3']) {
    const initial=shell(start,{CHAIN:slot}),last=shell(report,{CHAIN:slot});
    for (const proc of [initial,last]) {
      assert.equal(proc.status,0,proc.stderr);
      assert.ok(proc.stdout.includes(`context=e2e-focused/123/900/${slot} `));
      assert(!proc.stdout.includes('context=e2e-focused '));
    }
    assert.ok(initial.stdout.includes('description=running 1 '+digest));
    assert.ok(last.stdout.includes('description=passed 1 '+digest));
    assert.match(last.stdout,/workflows\/focused-e2e\.yml\/dispatches/);
  }
  for (const env of [{BATCH:'001'},{CHAIN:'4'},{GITHUB_ACTOR:'someone'},{GITHUB_RUN_ATTEMPT:'2'},{GITHUB_REF:'refs/heads/task/evil'}]) {
    for (const block of [start,report]) {
      const proc=shell(block,env);
      assert.notEqual(proc.status,0); assert.equal(proc.stdout,'');
    }
  }
  const infra={INSTRUMENTATION:'failure',MERGE:'failure',INFRA:'boot'};
  const retry=shell(report,infra);
  assert.equal(retry.status,0,retry.stderr);
  assert.ok(retry.stdout.includes('description=retrying 1 '+digest));
  for (const field of ['attempt]=2','batch]=900','chain]=2','tests]='+tests]) assert.ok(retry.stdout.includes('inputs['+field));
  for (const env of [{...infra,REAL_FAILED:'1'},{...infra,ATTEMPT:'2'},{...infra,INFRA:''}]) {
    const proc=shell(report,env);assert.equal(proc.status,0,proc.stderr);
    assert.match(proc.stdout,/state=failure .*description=run 2 of 3 failed:/);
    assert.doesNotMatch(proc.stdout,/workflows\/full-e2e\.yml\/dispatches/);
  }
  const legacy=shell(report,{BATCH:'',CHAIN:'3'});
  assert.match(legacy.stdout,/state=success .*context=e2e-focused .*description=3 of 3 passed \(attempt 1\)/);
});

test('real edit step compares the Focused tests line alone without evaluating PR content',()=>{
  assert.match(evaluator,/github\.event\.pull_request\.head\.repo\.full_name == github\.repository/);
  assert.doesNotMatch(edited,/checkout|\$\{\{ github\.event\.pull_request\.body/);
  for (const [body,changed] of [['other text\r\n'+pr.body,false], [pr.body+'\n$(exit 1)',false],
    [pr.body+' ',true],['line removed',true],[pr.body.replace('ExampleTest','Else'),true]]) {
    const result=shell(edited,{},JSON.stringify({changes:{body:{from:pr.body}},pull_request:{body}}));
    assert.equal(result.status,0,result.stderr);
    assert.equal(result.stdout.includes('context=e2e-focused-edited/123'),changed);
    assert.equal(result.stdout.includes('workflows/focused-e2e.yml/dispatches'),changed);
  }
});

test('a verified earlier failure survives line edits and three green replacement runs on the same head',async()=>{
  const changed={...pr,body:pr.body.split(', OtherTest')[0]}, changedTests=parseFocused(changed.body).tests;
  const next=selection(changed,changedTests);
  const payload=createHash('sha256').update(changedTests).digest('hex');
  for(const phase of ['already published','late callback','legacy','earlier pass']){
    const h=harness();
    if(phase==='legacy') h.add({context:FOCUSED,state:'failure',description:'run 1 of 3 failed: example',target_url:runURL(88)});
    else {
      await h.launch();
      h.event(1,'pass');h.event(3,'pass');
      if (phase !== 'late callback') {
        h.event(2,phase==='earlier pass'?'pass':'fail');
        h.add(await h.inspect());
      }
    }
    await launch(next,h.rows,'main',901,h.request);
    for (const n of [1,2,3]) h.event(n,'pass',1,2000+n,901,payload);
    if(phase==='late callback') h.event(2,'fail');
    const result=await inspect(reservation(h.rows,next),h.rows,h.request);
    assert.equal(result.state==='success',phase==='earlier pass',phase);
    if (phase==='late callback') {
      assert.equal(result.state,'failure');
      assert.equal(result.target_url,runURL(1021));
    }
    h.add({context:FOCUSED,state:'success',description:'3 of 3 passed (attempt 1)',target_url:runURL(2003)});
    assert.equal(Boolean(await h.confirmed(changed)),phase==='earlier pass');
  }
});

test('one unavailable sibling cannot hide a verified failure or grant a pass',async()=>{
  for (const kind of ['pass','fail']) {
    const h=harness();await h.launch();
    h.event(1,'pass');h.event(2,kind);h.event(3,'pass');
    const check=inspect(reservation(h.rows,selected),h.rows,(m,p)=>{
      if(p.endsWith('1011')) throw Error('unavailable');
      return h.request(m,p);
    });
    if(kind==='fail') assert.equal((await check).state,'failure');
    else await assert.rejects(check,/unavailable/);
  }
});

test('a replacement selection waits for active, incomplete, unknown, or unreadable earlier evidence', async()=>{
  const changed={...pr,body:pr.body.split(', OtherTest')[0]}, changedTests=parseFocused(changed.body).tests;
  const next=selection(changed,changedTests), payload=createHash('sha256').update(changedTests).digest('hex');
  for (const mode of ['active','unknown run','unlaunched','orphan','serial queued','serial working','serial passed','serial red','infra retry pending']) {
    const h=harness();
    if (mode.startsWith('serial') || mode==='infra retry pending') {
      h.add({context:FOCUSED,state:'pending',description:'run 1 of 3 queued'});
      if (mode!=='serial queued') {
        const target_url=runURL(727);
        const failed=mode==='serial red'||mode==='infra retry pending';
        h.add({context:FOCUSED,state:'pending',description:'run 1 of 3 running (attempt 1)',target_url});
        if(mode==='serial passed')h.add({context:FOCUSED,state:'pending',description:'1 of 3 passed (attempt 1)',target_url});
        if(mode==='serial red')h.add({context:FOCUSED,state:'failure',description:'run 1 of 3 failed: instrumentation failure',target_url});
        if(mode==='infra retry pending') h.add({context:FOCUSED,state:'pending',description:'run 1 of 3 retrying after an infrastructure failure (boot), attempt 2',target_url});
        h.runs.set('727',{id:727,repository:{id:1479538172,full_name:repo},workflow_id:440950951,
          path:'.github/workflows/full-e2e.yml',event:'workflow_dispatch',head_branch:'main',actor:bot,triggering_actor:bot,
          run_attempt:1,display_title:'full-e2e',status:mode==='serial working'?'in_progress':'completed',conclusion:failed?'failure':'success'});
      }
    } else {
      await h.launch();
      h.event(1,'pass');h.event(2,'pass');
      if(mode!=='unlaunched')h.event(3,mode==='active'?'started':'pass');
      if(mode==='unknown run') h.runs.delete('1031');
    }
    await launch(next,h.rows,'main',901,h.request);
    for (const n of [1,2,3]) h.event(n,'pass',1,2000+n,901,payload);
    if(mode==='orphan') h.rows.splice(h.rows.findIndex(s=>s.description.startsWith('parallel 123 900 ')),1);
    const result=await inspect(reservation(h.rows,next),h.rows,h.request);
    assert.equal(result.state,mode==='serial passed'?'success':mode==='serial red'?'failure':'pending',mode);
    h.add({context:FOCUSED,state:'success',description:'3 of 3 passed (attempt 1)',target_url:runURL(2003)});
    assert.equal(Boolean(await h.confirmed(changed)),mode==='serial passed',mode);
  }
});

test('only CI can supply a legacy pass, and an overwritten failure cannot authorize a full run',async t=>{
  const h=harness();
  const passed={context:FOCUSED,state:'success',description:'3 of 3 passed (attempt 1)',target_url:runURL(20)};
  h.add({...passed,creator:{login:'outside'}});
  assert(!await h.confirmed());
  h.add({context:FOCUSED,state:'failure',description:'run 2 of 3 failed: instrumentation failure',target_url:runURL(19)});
  h.add(passed);
  assert(!await h.confirmed());
  intercepted(t,h,(_m,p)=>p.endsWith('/pulls/123') ? {...pr,base:{...pr.base,ref:'main'}} : undefined);
  assert.equal((await handle(123)).action,'none');
  assert.equal(h.dispatch.length,0);
});

test('untrusted red and a parallel reservation on another PR with the same head cannot block genuine three passes',async()=>{
  const h=harness();
  h.add({context:FOCUSED,state:'failure',creator:{login:'outside'},description:'run 2 of 3 failed: instrumentation failure',target_url:runURL(9)});
  h.add({context:FOCUSED,state:'pending',description:`parallel 321 999 ${digest}`,target_url:runURL(999)});
  h.add({context:FOCUSED+'/321/999/1',state:'pending',description:'requested '+digest,target_url:runURL(999)});
  await h.launch();
  for(const n of [1,2,3])h.event(n,'pass');
  const result=await h.inspect(); assert.equal(result.state,'success');
  h.add(result);
  assert(await h.confirmed());
});

test('reject a list under 500 raw characters when its expansion exceeds the existing 1000-character shell limit',()=>{
  const line=Array.from({length:50},(_,i)=>'Test'+i).join(',');
  assert.ok(line.length<500);
  assert.match(parseFocused('Focused tests: '+line).problem,/1000/);
});


test('literal selection keeps interior carriage returns while normal CRLF lines keep their proof', async () => {
  const h = harness(); await h.launch();
  for (const n of [1,2,3]) h.event(n, 'pass');
  h.add(await h.inspect());
  const lf = { ...pr, body: pr.body + '\nMore evidence\n' };
  const crlf = { ...lf, body: lf.body.replace(/\n/g, '\r\n') };
  const changed = { ...lf, body: lf.body.replace('ExampleTest,', 'ExampleTest\r,') };
  assert.deepEqual(parseFocused(changed.body), parseFocused(lf.body));
  assert.equal(selection(crlf, tests).key, selection(lf, tests).key);
  assert(await h.confirmed(crlf));
  assert.equal(await h.confirmed(changed), null);
  assert.notEqual(selection(changed, tests).key, selection(lf, tests).key);
  assert.equal(reservation(h.rows, selection(changed, tests)).changed, true);
});

test('the real edit step agrees with the controller at every CR and LF boundary', () => {
  const event = (from, body) => JSON.stringify({ changes: { body: { from } }, pull_request: { body } });
  for (const [from, body, changed] of [
    [pr.body, pr.body + '\r', true],
    [pr.body + '\n', pr.body + '\r\n', false],
    [pr.body + '\r\n', pr.body + '\r\r\n', true],
    [pr.body, pr.body.replace('ExampleTest,', 'ExampleTest\r,'), true],
    [pr.body, pr.body + '\r\nOther prose\r', false],
  ]) {
    const result = shell(edited, {}, event(from, body));
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout.includes('context=e2e-focused-edited/123'), changed);
    assert.equal(result.stdout.includes('workflows/focused-e2e.yml/dispatches'), changed);
  }
  // Batch all 32 x 32 pairs through the exact jq expression used by the shell.
  const bodies = [];
  for (const prefix of ['', 'Notes\r\n']) for (const inner of ['', '\r']) {
    for (const suffix of ['', '\r', '\n', '\r\n', '\r\r\n', '\r\r', '\nNotes', '\r\nNotes\r']) {
      const body = prefix + pr.body.replace('ExampleTest,', 'ExampleTest' + inner + ',') + suffix;
      const parsed = parseFocused(body);
      assert.equal(parsed.tests, tests);
      bodies.push({ body, key: selection({ ...pr, body }, parsed.tests).key });
    }
  }
  const cases = bodies.flatMap(a => bodies.map(b => ({ input: event(a.body, b.body), changed: a.key !== b.key })));
  const filter = edited.split("changed=$(jq -r '")[1].split("' \"$GITHUB_EVENT_PATH\"")[0];
  const result = spawnSync('jq', ['-c', filter], { encoding: 'utf8', input: cases.map(c => c.input).join('\n') });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(cases.length, 1024);
  assert.deepEqual(result.stdout.trim().split('\n').map(JSON.parse), cases.map(c => c.changed));
});
