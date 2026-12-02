// Isolated browser/API fixtures; never connects to H4 or performs business writes.
import {createServer} from '/mnt/e/MERL-ICML2024/FedOps-AgentStudio-android-artifacts/node_modules/vite/dist/node/index.js'
import base from '../../../docs/p7-h5-tooling/vite.config.mjs'
import {spawn} from 'node:child_process'
import assert from 'node:assert/strict'
const requests=[];let mode='normal';let complete=false
const server=await createServer({...base,configFile:false,cacheDir:'/mnt/e/MERL-ICML2024/FedOps-AgentStudio-main-compatible/docs/p7-h8-tooling/browser-cache',server:{host:'127.0.0.1',port:27660,strictPort:true},plugins:[...base.plugins,{name:'h8-isolated-fixtures',configureServer(s){s.middlewares.use(async(req,res,next)=>{
 const path=new URL(req.url,'http://localhost').pathname
 if(path==='/h8'){res.setHeader('Content-Type','text/html');res.end('<html><div id="root"></div><script type="module" src="/tests/ownerSourceExportHarness.tsx"></script></html>');return}
 if(!path.startsWith('/api/'))return next()
 let raw='';for await(const chunk of req)raw+=chunk
 requests.push({path,method:req.method,body:raw?JSON.parse(raw):null})
 const send=(v,status=200)=>{res.statusCode=status;res.setHeader('Content-Type','application/json');res.end(JSON.stringify(v))}
 const project=path.includes('second')?'second':'first'
 const binding={serverId:'fixture',accountKey:'fixture',taskId:project,releaseId:'release-'+project,revision:1,modelVersionId:'model-'+project,checkpointSha256:project,parameterSignatureFingerprint:'parameter-'+project,sourceFingerprint:'source-'+project,bundleSha256:'bundle-'+project,manifestSha256:'manifest-'+project}
 const run={runId:'export-'+project,kind:'android-source-export',localProjectId:'local:'+project,status:complete?'succeeded':'running',output:'isolated fixture',result:complete?{status:'CANDIDATE_AUTHORED',capability:{code:'CONVERSION_VERIFICATION_REQUIRED'},nextAction:'Run Release Readiness, Submit Candidate, Owner Publish'}:null}
 if(path.endsWith('/target'))return send({binding,localMatch:mode!=='mismatch',prepared:complete,publishedExport:false,reasonCodes:mode==='mismatch'?['SOURCE_EXPORT_LOCAL_CHECKPOINT_MISMATCH']:[]})
 if(req.method==='POST'){if(mode==='reject')return send({detail:'SOURCE_EXPORT_TARGET_CHANGED'},409);return send(run,202)}
 if(path.endsWith('/runs'))return send({items:complete?[run]:[]})
 if(path.includes('/runs/')){complete=true;return send({...run,status:'succeeded',result:{status:'CANDIDATE_AUTHORED',capability:{code:'CONVERSION_VERIFICATION_REQUIRED'},nextAction:'Run Release Readiness, Submit Candidate, Owner Publish'}})}
 send({detail:'Unexpected fixture call'},404)
 })}}]})
let chrome,socket;const queue=new Map();let seq=0
const sleep=ms=>new Promise(r=>setTimeout(r,ms))
try{
 await server.listen()
 chrome=spawn('/home/shi/.cache/ms-playwright/chromium-1248/chrome-linux64/chrome',['--headless=new','--no-sandbox','--disable-dev-shm-usage','--disable-background-networking','--remote-debugging-port=27661','--user-data-dir=/tmp/fedops-h8-isolated-browser','about:blank'],{stdio:'ignore'})
 let targets;for(let i=0;i<100;i++){try{targets=await(await fetch('http://127.0.0.1:27661/json/list')).json();break}catch{await sleep(100)}}
 socket=new WebSocket(targets.find(t=>t.type==='page').webSocketDebuggerUrl)
 await new Promise((ok,bad)=>{socket.onopen=ok;socket.onerror=bad})
 socket.onmessage=e=>{const v=JSON.parse(e.data);if(v.id){const q=queue.get(v.id);queue.delete(v.id);v.error?q.reject(v.error):q.resolve(v.result)}}
 const cdp=(method,params={})=>new Promise((resolve,reject)=>{const id=++seq;queue.set(id,{resolve,reject});socket.send(JSON.stringify({id,method,params}))})
 const evaluate=async expression=>{const v=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});if(v.exceptionDetails)throw Error(v.exceptionDetails.text);return v.result.value}
 const wait=async expression=>{for(let i=0;i<100;i++){if(await evaluate(expression))return;await sleep(100)}throw Error('Timeout: '+expression+'\n'+await evaluate('document.body.innerText'))}
 const click=text=>evaluate(`(()=>{const b=[...document.querySelectorAll('button')].find(b=>b.textContent===${JSON.stringify(text)});if(!b||b.disabled)throw Error('disabled button');b.click()})()`)
 const open=async()=>{await cdp('Page.navigate',{url:'http://127.0.0.1:27660/h8'});await wait('document.body.innerText.includes("Revision 1")')}
 await open();assert.equal(requests.filter(r=>r.method==='POST').length,0);assert(await evaluate('document.querySelectorAll("button")[1].disabled'));console.log('PASS no automatic export; confirmation required')
 await evaluate('document.querySelector("input").click()');await click('Export Android Source');await wait('document.body.innerText.includes("Local Source authored")')
 const posts=requests.filter(r=>r.method==='POST');assert.equal(posts.length,1);assert.equal(posts[0].body.confirmExport,true);assert.equal(posts[0].body.binding.releaseId,'release-first');assert(await evaluate('document.body.innerText.includes("Original R1 is unchanged")'));console.log('PASS exact identity POST, polling, authored != Published/Converted; no auto publish')
 complete=false;mode='mismatch';await click('Switch Task');await wait('document.body.innerText.includes("SOURCE_EXPORT_LOCAL_CHECKPOINT_MISMATCH")');assert(await evaluate('document.querySelector("input").disabled'));assert.equal(requests.filter(r=>r.method==='POST').length,1);console.log('PASS new Task clears prior identity and mismatch cannot export')
 mode='reject';await open();await evaluate('document.querySelector("input").click()');await click('Export Android Source');await wait('document.body.innerText.includes("SOURCE_EXPORT_TARGET_CHANGED")');assert(await evaluate('document.body.innerText.includes("Request outcome is unconfirmed")'));await sleep(1200);assert.equal(requests.filter(r=>r.method==='POST').length,2);assert(await evaluate('document.querySelector("input").disabled'));console.log('PASS rejected write not automatically retried; refresh required')
 assert(requests.every(r=>r.path.includes('/source-export')));console.log('PASS no Conversion/Review/Publish/Authorization endpoint called')
}finally{socket?.close();chrome?.kill();await server.close()}
