import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import ts from 'typescript'
const apiSource = await readFile(new URL('../src/api/workspace.ts',import.meta.url),'utf8')
const compiled = ts.transpileModule(apiSource.replace(/^\uFEFF/,'').replace(/^import .* from '\.\/http'\r?\n/gm,''),{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.ESNext}}).outputText
const {candidateSubmissionPresentation:present} = await import(`data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`)
const result = (outcome,availability='NONE') => ({releaseId:'release-r2',revision:2,status:'deprecated',candidateSubmission:{contractVersion:'1.0.0',outcome,created:outcome==='CREATED_READY',publishEligible:['CREATED_READY','REUSED_READY'].includes(outcome),reasonCodes:[],observedAt:'2026-11-13T00:00:00Z',currentPublished:{availability,release:availability==='AVAILABLE'?{releaseId:'release-r3',revision:3}:null,reasonCodes:[]}}})
for(const outcome of ['CREATED_READY','REUSED_READY','ALREADY_PUBLISHED','EXISTING_HISTORICAL','WITHDRAWN_HISTORY','UNAVAILABLE']){
 test(`Candidate presentation preserves ${outcome}`,()=>{
  const value=present(result(outcome));assert.equal(value.outcome,outcome)
  assert.equal(value.publishEligible,['CREATED_READY','REUSED_READY'].includes(outcome))
  if(outcome==='EXISTING_HISTORICAL'||outcome==='WITHDRAWN_HISTORY')assert.match(value.candidate,/not eligible/)
 })
}
test('historical R2 and Current Published R3 are separate observations',()=>{
 const value=present(result('EXISTING_HISTORICAL','AVAILABLE'));assert.match(value.candidate,/R2/);assert.match(value.published,/R3/);assert.ok(!value.publishEligible)
})
test('legacy, failed network and unknown-version responses never imply new Candidate or Published',()=>{
 for(const value of [null,{releaseId:'old',revision:2,status:'ready'},{...result('CREATED_READY'),candidateSubmission:{contractVersion:'2.0.0',outcome:'CREATED_READY'}}]){
  const view=present(value);assert.equal(view.outcome,'UNAVAILABLE');assert.equal(view.publishEligible,false);assert.match(view.published,/Unavailable/)
 }
})
test('known absent Published differs from unavailable readback',()=>{
 assert.match(present(result('REUSED_READY')).published,/No Current/)
 assert.match(present(result('UNAVAILABLE','UNAVAILABLE')).published,/Unavailable/)
})
test('old succeeded Runs cannot replay a Candidate notification; failed submission is not a success',async()=>{
 const screen=await readFile(new URL('../src/features/workspace/WorkspaceScreen.tsx',import.meta.url),'utf8')
 // Execute the actual completed-Run effect with captured React dependencies.
 const start=screen.indexOf("    const completed = runs.filter(run => (run.status === 'succeeded'")
 const end=screen.indexOf('\n  }, [runs])',start);assert.ok(start>0&&end>start)
 const effect=new Function('runs','completedRef','pendingCandidateRunIdsRef','candidateSubmissionPresentation','setCandidateObservation','setReleaseMessage','onSucceeded',screen.slice(start,end))
 const completed={current:new Set()},pending={current:new Set(['fresh'])};const notices=[]
 const run=(runId,status='succeeded')=>({runId,status,kind:'release-candidate',result:result('EXISTING_HISTORICAL')})
 effect([run('history'),run('fresh')],completed,pending,present,()=>{},x=>notices.push(x),undefined)
 assert.equal(notices.length,1);assert.match(notices[0],/Historical/);assert.equal(pending.current.size,0)
 effect([run('history'),run('fresh')],completed,pending,present,()=>{},x=>notices.push(x),undefined);assert.equal(notices.length,1)
 pending.current.add('failed');effect([run('failed','failed')],completed,pending,present,()=>{},x=>notices.push(x),()=>assert.fail('failed Run cannot trigger onSucceeded'))
 assert.match(notices[1],/outcome unavailable/)
})
