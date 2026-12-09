import './androidConversion.css'
import { useEffect, useState } from 'react'
import { useStudio } from '../../app/StudioProvider'
import type { WorkspaceProject } from '../../api/workspace'
import { getLocalSourceExportStatus, type LocalSourceExportStatus, type AndroidReleaseTarget } from '../../api/deviceArtifacts'
import type { ReleaseReadiness } from '../../api/releaseReadiness'
import ReleaseReadinessCard from './ReleaseReadinessCard'
import OwnerSourceExportCard from './OwnerSourceExportCard'

export default function AndroidArtifactsPanel({project,releaseTarget}:{project:WorkspaceProject;releaseTarget?:AndroidReleaseTarget|null}) {
 const {bootstrap}=useStudio()
 const [readiness,setReadiness]=useState<ReleaseReadiness|null>(null)
 const scope={serverId:bootstrap?.session.server?.id??'',accountKey:bootstrap?.session.accountKey??'',localProjectId:project.localProjectId,taskId:project.taskBinding?.taskId}
 const [localSource,setLocalSource]=useState<LocalSourceExportStatus|null>(null)
 const [exportRefresh,setExportRefresh]=useState(0)
 const sourceScope=JSON.stringify(scope)
 useEffect(()=>setReadiness(null),[sourceScope])
 useEffect(()=>{
  const controller=new AbortController();setLocalSource(null)
  getLocalSourceExportStatus(project.localProjectId,controller.signal).then(value=>{
   if(!controller.signal.aborted)setLocalSource(value)
  }).catch(()=>{ /* Published conversion authority remains independent of local authoring diagnostics. */ })
  return ()=>controller.abort()
 },[sourceScope,exportRefresh])
 const prefix=`/api/v1/federated-learning/device-conversions/${encodeURIComponent(project.localProjectId)}`
 return <section className="scroll-area android-workflow android-conversion-py-style" aria-label="Android Model Conversion" style={{overflowY:'auto',padding:24}}>
  <header className="android-page-header"><h2>Android Model Conversion</h2><p>Published Source → Conversion &amp; Integrity → Owner Review → Artifact Publication → Device Delivery</p></header>
  {project.taskBinding?.workspaceRole==='owner'&&<details><summary>Advanced Source Export diagnostics</summary><OwnerSourceExportCard key={JSON.stringify([scope,releaseTarget?.releaseId])} projectId={project.localProjectId} releaseId={readiness?.target.releaseId??releaseTarget?.releaseId} onExported={()=>setExportRefresh(v=>v+1)}/></details>}
  <ReleaseReadinessCard key={JSON.stringify([scope,releaseTarget])} scope={scope} releaseId={releaseTarget?.releaseId} onRead={setReadiness} technicalDetails={{
   localSourceExport:localSource,source:readiness,reviewPolicy:readiness?.reviewPolicy,manualAuthority:'Owner Review calls the existing explicit review endpoint. Publish ArtifactSet follows current Backend policy and verifies stored files. Neither action grants device access.',
   runId:readiness?.conversionRunId,snapshotDigest:readiness?.snapshotDigest,
   reviewDraft:`GET ${prefix}/review-draft`,submitSnapshot:`POST ${prefix}/approval/submit`,
   ownerReview:`POST ${prefix}/runs/${readiness?.conversionRunId??'EXACT_RUN'}/owner-review`,historicalIndependentReviews:'Main Registry Release → Artifact Review & Publication Status → History (read-only)',registerAndVerify:`POST ${prefix}/runs/${readiness?.conversionRunId??'EXACT_RUN'}/registry`,
   publishArtifact:`POST ${prefix}/runs/${readiness?.conversionRunId??'EXACT_RUN'}/registry/publish`,
   downloadRequests:'Main Web → My Federated Tasks → Task → Registry Release → Device Model Access'
  }}/>
 </section>
}
