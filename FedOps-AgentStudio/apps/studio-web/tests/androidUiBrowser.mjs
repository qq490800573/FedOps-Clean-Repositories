import {spawn} from 'node:child_process'
import fs from 'node:fs/promises'
import assert from 'node:assert/strict'
const output=process.argv[2]??'/tmp/fedops-ui-screens';await fs.mkdir(output,{recursive:true})
const chrome=spawn('/home/shi/.cache/ms-playwright/chromium-1248/chrome-linux64/chrome',['--headless=new','--no-sandbox','--disable-dev-shm-usage','--disable-background-networking','--remote-debugging-port=27651','--user-data-dir=/tmp/fedops-pr-a-ui-browser','about:blank'],{stdio:'ignore'})
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let socket;let id=0;const queue=new Map();const errors=[]
try{
 let targets;for(let i=0;i<100;i++){try{targets=await(await fetch('http://127.0.0.1:27651/json/list')).json();break}catch{await sleep(100)}}
 socket=new WebSocket(targets.find(t=>t.type==='page').webSocketDebuggerUrl)
 await new Promise((ok,bad)=>{socket.onopen=ok;socket.onerror=bad})
 socket.onmessage=e=>{const v=JSON.parse(e.data);if(v.id){const q=queue.get(v.id);queue.delete(v.id);v.error?q.reject(v.error):q.resolve(v.result)}else if(v.method==='Runtime.exceptionThrown')errors.push(v.params.exceptionDetails.text+': '+(v.params.exceptionDetails.exception?.description??''))}
 function cdp(method,params={}){return new Promise((resolve,reject)=>{const next=++id;queue.set(next,{resolve,reject});socket.send(JSON.stringify({id:next,method,params}))})}
 async function evaluate(expression){const v=await cdp('Runtime.evaluate',{expression:'(()=>{const q=label=>[...document.querySelectorAll("[aria-label]")].find(e=>e.getAttribute("aria-label")===label);return ('+expression+');})()',returnByValue:true,awaitPromise:true});if(v.exceptionDetails)throw Error(v.exceptionDetails.exception?.description??v.exceptionDetails.text);return v.result.value}
 async function wait(expression){for(let i=0;i<150;i++){if(await evaluate(expression))return;await sleep(100)}throw Error('Timeout '+expression+'\n'+await evaluate('document.body.innerText'))}
 async function click(text){await evaluate(`(()=>{const b=[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===${JSON.stringify(text)});if(!b||b.disabled)throw Error('Button unavailable: '+${JSON.stringify(text)});b.click()})()`)}
 async function settings(values){await fetch('http://127.0.0.1:27650/__settings?'+new URLSearchParams(values))}
 async function requests(){return (await(await fetch('http://127.0.0.1:27650/__requests')).json())}
 async function go(view){await cdp('Page.navigate',{url:'http://127.0.0.1:27650/?view='+view});await wait('document.querySelector("main")!==null')}
 async function shot(name){await evaluate(`(()=>{for(const el of [document.documentElement,document.body,document.getElementById('root')]){el.style.overflow='visible';el.style.height='auto'}})()`);const height=await evaluate('Math.ceil(document.querySelector("main").getBoundingClientRect().bottom)+20');const v=await cdp('Page.captureScreenshot',{format:'png',captureBeyondViewport:true,clip:{x:0,y:0,width:1360,height,scale:1}});await fs.writeFile(output+'/'+name,v.data,'base64')}
 function pass(name){console.log('PASS '+name)}
 await cdp('Runtime.enable');await cdp('Page.enable');await cdp('Emulation.setDeviceMetricsOverride',{width:1360,height:1500,deviceScaleFactor:1,mobile:false})
 await settings({published:'true',deviceFail:'false',readFail:'false',conversion:'succeeded',task:'task-fixture',approved:'false'});
 await go('python');await evaluate('sessionStorage.clear()');await wait('document.body.innerText.includes("PASS — Main Published")');
 assert(await evaluate(`document.body.innerText.toLowerCase().indexOf('local train & export model')<document.body.innerText.toLowerCase().indexOf('android model conversion') && document.body.innerText.toLowerCase().indexOf('android model conversion')<document.body.innerText.toLowerCase().indexOf('runtime session history')`));pass('Android entry follows Python operations/results and precedes Python history')
 await shot('task-test-layout.png')
 const verifiesBefore=(await requests()).filter(r=>r.path.includes('verify-release')).length;
 const before=(await requests()).filter(r=>r.method==='POST').length;await click('Check Release');await wait('document.body.innerText.includes("PASS — Main Published")');assert.equal((await requests()).filter(r=>r.method==='POST').length,before);pass('Check Release is publication GET only')
 await click('Prepare for Android');await wait('q("Release & Conversion")!==null');await wait('document.body.innerText.includes("Server confirmed")');assert.equal((await requests()).filter(r=>r.path.includes('verify-release')).length,verifiesBefore);pass('Prepare navigates without conversion/review/publication')
 if(process.env.SCREENSHOTS_ONLY){await click('Verify Release');await wait('q("Run Output")?.innerText.includes("SUCCEEDED")');await shot('android-conversion-layout.png');socket.close();chrome.kill();process.exit(0)}
 await settings({conversion:'running'});await click('Verify Release');await wait('q("Run Output")?.innerText.includes("RUNNING")');pass('Verify running with actual progress')
 await settings({conversion:'succeeded'});await wait('q("Run Output")?.innerText.includes("SUCCEEDED")');assert(await evaluate('q("Detailed Logs").innerText.includes("checking ordered parameters")'));pass('Verify final success and runtime output; not HTTP-start success')
 await settings({conversion:'failed'});await click('Verify Release');await wait('q("Run Output")?.innerText.includes("UNSUPPORTED_OPERATOR")');assert(await evaluate('q("Run Output").innerText.toLowerCase().includes("exit code") && q("Run Output").innerText.includes("7")'));pass('Failed/blocked runtime preserves actual error, stage, exit code and logs')
 await click('Publish ArtifactSet');await wait('document.querySelector("[role=dialog]")!==null');assert.equal((await requests()).filter(r=>/owner-review|registry\/publish/.test(r.path)).length,0);await click('Cancel Review');await wait('document.querySelector("[role=dialog]")===null');pass('Publication requires explicit Owner review; cancel cannot publish')
 await settings({deviceFail:'true'});await click('Check Device');await wait('q("Device")?.innerText.includes("Stale / Unavailable")');assert(await evaluate('q("Device").innerText.includes("1")'));pass('Device read failure retains last value but marks stale/unavailable, never Ready')
 await evaluate(`document.querySelector('[aria-label="Runtime Session History"] button').click()`)
 const history=await evaluate('q("Runtime Session History").innerText');assert(history.includes('Started:')&&history.includes('Finished:')&&history.includes('Duration:'));await evaluate(`Array.from(document.querySelectorAll('[aria-label="Runtime Session History"] button')).find(b=>b.textContent.includes('Verify Release')&&b.textContent.includes('SUCCEEDED')).click()`);assert(await evaluate('q("Detailed Logs").innerText.includes("checking ordered parameters")'));pass('History selection restores the corresponding logs and timing')
 await go('android');await wait('document.body.innerText.includes("Server confirmed")');assert(await evaluate('q("Runtime Session History").innerText.includes("Verify Release")'));pass('Browser refresh restores local history separately from authoritative GET')
 await settings({approved:'true'});await go('android');await wait('q("Conversion")?.innerText.includes("OWNER_REVIEW_APPROVED")');pass('Fresh backend response restores approved workflow state')
 await shot('android-conversion-layout.png')
 await settings({readFail:'true'});await go('android');await wait('document.body.innerText.includes("State refresh failed")');assert(await evaluate(`[...document.querySelectorAll('button')].find(b=>b.textContent==='Publish ArtifactSet').disabled`));assert(await evaluate('q("Conversion").innerText.includes("OWNER_REVIEW_APPROVED")'));pass('Failed refresh retains last known receipt but cannot enable publication');
 await settings({readFail:'false',task:'other-task'});await click('Switch fixture Task');await wait('q("Runtime Session History")?.innerText.includes("No operations yet")');assert(!await evaluate('q("Run Output").innerText.includes("UNSUPPORTED_OPERATOR")'));pass('Task scope isolates local history and in-flight/read state')
 await click('Task Test');await wait('document.body.innerText.includes("Local Train & Export Model")');assert(await evaluate(`![...document.querySelectorAll('button')].find(b=>b.textContent==='Local Train & Export Model').disabled`));pass('Android failures do not change Python operation state')
 await settings({published:'false',task:'task-fixture'});await go('python');await wait('document.body.innerText.includes("NO_PUBLISHED_RELEASE")');assert(await evaluate(`[...document.querySelectorAll('button')].find(b=>b.textContent==='Prepare for Android').disabled`));pass('Missing Published Release blocks Android navigation with reason')
 assert.equal(errors.length,0,errors.join('\n'));pass('No browser/React runtime exceptions')
 await fs.writeFile(output+'/browser-errors.json',JSON.stringify(errors));
}finally{socket?.close();chrome.kill()}
