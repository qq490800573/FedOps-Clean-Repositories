// Entire service is an isolated test fixture; never connects to H4 or Registry.
import {createServer} from '/mnt/e/MERL-ICML2024/FedOps-AgentStudio-android-artifacts/node_modules/vite/dist/node/index.js'
import config from '../../../docs/p7-h5-tooling/vite.config.mjs'
import {spawn} from 'node:child_process'
import assert from 'node:assert/strict'
const requests=[];let workflow=null,converted=false
const scope={serverId:'fixture',accountKey:'account-fixture',localProjectId:'local:fixture',taskId:'task-fixture'}
const conversion={runId:'conversion-fixture',kind:'generic-device-artifact-verify',status:'succeeded',output:'isolated converter fixture',exitCode:0}
function receipt(){return {schemaVersion:'1.0.0',...scope,checkedAt:new Date().toISOString(),status:'BLOCKED',target:{releaseId:converted?'release-r2':'release-r1',revision:converted?2:1,status:'published',modelVersionId:'model'},currentPublished:{releaseId:converted?'release-r2':'release-r1',revision:converted?2:1,status:'published'},currentPublishedReleaseId:converted?'release-r2':'release-r1',alreadyOwnerPublished:true,canPrepare:true,readinessVerified:false,reviewPolicy:'OWNER_MANAGED',conversionStatus:converted?'VERIFIED_LOCAL':'NOT_GENERATED',artifactStage:converted?'REVIEW_PENDING':'MISSING_MODEL_EXPORT',conversionRunId:converted?conversion.runId:null,snapshotDigest:converted?'snapshot':null,sourceIdentityDigest:converted?'source-r2':null,files:converted?[{path:'model.onnx',status:'verified',sha256:'a'.repeat(64),size:1}]:[],artifact:null,approval:null,deviceCertification:'not-certified',executionAuthorized:false,deliveryAuthorized:false,modelExport:converted?null:{classification:'MISSING_MODEL_EXPORT',errorCode:'MODEL_EXPORT_ACTUALLY_MISSING',message:'Source absent in fixture R1',requiredAction:'Verify workflow',missingFiles:['task-execution.json']},reasonCodes:[]}}
const server=await createServer({...config,configFile:false,cacheDir:'/mnt/e/MERL-ICML2024/FedOps-AgentStudio-main-compatible/docs/p7-h9-tooling/ui-cache',server:{host:'127.0.0.1',port:27664,strictPort:true},plugins:[...config.plugins,{name:'h9-fixture',configureServer(s){s.middlewares.use(async(req,res,next)=>{
 const path=new URL(req.url,'http://localhost').pathname
 if(path==='/h9'){res.setHeader('Content-Type','text/html');res.end(await s.transformIndexHtml('/h9','<html><div id="root"></div><script type="module" src="/tests/androidWorkflowH9Harness.tsx"></script></html>'));return}
 if(!path.startsWith('/api/'))return next()
 let raw='';for await(const chunk of req)raw+=chunk
 const body=raw?JSON.parse(raw):null;requests.push({path,method:req.method,body})
 const send=v=>{res.setHeader('Content-Type','application/json');res.end(JSON.stringify(v))}
 if(path.endsWith('/workflow')){
  if(req.method==='GET')return send(workflow)
  assert(body.confirmOperation)
  if(body.action==='start'){workflow??={workflowId:'workflow-fixture',version:1,base:{releaseId:'release-r1'},phase:'source',status:'running'};return send(workflow)}
  assert.equal(body.expectedVersion,workflow.version)
  if(body.action==='confirm-release'){
   assert.equal(body.sourceFingerprint,'new-fingerprint');assert.equal(body.makePublic,false);assert.equal(workflow.status,'awaiting-owner')
   workflow={...workflow,phase:'candidate',status:'running',version:workflow.version+1}
  }else if(workflow.phase==='source')workflow={...workflow,phase:'confirm-release',status:'awaiting-owner',version:workflow.version+1,review:{sourceFingerprint:'new-fingerprint',taskVisibility:'public',baseReleaseId:'release-r1',checkpointSha256:'checkpoint',target:'New Main Revision',files:[{path:'task-execution.json',beforeSha256:null,afterSha256:'new'}]}}
  else if(workflow.phase==='candidate')workflow={...workflow,phase:'publish',status:'running',version:workflow.version+1}
  else{converted=true;workflow={...workflow,phase:'conversion',status:'handoff',publishedReleaseId:'release-r2',conversion,version:workflow.version+1}}
  return send(workflow)
 }
 if(path.endsWith('/release-readiness'))return send(receipt())
 if(path.endsWith('/devices'))return send({schemaVersion:'1.0.0',serverId:'fixture',taskId:'task-fixture',items:[]})
 if(path.endsWith('/approval'))return send({runId:conversion.runId,sourceIdentityDigest:'source-r2',snapshot:{snapshotDigest:'snapshot',status:'pending-review'},reviewPolicy:'OWNER_MANAGED',registry:{status:'not-registered',reasonCodes:[],artifactSetId:null},deviceCertification:{status:'not-certified'}})
 if(path.includes('/runs/'))return send(conversion)
 if(path.endsWith('/runs'))return send({items:[]})
 send({items:[]})
 })}}]})
