import {useEffect,useState} from 'react'
import {confirmOwnerArtifactReview,getSourceReview} from '../../api/deviceArtifacts'
import {AndroidButton as Button} from './AndroidButton'
import {ownerReviewStatus,type ReviewBinding} from './artifactPublicationFacts'

interface Receipt {conversionRunId?:string|null;snapshotDigest?:string|null;sourceIdentityDigest?:string|null;alreadyOwnerPublished:boolean;conversionStatus?:string;reviewPolicy?:string;target:{releaseId:string}}
export default function OwnerReviewAction({projectId,receipt,fresh,busy}:{projectId:string;receipt:Receipt|null;fresh:boolean;busy:boolean}) {
 const [status,setStatus]=useState('UNAVAILABLE'),[error,setError]=useState(''),[working,setWorking]=useState(false)
 const runId=receipt?.conversionRunId??'',snapshotDigest=receipt?.snapshotDigest??'',sourceIdentityDigest=receipt?.sourceIdentityDigest??''
 const binding:ReviewBinding={runId,snapshotDigest,sourceIdentityDigest}
 const eligible=Boolean(fresh && receipt?.alreadyOwnerPublished && runId && snapshotDigest && sourceIdentityDigest && receipt?.conversionStatus==='VERIFIED_LOCAL')
 useEffect(()=>{
  const controller=new AbortController();setStatus('UNAVAILABLE');setError('')
  if(eligible)getSourceReview(projectId,runId,controller.signal).then(value=>{if(!controller.signal.aborted)setStatus(ownerReviewStatus(value,binding,true))}).catch(()=>{if(!controller.signal.aborted)setStatus('UNAVAILABLE')})
  return ()=>controller.abort()
 },[projectId,runId,snapshotDigest,sourceIdentityDigest,eligible])
 async function review(){
  if(!eligible || working || busy)return
  if(!window.confirm(`Review the verified Snapshot for Release ${receipt!.target.releaseId}?\nRun: ${runId}\nSnapshot: ${snapshotDigest}\nThis does not publish an ArtifactSet or authorize any device.`))return
  setWorking(true);setError('');setStatus('UNAVAILABLE')
  try {
   const record=await confirmOwnerArtifactReview(projectId,runId,snapshotDigest)
   if(record.runId!==runId || record.snapshotDigest!==snapshotDigest || record.sourceIdentityDigest!==sourceIdentityDigest || record.releaseId!==receipt!.target.releaseId || record.status!=='OWNER_REVIEW_APPROVED')throw Error('OWNER_REVIEW_RESPONSE_IDENTITY_MISMATCH')
   const readback=await getSourceReview(projectId,runId)
   const verified=ownerReviewStatus(readback,binding,true)
   if(verified!=='OWNER_REVIEW_APPROVED')throw Error('OWNER_REVIEW_READBACK_NOT_APPROVED')
   setStatus(verified)
  }catch(cause){setStatus('UNAVAILABLE');setError(cause instanceof Error?cause.message:'Owner Review unavailable')}
  finally{setWorking(false)}
 }
 return <div className="android-notice" aria-label="Owner Review status">
  <strong>Owner Review: {status}</strong>
  <div><Button variant="ghost" disabled={!eligible||busy||working} disabledReason={!eligible?'A current Published Release and verified Source/Snapshot are required.':busy?'Another operation is running.':working?'Owner Review is running.':''} onClick={()=>void review()}>{working?'Reviewing…':'Owner Review'}</Button></div>
  <p>Approval is displayed only after the existing service confirms and reads back the exact record. Publication follows Backend policy; review does not publish or grant device permissions.</p>
  {error && <p role="alert">{error}</p>}
 </div>
}
