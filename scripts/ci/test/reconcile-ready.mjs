// SPDX-License-Identifier: MPL-2.0
// Exercise the production entry point with all HTTP intercepted in a child process.
import {test} from 'node:test';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';
import {mkdtempSync,readFileSync,rmSync,writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';

const repo = 'Mymayankyadav/lemma-browser', base = 'integration/lemma-browser';
const head = 'e'.repeat(40), other = 'b'.repeat(40);
const pr = {
  number:132, state:'open', draft:false, labels:[{name:'ready'}], title:'B55 Count opted-in visits',
  body:'Task: B55 · Agent: chat-2#k7q3\n\nFocused tests: org.lemma.browser.sample.SiteActivityTest',
  base:{repo:{full_name:repo},ref:base,sha:other}, head:{repo:{full_name:repo},ref:'task/B55-site-activity',sha:head},
};
const ready = {id:5,created_at:'2026-12-19T09:52:57Z',updated_at:'2026-12-19T09:52:57Z',
  author_association:'OWNER',body:`Ready · Head: ${head}\nAgent: chat-2#k7q3`};
const green = {head_sha:head,app:{slug:'github-actions'},status:'completed',conclusion:'success',started_at:'2026-12-19T10:04:15Z'};
function serial(retry = false) {
  const rows=[], runs={}, bot={login:'github-actions[bot]'};
  const add=(description,id,state='pending')=>rows.unshift({id:rows.length+1,context:'e2e-focused',
    target_url:id ? `https://github.com/${repo}/actions/runs/${id}` : null,creator:bot,state,description});
  for (const n of [1,2,3]) {
    add(`run ${n} of 3 queued`);
    const attempts = retry && n === 3 ? [1,2] : [1];
    for (const a of attempts) {
      const id=n*10+a, failed=a !== attempts.at(-1);
      runs[id]={id,actor:bot,triggering_actor:bot,run_attempt:1,event:'workflow_dispatch',head_branch:'main',
        status:'completed',conclusion:failed?'failure':'success',repository:{id:1479538172,full_name:repo},
        workflow_id:440950951,path:'.github/workflows/full-e2e.yml',display_title:'full-e2e'};
      add(`run ${n} of 3 running (attempt ${a})`,id);
      if (failed) add(`run ${n} of 3 retrying after an infrastructure failure (boot), attempt 2`,id);
      else add(`${n} of 3 passed (attempt ${a})`,id,n===3?'success':'pending');
    }
  }
  return {rows,runs,focused:rows[0]};
}
const fixture = {
  pr, ready, board:{B55:{repo:'lemma-browser',lock:true,done:false,pr:null}},
  checks:[{...green,name:'gate'}, {...green,name:'pr-gate'},
    {...green,name:'pr-gate',conclusion:'skipped',started_at:'2026-12-19T09:13:28Z'}],
  ...serial(),
};
const script = fileURLToPath(new URL('../approve.mjs',import.meta.url));
function probe(change={}, env={}) {
  const input = {...fixture,...change};
  const worker = String.raw`
    import fs from 'node:fs';
    import {pathToFileURL} from 'node:url';
    const x=JSON.parse(fs.readFileSync(0,'utf8')), calls=[];
    let reads=0, historyReads=0, ticks=0;
    Date.now=()=>x.now || 0;
    globalThis.fetch=async(url,opts={})=>{
      const {pathname,search}=new URL(url);
      const route=pathname.replace(/^\/repos\/Mymayankyadav\/lemma-browser/,'');
      const method=opts.method||'GET';
      calls.push([method,route+search,opts.body && JSON.parse(opts.body)]);
      const response=(body,status=200)=>new Response(JSON.stringify(body),{status});
      if (method!=='GET') return response({merged:true},x.mergeStatus||200);
      if (route==='/pulls') return response(x.list || [x.pr]);
      if (route==='/pulls/132') return response(++reads===1 ? x.pr : x.last || x.pr);
      if (route.endsWith('/board/tasks.json')) return response({tasks:x.board});
      if (route.endsWith('/issues')) return response([]);
      if (route.endsWith('/comments')) return response(x.maxPage ? Array(100).fill(x.ready) : x.comments || [x.ready]);
      if (route.endsWith('/commits')) return response([]);
      if (route.endsWith('/check-runs')) return response({check_runs:x.checks});
      if (route==='/actions/runs/50491192772' && x.gate) {
        const gate=x.gate;
        return response(ticks++<(x.busy || 0) ? {...gate,status:'in_progress',conclusion:null} : gate);
      }
      if (route.startsWith('/actions/runs/')) return response(x.runs?.[route.split('/').at(-1)] || {});
      if (route.endsWith('/statuses')) return response(++historyReads>1 && x.late ? x.late : x.rows);
      if (route.endsWith('/status')) return response({sha:x.statusHead||x.pr.head.sha,statuses:x.focused ? [x.focused] : []});
      if (route==='') return response({default_branch:'main'});
      throw Error('unexpected read '+route);
    };
    process.on('exit',()=>console.log('CALLS '+JSON.stringify(calls)));
    if(x.mode==='--watch-gate') globalThis.setTimeout=(fn,ms)=>{ if(ms!==60000) throw Error('bad interval'); fn(); };
    process.argv[2]=x.mode || '--reconcile-ready';
    await import(pathToFileURL(process.argv[1]));
  `;
  const result=spawnSync(process.execPath,['--input-type=module','-e',worker,script],{
    encoding:'utf8',input:JSON.stringify(input),env:{
      GITHUB_REPOSITORY:repo,GITHUB_REF:'refs/heads/main',GITHUB_EVENT_NAME:'schedule',
      GITHUB_TOKEN:'offline',CI_BOT_TOKEN:'offline',...env,
    }
  });
  const calls=JSON.parse(result.stdout.split('\n').find(l=>l.startsWith('CALLS ')).slice(6));
  return {calls,writes:calls.filter(([method])=>method!=='GET'),status:result.status,error:result.stderr};
}

test('recovery is trusted main only, bounded and read-only apart from the existing squash credential',()=>{
  const wf=readFileSync(new URL('../../../.github/workflows/review-merge.yml',import.meta.url),'utf8');
  assert.match(wf,/schedule:\n    - cron: '7,17,27,37,47,57 \* \* \* \*'/);
  assert.doesNotMatch(wf,/^  push:|github\.event_name [!=]= 'push'/m);
  const job=wf.split('  reconcile-ready:\n')[1].split('\n  review-merge:')[0];
  assert.match(job,/github\.event_name == 'schedule'/);
  assert.match(job,/github\.ref == 'refs\/heads\/main'/);
  assert.match(job,/ref: \$\{\{ github.event.repository.default_branch \}\}/);
  assert.match(job,/persist-credentials: false/);
  assert.match(job,/run: node scripts\/ci\/approve.mjs --reconcile-ready/);
  assert.match(job,/actions: read/);
  assert.doesNotMatch(job,/pull_request\.head|: write|workflow_dispatch/);
});

test('already-green Ready recovers after an earlier skipped pr-gate and binds one squash to that exact SHA',()=>{
  const rejected=probe({},{GITHUB_EVENT_NAME:'push'});
  assert.notEqual(rejected.status,0);
  assert.deepEqual(rejected.calls,[]);
  const out=probe({},{GITHUB_EVENT_NAME:'schedule'});
  assert.equal(out.status,0,out.error);
  assert.equal(out.writes.length,1,JSON.stringify(out));
  const [[method,path,payload]]=out.writes;
  assert.equal(method,'PUT');assert.equal(path,'/pulls/132/merge');
  assert.equal(payload.sha,head);assert.equal(payload.merge_method,'squash');
  assert.match(payload.commit_message,/Task: B55\nAgent: chat-2#k7q3\nApproved by: no review \(integration branch: gate and three focused runs passed\)/);
  assert.equal(out.calls.filter(([,p])=>p==='/pulls/132').length,2);
});

test('probe has a single bounded base-filtered page and deterministic rotation over sorted eligible numbers',()=>{
  const many=[{...pr,number:999},pr,...Array.from({length:98},(_,i)=>({...pr,number:i+1,draft:true}))];
  const out=probe({list:many});
  assert.equal(out.status,0,out.error);
  assert.equal(out.writes.length,1);
  const lists=out.calls.filter(([,p])=>p.startsWith('/pulls?'));
  assert.equal(lists.length,1);
  const query=new URLSearchParams(lists[0][1].split('?')[1]);
  assert.equal(query.get('base'),base);
  assert.equal(query.get('state'),'open');
  assert.equal(query.get('per_page'),'100');
  assert.equal(query.get('page'),'1');
  assert.equal(probe({list:[...many,pr]}).writes.length,0);
  assert.equal(probe({list:[]}).calls.length,1);
  assert.equal(probe({list:[pr,{...pr,number:101}],now:600000}).writes.length,1);
  const bounded=probe({maxPage:true});
  assert.equal(bounded.calls.filter(([,p])=>p.includes('/comments?')).length,30);
  assert.deepEqual(bounded.writes,[]);
});

test('foreign, main, stacked, integration, stale and malformed candidates never reach a write',()=>{
  for(const delta of [
    {head:{...pr.head,repo:{full_name:'foreign/fork'}}},{head:{...pr.head,ref:'main'}},
    {head:{...pr.head,ref:'integration/lemma-browser'}},{head:{...pr.head,ref:'rules/unsafe'}},
    {head:{...pr.head,ref:'task/../../main'}},{head:{...pr.head,sha:'bogus'}},{head:{...pr.head,sha:other}},
    {base:{...pr.base,repo:{full_name:'foreign/fork'}}},{base:{...pr.base,ref:'main'}},
    {base:{...pr.base,ref:'task/B54'}},{base:{...pr.base,ref:'integration/other'}},
    {state:'closed'},{draft:true},{labels:[]},{labels:[{name:'hold'},{name:'ready'}]},
  ]){
    const out=probe({list:[{...pr,...delta}]});
    assert.equal(out.status,0,out.error);
    assert.equal(out.calls.length,1,JSON.stringify(delta));
    assert.deepEqual(out.writes,[]);
  }
  for(const change of [
    {list:[{...pr,head:{...pr.head,sha:other}}]},
    {last:{...pr,head:{...pr.head,sha:other}}},
    {last:{...pr,base:{...pr.base,sha:head}}},
    {last:{...pr,labels:[{name:'hold'},{name:'ready'}]}},
    {last:{...pr,base:{...pr.base,ref:'main'}}},
    {last:{...pr,body:'changed'}},
  ]) assert.deepEqual(probe(change).writes,[]);
});

test('no Ready signal, no valid focus, missing checks or blocked board never write feedback, statuses or dispatches',()=>{
  for(const change of [
    {comments:[]},{ready:{...ready,author_association:'NONE'}},{ready:{...ready,updated_at:'2026-12-19T09:53:00Z'}},
    {ready:{...ready,body:ready.body.replace(head,other)}},
    {comments:[ready,{...ready,id:8,body:`Rework\nOrder: R-B55-eeeeeee-1 · Head: ${head} · Agent: codex-R-B55-eeeeeee-1\nFix`}]},
    {board:{}},{focused:null},{focused:{...fixture.focused,description:'2 of 3 passed (attempt 1)'}},
    {focused:{...fixture.focused,state:'pending'}},{checks:[]},{checks:[fixture.checks[0],fixture.checks[2]]},
    {checks:[fixture.checks[1]]},{checks:[fixture.checks[0],{...fixture.checks[1],status:'in_progress'}]},
    {pr:{...pr,body:'Task: B55 · Agent: chat-2#k7q3'}},
  ]){
    const out=probe(change);
    assert.equal(out.status,0,out.error);
    assert.deepEqual(out.writes,[],JSON.stringify(change));
  }
  for(const env of [{GITHUB_REF:'refs/heads/task/B55'},{GITHUB_EVENT_NAME:'pull_request_target'},
    {GITHUB_REPOSITORY:'foreign/lemma-browser'},{CI_BOT_TOKEN:''}]) assert.deepEqual(probe({},env).writes,[]);
  const raced=probe({mergeStatus:409});
  assert.deepEqual(raced.writes.map(([method,path])=>[method,path]),[['PUT','/pulls/132/merge']]);
});


test('automatic recovery rejects ambiguous or stale task, check and focused evidence',()=>{
  const task=fixture.board.B55, latest=fixture.checks[1], gates=fixture.checks;
  for(const change of [
    {ready:{...ready,updated_at:null}},{ready:{...ready,created_at:'bad',updated_at:'bad'}},
    {board:{B55:{...task,done:true}}},{board:{B55:{...task,pr:333}}},
    {pr:{...pr,body:pr.body.replace('Task: B55','Task: B56')}},{pr:{...pr,body:pr.body.split('\n').at(-1)}},
    {pr:{...pr,body:pr.body+'\nFocused tests: Other'}},
    {statusHead:other},
    ...['3 of 4 passed (attempt 1)','4 of 4 passed (attempt 1)','3 of 3 passed (attempt 1) then failed','3 of 3 passed (attempt 3)']
      .map(description=>({focused:{...fixture.focused,description}})),
    {checks:[gates[0],{...latest,head_sha:other}]},{checks:[gates[0],{...latest,app:{slug:'foreign'}}]},
    {checks:[...gates,{...latest,started_at:null,status:'queued'}]},
    {checks:[...gates,{...latest,conclusion:'failure'}]},
  ]){
    const out=probe(change);
    assert.equal(out.status,0,out.error);
    assert.deepEqual(out.writes,[],JSON.stringify(change));
  }
  assert.equal(probe(serial(true)).writes.length,1);
});

test('schedule requires the live selection and all three hosted receipts before an exact-head squash',()=>{
  const hash=x=>createHash('sha256').update(x).digest('hex');
  const tests='org.lemma.browser.sample.SiteActivityTest', digest=hash(tests);
  const key=hash(JSON.stringify([132,head,'Focused tests: '+tests,tests]));
  const rows=[], runs={}, bot={login:'github-actions[bot]'};
  const url=id=>`https://github.com/${repo}/actions/runs/${id}`;
  const add=(context,state,description,id)=>rows.unshift({
    context,state,description,target_url:url(id),creator:bot,id:rows.length+1,
  });
  add('e2e-focused','pending',`parallel 132 55 ${key}`,55);
  for (const n of [1,2,3]) {
    const context=`e2e-focused/132/55/${n}`,id=100+n;
    add(context,'pending','requested '+digest,55);
    add(context,'pending','running 1 '+digest,id);
    add(context,'success','passed 1 '+digest,id);
    runs[id]={id,actor:bot,triggering_actor:bot,run_attempt:1,event:'workflow_dispatch',head_branch:'main',
      status:'completed',conclusion:'success',repository:{id:1479538172,full_name:repo},workflow_id:440950951,
      path:'.github/workflows/full-e2e.yml',display_title:`focus-132-${head}-p${n}.55.1`};
  }
  add('e2e-focused','success','3 of 3 passed (attempt 1)',103);
  const active={rows,runs,focused:rows[0]};
  const pass=probe(active);
  assert.equal(pass.status,0,pass.error);
  assert.equal(pass.calls.filter(([m,p])=>m==='GET'&&p.startsWith('/actions/runs/')).length,6);
  assert.deepEqual(pass.writes.map(([m,p,data])=>[m,p,data.sha]),[['PUT','/pulls/132/merge',head]]);
  for (const change of [
    {pr:{...pr,body:pr.body+' '}},{focused:{...rows[0],id:0}},{focused:{...rows[0],target_url:url(102)}},
    {late:rows.slice(0,-1)}, {rows:rows.slice(0,-1)},{rows:rows.filter(row=>row.target_url!==url(101))},
    {runs:{...runs,102:{...runs[102],run_attempt:2}}},{runs:{...runs,102:{...runs[102],status:'queued'}}},
    {rows:[...rows,{id:21,context:'e2e-focused/132/55/2',creator:bot,state:'failure',target_url:url(102)}]},
  ]) {
    const rejected=probe({...active,...change});
    assert.equal(rejected.status,0,rejected.error);
    assert.deepEqual(rejected.writes,[]);
  }
});

const nativeRepo={id:1479538172,full_name:repo};
const task={...pr,head:{...pr.head,repo:nativeRepo},base:{...pr.base,repo:nativeRepo}};
const botActor={id:41898282,login:'github-actions[bot]'};
const gate={id:50491192772,workflow_id:440848897,path:'.github/workflows/pr-gate.yml',
  head_sha:head,head_branch:task.head.ref,actor:botActor,triggering_actor:botActor,
  event:'workflow_dispatch',repository:nativeRepo,head_repository:nativeRepo,run_attempt:1,
  status:'completed',conclusion:'success'};
const gateEnv={GITHUB_ACTOR:botActor.login,GITHUB_EVENT_NAME:'workflow_dispatch',GITHUB_RUN_ATTEMPT:'1',
  PR_NUMBER:'132',GATE_RUN:String(gate.id),GATE_HEAD:head};
const completion=(change={},env={})=>probe({pr:task,last:task,gate,mode:'--completed-gate',...change},{...gateEnv,...env});

test('focused completion uses the strict Ready decision on the exact task head and never launches tests',t=>{
  const dir=mkdtempSync(join(tmpdir(),'focus-completion-'));
  t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const event=join(dir,'event.json');
  const payload={repository:{...nativeRepo,default_branch:'main'},sender:botActor,inputs:{pr:'132',focus_head:head}};
  const wake=(change={},env={},data={})=>{
    writeFileSync(event,JSON.stringify({...payload,...data}));
    return probe({pr:task,last:task,mode:'--completion-recheck',...change},{
      GITHUB_ACTOR:botActor.login,GITHUB_EVENT_NAME:'workflow_dispatch',GITHUB_RUN_ATTEMPT:'1',
      PR_NUMBER:'132',FOCUS_HEAD:head,GITHUB_EVENT_PATH:event,...env});
  };
  const ok=wake();
  assert.equal(ok.status,0,ok.error);
  assert.deepEqual(ok.writes.map(([m,p,d])=>[m,p,d.sha]),[['PUT','/pulls/132/merge',head]]);
  assert.equal(ok.calls.filter(([,p])=>p.startsWith('/pulls?')).length,0);
  for(const change of [{comments:[]},{focused:null},{checks:[green]},{rows:[]},{board:{}},
      {pr:{...task,head:{...task.head,sha:other}}},{last:{...task,labels:[{name:'hold'}]}},
      {last:{...task,body:task.body+' '}},{last:{...task,head:{...task.head,sha:other}}}]) {
    const out=wake(change);
    assert.equal(out.status,0,out.error);
    assert.deepEqual(out.writes,[]);
  }
  for(const env of [{GITHUB_ACTOR:'other'},{GITHUB_REF:'refs/heads/task/other'},{GITHUB_RUN_ATTEMPT:'2'},
      {GITHUB_EVENT_NAME:'pull_request'},{PR_NUMBER:'133'},{FOCUS_HEAD:other},{CI_BOT_TOKEN:''}]) {
    assert.deepEqual(wake({},env).calls,[]);
  }
  for(const data of [{sender:{...botActor,id:1}},{repository:{...nativeRepo,default_branch:'other'}},
      {inputs:{...payload.inputs,gate_run:'55'}}]) assert.deepEqual(wake({},{},data).calls,[]);

  const rules={merged:true,title:'rules: recheck after focused success',base:{repo:nativeRepo,ref:'main'},
    head:{repo:nativeRepo,ref:'rules/focused-completion'}};
  const landed=(delta={},action='closed')=>wake({},{GITHUB_EVENT_NAME:'pull_request_target',GITHUB_ACTOR:'owner',
    PR_NUMBER:'',FOCUS_HEAD:''},{action,pull_request:{...rules,...delta},inputs:undefined,sender:undefined});
  const recovery=landed();
  assert.equal(recovery.status,0,recovery.error);
  assert.equal(recovery.calls.filter(([,p])=>p.startsWith('/pulls?')).length,1);
  assert.deepEqual(recovery.writes.map(([m,p,d])=>[m,p,d.sha]),[['PUT','/pulls/132/merge',head]]);
  assert.deepEqual(landed({},'labeled').calls,[]);
  for(const delta of [{merged:false},{title:'B55 task'},{base:{...rules.base,ref:base}},
      {head:{...rules.head,ref:'task/other'}},{head:{...rules.head,repo:{full_name:'foreign/fork'}}}]) {
    assert.deepEqual(landed(delta).calls,[]);
  }
});

test('only trusted completion events select the read-only recheck job',()=>{
  const wf=readFileSync(new URL('../../../.github/workflows/review-merge.yml',import.meta.url),'utf8');
  const job=wf.split('  completion-recheck:\n')[1].split('  gate-completion:\n')[0];
  assert.match(job,/github\.ref == 'refs\/heads\/main'/);
  assert.match(job,/github\.actor == 'github-actions\[bot\]'/);
  assert.match(job,/github\.event\.pull_request\.merged/);
  assert.match(job,/persist-credentials: false/);
  assert.match(job,/node scripts\/ci\/approve.mjs --completion-recheck/);
  assert.doesNotMatch(job,/: write|ref: .*pull_request/);
  assert.match(wf,/!inputs.gate_run && !inputs.gate_head && !inputs.focus_head/);
  assert.match(wf,/inputs.gate_run && inputs.gate_head && !inputs.focus_head/);
});

test('real ready-label shell sends the returned gate ID and exact head to trusted main only',()=>{
  const source=readFileSync(new URL('../../../.github/workflows/ready-label.yml',import.meta.url),'utf8');
  const shell=source.split('        run: |\n').at(-1).split('\n').map(x=>x.slice(10)).join('\n');
  const run=env=>spawnSync('bash',['-eo','pipefail','-c',
    'gh() { echo "$*" >&2; if [[ $* == *pr-gate.yml* ]]; then echo "$RUN_ID"; fi; }\n'+shell],
    {encoding:'utf8',env:{GITHUB_REPOSITORY:repo,PR:'132',HEAD_REF:task.head.ref,HEAD_SHA:head,
      BASE_REF:base,RUN_ID:String(gate.id),...env}});
  const actual=run({});
  assert.equal(actual.status,0,actual.stderr);
  const [one,two,...extra]=actual.stderr.trim().split('\n');
  assert.match(one,/X-GitHub-Api-Version: 2026-03-10 .*pr-gate.yml.*--jq .workflow_run_id/);
  assert.match(two,/review-merge.yml.*ref=main.*inputs\[pr\]=132.*inputs\[gate_run\]=50491192772/);
  assert.ok(two.endsWith('inputs[gate_head]='+head));
  assert.deepEqual(extra,[]);
  for(const env of [{HEAD_SHA:'stale'},{RUN_ID:'null'},{RUN_ID:'no;echo wrong'},{BASE_REF:'main'},{HEAD_REF:'rules/example'}]){
    assert.doesNotMatch(run(env).stderr,/review-merge.yml/);
  }
  const workflow=readFileSync(new URL('../../../.github/workflows/review-merge.yml',import.meta.url),'utf8');
  const watch=workflow.split('  gate-completion:\n')[1].split('  reconcile-ready:')[0];
  assert.match(watch,/github.actor == 'github-actions\[bot\]'/);
  assert.match(watch,/github.ref == 'refs\/heads\/main'/);
  assert.match(watch,/ref: .*github.sha/);
  assert.match(watch,/watch-gate[\s\S]*steps.watch.outputs.green == 'true'[\s\S]*CI_BOT_TOKEN[\s\S]*completed-gate/);
  assert.doesNotMatch(watch.split('steps.watch.outputs.green')[0],/CI_BOT_TOKEN|pull_request.head/);
  assert.deepEqual(watch.match(/[a-z-]+: write/g),['actions: write']);
  assert.match(workflow,/format\('gate-\{0\}', inputs.gate_run\)/);
  assert.match(workflow,/cancel-in-progress: .*&& !inputs.gate_run/);
  assert.match(workflow,/== 'workflow_dispatch' && !inputs.gate_run && !inputs.gate_head/);
});

test('the real watcher waits through a 17-minute gate and hands a still-running gate over exactly once', t=>{
  const tmp=mkdtempSync(join(tmpdir(),'gate-follow-'));
  t.after(()=>rmSync(tmp,{recursive:true,force:true}));
  const watch=busy=>completion({mode:'--watch-gate',busy},{GITHUB_OUTPUT:join(tmp,String(busy)),CI_BOT_TOKEN:''});
  const completed=watch(17);
  assert.equal(completed.status,0,completed.error);
  assert.deepEqual(completed.writes,[]);
  assert.equal(completed.calls.filter(([,p])=>p.includes('/actions/runs/')).length,18);
  assert.equal(readFileSync(join(tmp,'17'),'utf8'),'green=true\n');
  const slow=watch(45);
  assert.equal(slow.status,0,slow.error);
  assert.equal(slow.calls.filter(([,p])=>p.includes('/actions/runs/')).length,41);
  assert.equal(slow.calls.filter(([,p])=>p==='/pulls/132').length,9);
  assert.deepEqual(slow.writes,[['POST','/actions/workflows/review-merge.yml/dispatches',
    {ref:'main',inputs:{pr:'132',gate_run:'50491192772',gate_head:head}}]]);
  assert.throws(()=>readFileSync(join(tmp,'45')));
  assert.equal(watch(5).status,0);
  assert.equal(readFileSync(join(tmp,'5'),'utf8'),'green=true\n');
});

test('a gate wake only reuses the strict current Ready decision, without extra comments or dispatches',()=>{
  const ok=completion();
  assert.equal(ok.status,0,ok.error);
  assert.deepEqual(ok.writes.map(([m,p,d])=>[m,p,d.sha]),[['PUT','/pulls/132/merge',head]]);
  for (const change of [
    {comments:[]}, {focused:null}, {checks:[green]}, {last:{...task,labels:[{name:'hold'}]}},
    {pr:{...task,state:'closed'}}, {pr:{...task,head:{...task.head,sha:other}}},
    {pr:{...task,base:{...task.base,ref:'main'}}},
    {checks:[{...green,name:'gate'},{...green,name:'pr-gate',conclusion:'skipped'}]},
    {board:{B55:{...fixture.board.B55,done:true}}},
  ]) {
    const out=completion(change);
    assert.equal(out.status,0,out.error);
    assert.deepEqual(out.writes,[]);
  }
});

test('late, foreign, ambiguous and non-green completions cannot acquire a merge',()=>{
  for (const change of [
    {id:gate.id-1}, {workflow_id:1}, {path:'.github/workflows/full-e2e.yml'}, {event:'pull_request'},
    {head_sha:other}, {head_branch:'task/other'}, {run_attempt:2}, {actor:{...botActor,id:1}},
    {triggering_actor:{...botActor,login:'other'}}, {head_repository:{...nativeRepo,id:1}},
    {repository:{...nativeRepo,full_name:'someone/else'}}, {status:'queued',conclusion:null},
    {conclusion:'skipped'}, {conclusion:'failure'}, {conclusion:'cancelled'},
  ]) {
    const out=completion({gate:{...gate,...change}});
    assert.equal(out.status,0,out.error);
    assert.deepEqual(out.writes,[]);
  }
  for (const env of [{GITHUB_REF:'refs/heads/task/other'},{GITHUB_EVENT_NAME:'schedule'},
    {GITHUB_ACTOR:'other'},{GATE_RUN:'0'},{GATE_HEAD:'bad'},{PR_NUMBER:'132.2'},{GITHUB_RUN_ATTEMPT:'2'}]) {
    const out=completion({},env);
    assert.notEqual(out.status,0);
    assert.deepEqual(out.calls,[]);
  }
});
