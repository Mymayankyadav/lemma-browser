// SPDX-License-Identifier: MPL-2.0
// Exercise the production entry point with all HTTP intercepted in a child process.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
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
const fixture = {
  pr, ready, board:{B55:{repo:'lemma-browser',lock:true,done:false,pr:null}},
  checks:[{...green,name:'gate'}, {...green,name:'pr-gate'},
    {...green,name:'pr-gate',conclusion:'skipped',started_at:'2026-12-19T09:13:28Z'}],
  focused:{context:'e2e-focused',state:'success',description:'3 of 3 passed (attempt 1)'},
};
const script = fileURLToPath(new URL('../approve.mjs',import.meta.url));
function probe(change={}, env={}) {
  const input = {...fixture,...change};
  const worker = String.raw`
    import fs from 'node:fs';
    import {pathToFileURL} from 'node:url';
    const x=JSON.parse(fs.readFileSync(0,'utf8')), calls=[];
    let reads=0;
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
      if (route.endsWith('/status')) return response({sha:x.statusHead||x.pr.head.sha,statuses:x.focused ? [x.focused] : []});
      if (route==='') return response({default_branch:'main'});
      throw Error('unexpected read '+route);
    };
    process.on('exit',()=>console.log('CALLS '+JSON.stringify(calls)));
    process.argv[2]='--reconcile-ready';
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
  assert.match(wf,/push:\n    branches: \[main\]\n    paths: \['\.github\/workflows\/review-merge.yml', 'scripts\/ci\/approve.mjs'\]/);
  const job=wf.split('  reconcile-ready:\n')[1].split('\n  review-merge:')[0];
  assert.match(job,/github\.event_name == 'schedule'/);
  assert.match(job,/github\.event_name == 'push'/);
  assert.match(job,/github\.ref == 'refs\/heads\/main'/);
  assert.match(job,/ref: \$\{\{ github.event.repository.default_branch \}\}/);
  assert.match(job,/persist-credentials: false/);
  assert.match(job,/run: node scripts\/ci\/approve.mjs --reconcile-ready/);
  assert.doesNotMatch(job,/pull_request\.head|: write|actions:|workflow_dispatch/);
});

test('already-green Ready recovers after an earlier skipped pr-gate and binds one squash to that exact SHA',()=>{
  for(const event of ['push','schedule']){
    const out=probe({},{GITHUB_EVENT_NAME:event});
    assert.equal(out.status,0,out.error);
    assert.equal(out.writes.length,1,JSON.stringify(out));
    const [[method,path,payload]]=out.writes;
    assert.equal(method,'PUT');assert.equal(path,'/pulls/132/merge');
    assert.equal(payload.sha,head);assert.equal(payload.merge_method,'squash');
    assert.match(payload.commit_message,/Task: B55\nAgent: chat-2#k7q3\nApproved by: no review \(integration branch: gate and three focused runs passed\)/);
    assert.equal(out.calls.filter(([,p])=>p==='/pulls/132').length,2);
  }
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
  assert.equal(probe({focused:{...fixture.focused,description:'3 of 3 passed (attempt 2)'}}).writes.length,1);
});
