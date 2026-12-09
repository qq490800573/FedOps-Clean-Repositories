import { useEffect, useRef, useState } from 'react'
import { getOwnerExportTarget, startOwnerSourceExport, listOwnerSourceExports, getOwnerSourceExport, type OwnerExportTarget } from '../../api/deviceArtifacts'
import type { WorkspaceRun } from '../../api/workspace'

const active = (run: WorkspaceRun | null) => run?.status === 'queued' || run?.status === 'running'
export default function OwnerSourceExportCard({projectId, releaseId, onExported}: {projectId:string;releaseId?:string;onExported:()=>void}) {
 const [target,setTarget]=useState<OwnerExportTarget|null>(null)
 const [run,setRun]=useState<WorkspaceRun|null>(null)
 const [confirmed,setConfirmed]=useState(false)
 const [busy,setBusy]=useState(false)
 const [needsRefresh,setNeedsRefresh]=useState(false)
 const [error,setError]=useState('')
 const [refresh,setRefresh]=useState(0)
 const alive=useRef(true)
 const callback=useRef(onExported);callback.current=onExported
 useEffect(()=>{alive.current=true;return()=>{alive.current=false}},[])
 useEffect(()=>{
  const controller=new AbortController();setError('');setTarget(null);setConfirmed(false)
  getOwnerExportTarget(projectId,releaseId,controller.signal).then(value=>{if(!controller.signal.aborted)setTarget(value)}).catch(e=>{if(!controller.signal.aborted)setError(String(e))})
  listOwnerSourceExports(projectId,controller.signal).then(value=>{if(!controller.signal.aborted){setRun(value.items.find(item=>active(item))??value.items[0]??null);setNeedsRefresh(false)}}).catch(()=>{})
  return()=>controller.abort()
 },[projectId,releaseId,refresh])
 const runId=run?.runId;const running=active(run)
 useEffect(()=>{
  if(!runId||!running)return
  const controller=new AbortController();let timer:ReturnType<typeof setTimeout>
  const poll=async()=>{
   try{
    const value=await getOwnerSourceExport(projectId,runId,controller.signal)
    if(controller.signal.aborted)return
    setRun(value)
    if(active(value))timer=setTimeout(poll,1000)
    else {setRefresh(v=>v+1);callback.current()}
   }catch(e){if(!controller.signal.aborted){setError(String(e));timer=setTimeout(poll,3000)}}
  }
  timer=setTimeout(poll,500)
  return()=>{controller.abort();clearTimeout(timer)}
 },[projectId,runId,running])
 async function start(){
  if(!target||!confirmed||busy||running)return
  setBusy(true);setError('')
  try{const value=await startOwnerSourceExport(projectId,target.binding);if(alive.current)setRun(value)}
  catch(e){if(alive.current){setError(String(e));setNeedsRefresh(true)}}
  finally{if(alive.current){setBusy(false);setConfirmed(false)}}
 }
 const allowed=target?.localMatch&&!target.prepared&&!target.publishedExport&&!running&&!busy&&!needsRefresh
 const result=run?.result
 return <section aria-label="Owner Android Source Export" className="android-card" style={{padding:16,marginBottom:20,border:'1px solid var(--border-color, #ccc)',borderRadius:8}}>
  <h3>Android Source Export</h3>
  <p>Author a versioned Android Source contract from the current Published checkpoint. This does not run Local Train, publish a Release, convert artifacts or grant device access.</p>
  {error&&<p role="alert">{error}</p>}
  {needsRefresh&&<p role="alert">Request outcome is unconfirmed. Refresh Source Export to read server history before another explicit export.</p>}
  {target&&<>
   <p>Release: {target.binding.releaseId} · Revision {target.binding.revision}</p>
   <details><summary>Exact Source / Model identity</summary><pre style={{whiteSpace:'pre-wrap',overflowWrap:'anywhere'}}>{JSON.stringify(target.binding,null,2)}</pre></details>
   {!target.localMatch&&<p role="alert">Local workspace does not match Published Source: {target.reasonCodes.join(', ')}. Select the matching Owner workspace; do not retrain or overwrite the Published Release.</p>}
   {target.publishedExport&&<p>Published Source already includes an Android declaration. Continue with Verify Release below; this is not proof of conversion readiness.</p>}
   {target.prepared&&!target.publishedExport&&<p>Local Source authored. In the existing Release workflow, run Check Release Readiness → Submit Candidate → Owner Publish a new Revision. Then select that new Published Revision and Verify Release. Original R1 is unchanged.</p>}
  </>}
  <label><input type="checkbox" checked={confirmed} disabled={!allowed} onChange={e=>setConfirmed(e.target.checked)}/> I confirm creating local Android export files and updating the local model descriptor, using this exact Published checkpoint.</label>
  <div style={{marginTop:12}}><button disabled={!allowed||!confirmed} onClick={()=>void start()}>Export Android Source</button> <button disabled={busy||running} onClick={()=>setRefresh(v=>v+1)}>Refresh Source Export</button></div>
  {run&&<div role="status"><p>Export run history: {run.status} · {run.runId}</p>{result&&<pre style={{whiteSpace:'pre-wrap',overflowWrap:'anywhere'}}>{JSON.stringify({status:result.status,code:result.code,message:result.message,contractVersion:result.contractVersion,modelSourceParity:result.modelSourceParity,capability:result.capability,nextAction:result.nextAction},null,2)}</pre>}<details><summary>Export log</summary><pre>{run.output}</pre></details></div>}
 </section>
}