let chrome,socket;const pending=new Map();let seq=0;let answers=[];const dialogs=[];const errors=[]
const sleep=ms=>new Promise(r=>setTimeout(r,ms))
try{
 await server.listen()
 chrome=spawn('/home/shi/.cache/ms-playwright/chromium-1248/chrome-linux64/chrome',['--headless=new','--no-sandbox','--disable-dev-shm-usage','--disable-background-networking','--remote-debugging-port=27665','--user-data-dir=/tmp/fedops-h9-ui-'+Date.now(),'about:blank'],{stdio:'ignore'})
 let targets;for(let i=0;i<100;i++){try{targets=await(await fetch('http://127.0.0.1:27665/json/list')).json();break}catch{await sleep(100)}}
 if(!targets)throw Error('Chromium unavailable: verify LD_LIBRARY_PATH for test-only ALSA extraction')
 socket=new WebSocket(targets.find(x=>x.type==='page').webSocketDebuggerUrl);await new Promise((ok,bad)=>{socket.onopen=ok;socket.onerror=bad})
 const cdp=(method,params={})=>new Promise((resolve,reject)=>{const id=++seq;pending.set(id,{resolve,reject});socket.send(JSON.stringify({id,method,params}))})
 socket.onmessage=e=>{const v=JSON.parse(e.data);if(v.id){const p=pending.get(v.id);pending.delete(v.id);v.error?p.reject(v.error):p.resolve(v.result)}else if(v.method==='Page.javascriptDialogOpening'){dialogs.push(v.params.message);void cdp('Page.handleJavaScriptDialog',{accept:answers.shift()??false})}else if(v.method==='Runtime.exceptionThrown')errors.push(v.params.exceptionDetails.exception?.description??v.params.exceptionDetails.text)}
 const evaluate=async expression=>{const r=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});if(r.exceptionDetails)throw Error(r.exceptionDetails.text);return r.result.value}
 const wait=async expression=>{for(let i=0;i<120;i++){if(await evaluate(expression))return;await sleep(100)}throw Error('Timeout '+expression+'\n'+await evaluate('document.body.innerText')+'\n'+JSON.stringify(errors))}
 const click=()=>evaluate("[...document.querySelectorAll('button')].find(b=>b.textContent==='Verify Release').click()")
 const open=async(defaultRelease=false)=>{await cdp('Page.navigate',{url:'http://127.0.0.1:27664/h9'+(defaultRelease?'?default=1':'')});await wait("document.body.innerText.includes('Server confirmed')")}
 await cdp('Page.enable');await cdp('Runtime.enable');await open(true)
 assert.equal(await evaluate("document.querySelectorAll('.android-main-actions button').length"),4)
 assert.equal(requests.filter(r=>r.method==='POST').length,0);console.log('PASS four primary actions and GET hydration never writes')
 answers=[false];await click();await sleep(300);assert.equal(requests.filter(r=>r.method==='POST').length,0);console.log('PASS cancelled Verify intent does not start export or workflow')
 answers=[true,false];await click();await wait("document.body.innerText.includes('WORKFLOW_OWNER_CONFIRMATION_CANCELLED')")
 assert(!requests.some(r=>r.body?.action==='confirm-release'));assert.equal(workflow.phase,'confirm-release');console.log('PASS Source diff shown and cancelled Owner confirmation never submits/publishes')
 const before=requests.filter(r=>r.method==='POST').length;await open();await wait("document.body.innerText.includes('awaiting-owner')");assert.equal(requests.filter(r=>r.method==='POST').length,before);console.log('PASS refresh restores journal read-only, no blind write')
 answers=[true,true];await click();await wait("document.body.innerText.includes('Revision 2')");await wait("document.body.innerText.includes('Verified snapshot')")
 assert.equal(requests.filter(r=>r.body?.action==='confirm-release').length,1);assert(dialogs.some(x=>x.includes('new-fingerprint')&&x.includes('task-execution.json')))
 assert(!requests.some(r=>r.method==='POST'&&!r.path.endsWith('/workflow')));assert.equal(errors.length,0)
 console.log('PASS Owner-confirmed workflow hands off conversion and reads new R2 without leaving Android page; no ArtifactSet/Review/Authorization writes')
 const posts=requests.filter(r=>r.method==='POST').length;await open();await wait("document.body.innerText.includes('Revision 2')");assert.equal(requests.filter(r=>r.method==='POST').length,posts);console.log('PASS new Published Revision survives page refresh with original R1 selection context')
}finally{socket?.close();chrome?.kill();await server.close()}
