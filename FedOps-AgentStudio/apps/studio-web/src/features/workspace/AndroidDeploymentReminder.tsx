import { HttpError } from '../../api/androidHttp'
import { useEffect, useState } from 'react'
import { getPublishedReleaseContext, publishedReleaseEligible, type AndroidReleaseContext, type AndroidReleaseTarget, type SubmittedReleaseHint } from '../../api/deviceArtifacts'
import { C } from '../../ui/UIKit'
import { AndroidButton as Button } from './AndroidButton'

/** Main publication lookup + navigation only. Android eligibility belongs to Verify Release. */
export default function AndroidDeploymentReminder({ projectId, taskId, scope, onPrepare }: {
  projectId: string; taskId: string; scope: string; submittedRelease?: SubmittedReleaseHint
  onPrepare: (target: AndroidReleaseTarget) => void
}) {
  const [attempt,setAttempt]=useState(0)
  const identity=JSON.stringify([scope,projectId,taskId])
  const requestKey=JSON.stringify([identity,attempt])
  const [query,setQuery]=useState<{identity:string;key:string;context:AndroidReleaseContext|null;error?:unknown}|null>(null)
  const [serverId,accountKey]=scope.split(':')
  useEffect(()=>{
    const controller=new AbortController()
    void getPublishedReleaseContext({serverId,accountKey,localProjectId:projectId,taskId},controller.signal).then(context=>{
      if(!controller.signal.aborted)setQuery({identity,key:requestKey,context})
    }).catch(error=>{if(!controller.signal.aborted)setQuery(previous=>({identity,key:requestKey,context:previous?.identity===identity?previous.context:null,error}))})
    return ()=>controller.abort()
  },[requestKey,serverId,accountKey,projectId,taskId])
  const current=query?.identity===identity?query:null
  const loading=current?.key!==requestKey
  const context=current?.context??null
  const published=publishedReleaseEligible(context)
  const canPrepare=!loading && !current?.error && published
  const source=context?.release
  const unavailable=context?.status==='unavailable' || context?.reasonCodes.includes('CONTEXT_IDENTITY_MISMATCH')
  const absent=context?.reasonCodes.includes('NO_PUBLISHED_RELEASE') || Boolean(context && (!context.currentPublishedReleaseId || context.publishedStatus!=='published'))
  const message=loading?'Checking Main Published Release…':current?.error?'Published Release query failed; last known identity is retained. Retry Check Release.':unavailable?'Main Published identity is unavailable or mismatched; retry Check Release.':published?'PASS — Main Published Release confirmed. Android capability has not been checked.':absent?'NO_PUBLISHED_RELEASE — Complete Python Release Candidate and Main Web Owner Publish first.':'Main Published identity is unconfirmed; retry Check Release.'
  return <aside className="android-workflow" aria-label="Optional Android Deployment" style={{marginTop:14,padding:16,border:`1px solid ${C.border}`,borderRadius:C.radius}}>
    <strong>Android Model Conversion</strong>
    <p>Current Published: {source?.status==='published'?`R${source.revision}`:loading?'Loading…':'None'}</p>
    <p role="status" style={{color:C.muted}}>{message}</p>
    <p style={{color:C.dim,fontSize:11}}>Release Identity: {source?.releaseId ?? 'Not confirmed'} · Model Version: {source?.modelIdentity?.modelVersionId ?? 'Not reported'}</p>
    <p style={{color:C.muted,fontSize:11}}>Conversion Status: Open Android Model Conversion for the current server result. This lookup does not run conversion.</p>
    <Button variant="ghost" loading={loading} disabled={loading} disabledReason="Publication lookup in progress." onClick={()=>setAttempt(value=>value+1)}>{loading?'Checking Release…':'Check Release'}</Button>
    <Button variant="primary" disabled={!canPrepare} disabledReason="Confirm a current Main Published Release first." onClick={()=>{
      if(canPrepare && source)onPrepare({serverId,accountKey,localProjectId:projectId,taskId,releaseId:source.releaseId,revision:source.revision})
    }}>Prepare for Android</Button>
    {Boolean(current?.error) && <p role="alert">{current?.error instanceof HttpError?`HTTP ${current.error.status || 'unavailable'} · stage: release-read`:'Network/response error · stage: release-read'}</p>}
    {context?.registryReleaseUrl && /^https?:\/\//.test(context.registryReleaseUrl) && <p><a href={context.registryReleaseUrl} target="_blank" rel="noreferrer">Open Main FedOps Registry Release</a></p>}
  </aside>
}
