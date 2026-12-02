import assert from 'node:assert/strict'
import {after,test} from 'node:test'
import {createServer} from 'vite'
import {fileURLToPath} from 'node:url'
const vite=await createServer({root:fileURLToPath(new URL('..',import.meta.url)),configFile:false,server:{middlewareMode:true,watch:null},appType:'custom'})
after(()=>vite.close())
const {displayScopeKey,saveDisplay,loadDisplay}=await vite.ssrLoadModule('/src/features/workspace/androidDisplayCache.ts')
const map=new Map();globalThis.sessionStorage={getItem:k=>map.get(k)??null,setItem:(k,v)=>{map.set(k,v);globalThis.sessionStorage[k]=v},removeItem:k=>{map.delete(k);delete globalThis.sessionStorage[k]}}
const scope={serverId:'server',accountKey:'account',localProjectId:'project',taskId:'task'}
test('cache key isolates server, account, Task and Release',()=>{
 const key=displayScopeKey(scope,'R1');for(const field of Object.keys(scope))assert.notEqual(displayScopeKey({...scope,[field]:'other'},'R1'),key)
 assert.notEqual(displayScopeKey(scope,'R2'),key)
})
test('local history preserves real exit/output but strips secrets and never provides authority',()=>{
 const key=displayScopeKey(scope,'R1');saveDisplay(key,{receipt:null,devices:null,selected:1,runs:[{id:1,operation:'Verify Release',status:'FAILED',started:'now',finished:'then',duration:34,exitCode:7,summary:'unsupported',code:'UNSUPPORTED_OPERATOR',output:'diagnostic\nAuthorization: Bearer secret-value',events:[]}]})
 const restored=loadDisplay(key);assert.equal(restored.runs[0].exitCode,7);assert.match(restored.runs[0].output,/REDACTED/);assert.doesNotMatch(restored.runs[0].output,/secret-value/);assert.equal(restored.receipt,null)
})
test('incomplete cached running record is unavailable after reload, not current execution',()=>{
 const key=displayScopeKey(scope,'R3');saveDisplay(key,{receipt:null,devices:null,selected:1,runs:[{id:1,operation:'Check ArtifactSet',status:'RUNNING',started:'now',summary:'pending',events:[]}]});assert.equal(loadDisplay(key).runs[0].status,'UNAVAILABLE')
})
test('only the newest 30 local operation records survive',()=>{
 const key=displayScopeKey(scope,'R4');saveDisplay(key,{receipt:null,devices:null,selected:39,runs:Array.from({length:40},(_,id)=>({id,operation:'Check Device',status:'SUCCEEDED',started:'now',summary:'read only',events:[]}))});assert.equal(loadDisplay(key).runs.length,30)
})
