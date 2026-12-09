import {artifactPublicationStatus,artifactConflictAdvice} from './artifactPublicationFacts'
import { WorkspaceSection, RunFact, RunLog } from './WorkspaceRunPresentation'
import { useEffect, useRef, useState, type ReactNode } from 'react'
import { readReleaseReadiness, verifyReleaseAndConvert, readinessScopeMatches, type ReleaseReadiness } from '../../api/releaseReadiness'
import { getConversionRun, listConversionRuns, runAndroidWorkflow, readAndroidWorkflow, type AndroidWorkflow, getSourceReview, submitContractReview, readArtifactPublicationJob, startArtifactPublicationJob, type ArtifactPublicationJob, type DeviceConversionRun } from '../../api/deviceArtifacts'
import { readRegisteredDevices, type DeviceDiscovery } from '../../api/deviceDiscovery'
import { HttpError } from '../../api/androidHttp'
import { C } from '../../ui/UIKit'
import { AndroidButton as Button } from './AndroidButton'
import TechnicalDetailsLogs, { redactDetails, type OperationLog } from './TechnicalDetailsLogs'

import { displayScopeKey, loadDisplay, saveDisplay, type DisplayStatus as Status, type Operation, type SessionRun } from './androidDisplayCache'
function publishedVerifyMode(value: ReleaseReadiness, scope: { serverId: string; accountKey: string; localProjectId: string; taskId?: string }, releaseId?: string, previouslyPublished = false): boolean {
  if (!readinessScopeMatches(value,scope) || (releaseId && value.target.releaseId !== releaseId)) throw Error('READINESS_RESPONSE_IDENTITY_MISMATCH')
  if (value.artifact?.status === 'published') {
    if (!value.readinessVerified || !value.alreadyOwnerPublished || value.status !== 'PASS') throw Error('PUBLISHED_ARTIFACT_VERIFICATION_REQUIRED')
    return true
  }
  if (previouslyPublished) throw Error('PUBLISHED_ARTIFACT_STATE_CHANGED')
  return false
}
function publishedReceiptShown(value: ReleaseReadiness | null): boolean {
  return value?.artifactStage === 'PUBLISHED' || value?.artifact?.status === 'published'
}
function publishedButtonLabel(value: ReleaseReadiness | null, fresh: boolean): string {
  if (value?.artifact?.status !== 'published') return 'Publish ArtifactSet'
  if (!fresh) return 'ArtifactSet status unconfirmed'
  return value.status === 'PASS' && value.readinessVerified && value.alreadyOwnerPublished
    ? 'ArtifactSet Published' : 'ArtifactSet published — check required'
}
function completedConversionMessage(run: DeviceConversionRun) {
  const draft = run.result?.snapshotDraft as {status?: string} | undefined
  return run.status === 'succeeded' && run.exitCode === 0 && draft?.status === 'draft'
    ? 'Conversion verified. Technical Snapshot available for explicit publication. Runtime certification remains separate.'
    : undefined
}

export default function ReleaseReadinessCard({ scope, releaseId, onRead, children, extraLogs = [], technicalDetails, builderProfile = 'ort-training-v1', onConversionRun }: {
  scope: { serverId: string; accountKey: string; localProjectId: string; taskId?: string }
  releaseId?: string
  onRead: (value: ReleaseReadiness | null) => void; children?: ReactNode
  extraLogs?: OperationLog[]; technicalDetails?: unknown
  builderProfile?: 'inference' | 'ort-training-v1'; onConversionRun?: (run: DeviceConversionRun) => void
}) {
  const key = displayScopeKey(scope, releaseId, builderProfile)
  const epoch = useRef({ key, generation: 0 })
  if (epoch.current.key !== key) epoch.current = { key, generation: epoch.current.generation + 1 }
  const generation = epoch.current.generation
  function restoreDisplay() {
    const cached=loadDisplay(key)
    return cached && (!cached.receipt || (readinessScopeMatches(cached.receipt,scope) && (!releaseId || cached.receipt.target.releaseId===releaseId))) ? cached : null
  }
  const [state, setState] = useState<{ generation: number; receipt: ReleaseReadiness | null; devices: DeviceDiscovery | null; runs: SessionRun[]; selected: number | null }>(() => ({ generation, ...(restoreDisplay() ?? {receipt: null, devices: null, runs: [], selected: null}) }))
  const data = state.generation === generation ? state : { generation, receipt: null, devices: null, runs: [], selected: null }
  const controller = useRef<AbortController | null>(null), sequence = useRef(0), pending = useRef(false)
  const callback = useRef(onRead); callback.current = onRead
  const [workflowDisplay,setWorkflowDisplay]=useState<AndroidWorkflow|null>(null)
  const [publicationJob,setPublicationJob]=useState<ArtifactPublicationJob|null>(null)
  const [publicationReadError,setPublicationReadError]=useState('')
  const [fresh,setFresh]=useState(false)
  const [deviceFresh,setDeviceFresh]=useState(false)
  const [deviceError,setDeviceError]=useState('')
  const [refreshState,setRefreshState]=useState({generation,loading:true,error:''})
  useEffect(() => {
    setFresh(false);setDeviceFresh(false);setDeviceError('');setPublicationJob(null);setPublicationReadError('')
    const restored=restoreDisplay()
    setState({generation,...(restored ? {...restored,runs:restored.runs.map(r=>r.operation==='Publish ArtifactSet'&&r.status==='RUNNING'?{...r,status:'UNAVAILABLE' as Status,finished:new Date().toISOString(),summary:'Browser detached; read durable publication job before retrying.'}:r)} : {receipt:null,devices:null,runs:[],selected:null})})
    sequence.current=Math.max(0,...(restored?.runs.map(r=>r.id) ?? []))
    callback.current(null); pending.current=false
    setRefreshState({generation,loading:true,error:''})
    const restore=new AbortController()
    const hydrationSequence=sequence.current
    const active=()=>!restore.signal.aborted && epoch.current.generation===generation && !pending.current && sequence.current===hydrationSequence
    async function hydrate(){
      try {
        let workflow:AndroidWorkflow|null=null
        try{workflow=await readAndroidWorkflow(scope.localProjectId,restore.signal);if(active())setWorkflowDisplay(workflow)}catch{ /* Main readiness remains independently readable. */ }
        let value = await readReleaseReadiness(scope.localProjectId, restore.signal)
        if (!active()) return
        if (!readinessScopeMatches(value, scope)) throw Error('READINESS_SCOPE_MISMATCH')
        let terminal: DeviceConversionRun | undefined
        if (value.authorizationSource === 'TASK_OWNER' && value.alreadyOwnerPublished) {
          try {
            const {items} = await listConversionRuns(scope.localProjectId, restore.signal)
            if (!active()) return
            const matching = items.filter(run => {
              const source = run.result?.sourceProvenance as {taskId?: string; releaseId?: string; modelVersionId?: string} | undefined
              return Boolean(completedConversionMessage(run) && run.result?.externalDeclarationAuthorizationDigest
                && run.result?.builderProfile === builderProfile && source?.taskId === value.taskId
                && source.releaseId === value.target.releaseId && source.modelVersionId === value.target.modelVersionId)
            })
            if (matching.length === 1) {
              const run = matching[0]
              const candidate = await readReleaseReadiness(scope.localProjectId, restore.signal, run.runId)
              if (!active()) return
              if (readinessScopeMatches(candidate, scope) && candidate.target.releaseId === value.target.releaseId
                  && candidate.conversionRunId === run.runId && candidate.conversionStatus === 'VERIFIED_LOCAL'
                  && candidate.snapshotDigest && candidate.approval?.reviewType === 'TASK_AUTHORIZED') {
                value = candidate
                terminal = run
              }
            }
          } catch { /* The general receipt stays available if exact candidate readback fails. */ }
        }
        if (!active()) return
        setState(previous => {
          const sameRelease = !previous.receipt || previous.receipt.target.releaseId === value.target.releaseId
          if (!sameRelease) return {...previous, receipt: value, devices: null, runs: [], selected: null}
          const latestVerify = previous.runs.find(row => row.operation === 'Verify Release')
          const message = terminal && completedConversionMessage(terminal)
          const finished = terminal?.endedAt
          const restoredTerminal = message && finished && latestVerify && terminal
            && Date.parse(latestVerify.started) <= Date.parse(finished)
            && Date.parse(terminal.createdAt) >= Date.parse(latestVerify.started) - 5000
          const runs = restoredTerminal ? previous.runs.map(row => row.id === latestVerify.id
            ? {...row, status: 'SUCCEEDED' as Status, finished, stage: 'completed', exitCode: 0, summary: message,
               progress: {percent: 100, message}} : row) : previous.runs
          return {...previous, receipt: value, runs}
        })
        callback.current(value);setFresh(true)
        setRefreshState(previous=>({...previous,generation,loading:false}))
      }catch(error){if(active()){setFresh(false);setRefreshState({generation,loading:false,error:'State refresh failed. Previous display retained; use Check ArtifactSet to retry. '+String(redactDetails(error instanceof HttpError ? `Studio readiness HTTP ${error.status} · ${error.stage ?? 'readback'} · ${error.message}` : error instanceof Error ? error.message : 'Read unavailable'))})}}
    }
    void hydrate()
    setWorkflowDisplay(null)

    readRegisteredDevices(scope.localProjectId,restore.signal).then(value=>{
      if(active() && value.schemaVersion==='1.0.0' && value.serverId===scope.serverId && value.taskId===scope.taskId && Array.isArray(value.items)){setState(previous=>({...previous,devices:value}));setDeviceFresh(true);setDeviceError('')}
    }).catch(error=>{if(active()){setDeviceFresh(false);setDeviceError(String(redactDetails(error instanceof Error?error.message:'Device query unavailable')))}})
    return () => { restore.abort(); controller.current?.abort(); controller.current=null; publicationOwner.current=null; publicationReader.current?.abort(); }
  }, [generation])
  useEffect(()=>{if(state.generation===generation)saveDisplay(key,state)},[state,key,generation])
  const current = data.receipt
  const publicationActionActive = data.runs.some(run => run.operation === 'Publish ArtifactSet' && run.status === 'RUNNING' && !run.finished)
  const publicationReader = useRef<AbortController | null>(null)
  const publicationOwner = useRef<AbortController | null>(null)
  useEffect(()=>{
    if(publicationActionActive || publicationOwner.current!==null)return
    const abort=new AbortController();publicationReader.current=abort;let timer:ReturnType<typeof setTimeout>|undefined
    const run=current?.conversionRunId
    if(!run){setPublicationJob(null);setPublicationReadError('');publicationReader.current=null;return}
    let consecutiveReadFailures=0
    const poll=async()=>{
      if(abort.signal.aborted || publicationOwner.current!==null || epoch.current.generation!==generation)return
      try{const value=await readArtifactPublicationJob(scope.localProjectId,run,abort.signal)
        if(abort.signal.aborted || publicationOwner.current!==null || epoch.current.generation!==generation)return
        consecutiveReadFailures=0
        setPublicationReadError('')
        setPublicationJob(value.job)
        if(value.job && ['queued','running'].includes(value.job.status))timer=setTimeout(poll,1500)
      }catch(error){
        if(abort.signal.aborted || publicationOwner.current!==null || epoch.current.generation!==generation)return
        // Retry status reads only; never retry a write or a denied/conflicting request.
        const transient=error instanceof HttpError && [0,408,429,502,503,504].includes(error.status)
        if(transient){
          consecutiveReadFailures++
          const delay=Math.min(15000,1500*2**Math.min(consecutiveReadFailures,4))
          setPublicationReadError('Publication status temporarily unavailable; retrying read-only. Last known status may be stale. No automatic Publish retry.')
          timer=setTimeout(poll,delay)
        }else{
          setPublicationReadError('Publication status unavailable; refresh the page or sign in again to read the existing job. No automatic Publish retry.')
        }
      }
    }
    void poll();return()=>{abort.abort();clearTimeout(timer);if(publicationReader.current===abort)publicationReader.current=null}
  },[generation,current?.conversionRunId,publicationActionActive])
  const refreshing=refreshState.generation!==generation || refreshState.loading
  const lifecycle = current?.modelExport ? 'MODEL_EXPORT_PREFLIGHT' : current?.artifactStage ?? current?.conversionStatus ?? (refreshing ? 'RUNNING' : 'UNAVAILABLE')
  const responsibleRole = lifecycle === 'PUBLISHED' ? 'Approved Task Participant' : 'Task Publisher'
  const next = current?.modelExport ? `${current.modelExport.message} Missing: ${current.modelExport.missingFiles.join(', ') || 'See diagnostic'}. ${current.modelExport.requiredAction}` : ['APPROVED','OWNER_REVIEW_APPROVED','REGISTRY_READY'].includes(lifecycle)
    ? 'Task publisher: Publish ArtifactSet resumes Registry upload, verification and published readback.'
    : lifecycle === 'PUBLISHED'
    ? 'Approved Task Participant: prepare the published Artifact through same-account Task access. Installation and runtime evidence must still be verified.'
    : !current ? 'Loading current Main authority through read-only checks; use Check ArtifactSet to retry a failed refresh.'
    : current.conversionStatus === 'VERIFIED_LOCAL' ? 'Task publisher: Select Publish ArtifactSet. The existing Run and Snapshot are reused for Registry verification and publication.'
    : 'Task publisher: Verify Release runs eligibility checks and converts or reuses this Published Source. Inspect Run Output for the exact failing stage.'

  const selected = data.runs.find(run => run.id === data.selected)
  const busy = data.runs.some(run => run.status === 'RUNNING' && !run.finished) || Boolean(publicationJob && ['queued','running'].includes(publicationJob.status))

  async function operate(operation: Operation) {
    if (pending.current) return
    pending.current = true
    setRefreshState({generation,loading:false,error:''})
    const started = new Date().toISOString(), start = performance.now(), id = ++sequence.current, chosen = generation
    const abort = new AbortController(); controller.current = abort
    if(operation==='Publish ArtifactSet'){publicationOwner.current=abort;publicationReader.current?.abort();setPublicationReadError('')}
    const events: OperationLog[] = [{ time: started, level: 'INFO', stage: operation, code: 'STARTED', message: 'Explicit user operation.' }]
    const run: SessionRun = { id, operation, status: 'RUNNING', started, summary: 'Request in progress…', events }
    setState({ ...data, receipt: current, runs: [run, ...data.runs].slice(0, 30), selected: id })

    let receipt = current, devices = data.devices
    let runtimeOutput='', exitCode: number | null | undefined, progress: {percent:number;message:string} | undefined
    let status: Status = 'SUCCEEDED', summary = '', http: number | undefined, code = '', stage = operation as string
    const publishedReadOnly = operation === 'Verify Release' && publishedReceiptShown(current)
    try {
      if (operation !== 'Check Device') {
        let selectedRunId = operation === 'Check ArtifactSet' && current?.artifact?.status === 'published' ? undefined : current?.conversionRunId ?? undefined
        let verifyPublishedReceipt = false
        let publishedConversionConfirmation: string | undefined
        let reuseVerifiedRun = canViewVerifiedRun
        if (operation === 'Verify Release') {
          stage = 'Published Source / Registry preflight'
          const latest = await readReleaseReadiness(scope.localProjectId, abort.signal, undefined, builderProfile)
          if (abort.signal.aborted || epoch.current.generation !== chosen) return
          verifyPublishedReceipt = publishedVerifyMode(latest, scope, releaseId ?? current?.target.releaseId, current?.artifact?.status === 'published')
          publishedConversionConfirmation = verifyPublishedReceipt ? latest.publishedConversionConfirmation : undefined
          if (publishedConversionConfirmation) verifyPublishedReceipt = false
          receipt = latest
          selectedRunId = verifyPublishedReceipt ? undefined : latest.conversionRunId ?? undefined
          reuseVerifiedRun = !publishedConversionConfirmation && Boolean(latest.alreadyOwnerPublished && latest.conversionStatus === 'VERIFIED_LOCAL' && latest.conversionRunId && latest.snapshotDigest && latest.files.length && latest.files.every(f=>f.status==='verified'))
        }
        if (operation === 'Verify Release' && !verifyPublishedReceipt && !reuseVerifiedRun) {
          const prompt = publishedConversionConfirmation
            ? 'A new conversion identity was verified. Generate a candidate from the current Published Source? Publishing is a separate operation.'
            : 'Verify Release may prepare local Android Source and run Main Release Readiness. Any new Release publication requires a separate explicit publisher confirmation. Continue?'
          if (!window.confirm(prompt)) throw Error('WORKFLOW_OPERATION_CANCELLED')
          let conversion = builderProfile==='ort-training-v1' && !publishedConversionConfirmation ? await runAndroidWorkflow(scope.localProjectId,abort.signal,workflow=>{
            if(epoch.current.generation!==chosen)return
            setWorkflowDisplay(workflow)
            setState(previous=>({...previous,runs:previous.runs.map(row=>row.id===id?{...row,summary:workflow.message??workflow.phase,stage:'Workflow / '+workflow.phase,details:workflow}:row)}))
          }) : await verifyReleaseAndConvert(scope.localProjectId,crypto.randomUUID(),builderProfile,abort.signal,publishedConversionConfirmation)
          while (!abort.signal.aborted && epoch.current.generation === chosen) {
            onConversionRun?.(conversion)
            runtimeOutput=String(redactDetails(conversion.output ?? ''));exitCode=conversion.exitCode
            progress=conversion.progress ? {percent:conversion.progress.percent,message:conversion.progress.message} : undefined
            const message = conversion.progress ? `${conversion.progress.percent}% ${conversion.progress.message}` : conversion.status
            setState(previous => ({...previous, runs: previous.runs.map(row => row.id === id ? {...row, summary: message, stage: conversion.progress?.stage ?? 'conversion', details: conversion,output:runtimeOutput,exitCode,progress} : row)}))
            if (conversion.status !== 'queued' && conversion.status !== 'running') break
            await new Promise<void>(resolve => { const finish = () => {clearTimeout(timer); abort.signal.removeEventListener('abort', finish); resolve()}; const timer = setTimeout(finish, 1500); abort.signal.addEventListener('abort', finish, {once:true}) })
            if (abort.signal.aborted || epoch.current.generation !== chosen) return
            conversion = await getConversionRun(scope.localProjectId, conversion.runId, abort.signal)
          }
          if (abort.signal.aborted || epoch.current.generation !== chosen) return
          selectedRunId = conversion.runId
          if (conversion.status !== 'succeeded') {
            const failure = conversion.result?.conversionFailure as {code?: string; stage?: string} | undefined
            throw Object.assign(Error(failure?.code ?? conversion.output ?? `Runtime ended with status ${conversion.status}`),{runtimeStage:failure?.stage,runtimeCode:failure?.code})
          }
        }
        if ((operation === 'Verify Release' && !verifyPublishedReceipt && !reuseVerifiedRun) || operation === 'Publish ArtifactSet') {
          stage = 'Snapshot / current Published Source'
          receipt = await readReleaseReadiness(scope.localProjectId, abort.signal, selectedRunId)
          if (!readinessScopeMatches(receipt, scope) || !receipt.alreadyOwnerPublished || !receipt.conversionRunId || !receipt.snapshotDigest) throw Error('CURRENT_PUBLISHED_VERIFIED_RUN_REQUIRED')
          selectedRunId = receipt.conversionRunId
          if (operation === 'Publish ArtifactSet' && receipt.artifact?.status === 'published') {
            throw Error('REGISTRY_ALREADY_PUBLISHED_REFRESH_STATUS')
          }
          const review = await getSourceReview(scope.localProjectId, selectedRunId, abort.signal)
          if (review.runId !== selectedRunId || review.sourceIdentityDigest !== receipt.sourceIdentityDigest || review.snapshot.snapshotDigest !== receipt.snapshotDigest) throw Error('SOURCE_REVIEW_IDENTITY_MISMATCH')
          if (operation === 'Verify Release') {
            stage = 'Snapshot submission'
            if (review.snapshot.status === 'not-submitted') await submitContractReview(scope.localProjectId, {runId:selectedRunId, snapshotDigest:receipt.snapshotDigest})
            else if (!['pending-review','approved','OWNER_REVIEW_APPROVED','TASK_AUTHORIZED'].includes(review.snapshot.status)) throw Error('SNAPSHOT_REVIEW_BLOCKED')
            events.push({time:new Date().toISOString(),level:'PASS',stage,code:'SNAPSHOT_SUBMISSION_CONFIRMED',message:'Technical Snapshot submission completed or its immutable evidence reused.'})
          } else {
            stage = 'Task authorization / technical evidence'
            if (review.reviewPolicy !== 'TASK_AUTHORIZED' || review.snapshot.status !== 'TASK_AUTHORIZED' || !receipt.files.length || receipt.files.some(f=>f.status!=='verified')) throw Error('TASK_TECHNICAL_PUBLICATION_REQUIRED')
            events.push({time:new Date().toISOString(),level:'PASS',stage,code:'TASK_AUTHORIZED',message:'Current Backend Task authorization and technical Snapshot verified. No extra human approval.'})
            stage = 'Durable Registry publication job'
            let job=(await readArtifactPublicationJob(scope.localProjectId,selectedRunId,abort.signal)).job
            if(abort.signal.aborted || epoch.current.generation!==chosen)return
            setPublicationJob(job)
            if(!job || ['failed','cancelled'].includes(job.status)){
              job=(await startArtifactPublicationJob(scope.localProjectId,selectedRunId,receipt.snapshotDigest,Boolean(job))).job
            }
            if(abort.signal.aborted || epoch.current.generation!==chosen)return
            setPublicationJob(job)
            while(job && ['queued','running'].includes(job.status)){
              if(abort.signal.aborted || epoch.current.generation!==chosen)return
              const progress=job.result?.publicationProgress
              setState(previous=>({...previous,runs:previous.runs.map(row=>row.id===id?{...row,summary:progress?`${progress.stage}: ${progress.completed}/${progress.total}, remaining ${progress.remaining}`:job!.status,stage:'publication-job',details:job}:row)}))
              await new Promise(resolve=>setTimeout(resolve,1500))
              if(abort.signal.aborted || epoch.current.generation!==chosen)return
              job=(await readArtifactPublicationJob(scope.localProjectId,selectedRunId,abort.signal)).job
              if(abort.signal.aborted || epoch.current.generation!==chosen)return
              setPublicationJob(job)
            }
            if(!job || job.status!=='succeeded' || job.result?.artifactSet?.status!=='published')throw Error(job?.result?.error?.code??'REGISTRY_JOB_NOT_CONFIRMED')
            if(job.result.binding.snapshotDigest!==receipt.snapshotDigest || job.result.binding.releaseId!==receipt.target.releaseId)throw Error('REGISTRY_JOB_IDENTITY_MISMATCH')
            events.push({time:new Date().toISOString(),level:'PASS',stage:'Registry published readback',code:'PUBLISHED',message:'Durable publication job returned exact Registry Published readback.'})
          }
        }
        const reused = verifyPublishedReceipt
        if (!verifyPublishedReceipt) receipt = await readReleaseReadiness(scope.localProjectId, abort.signal, selectedRunId)
        if (abort.signal.aborted || epoch.current.generation !== chosen) return
        if (!receipt || !readinessScopeMatches(receipt, scope) || (releaseId && receipt.target.releaseId !== releaseId)) throw Error('READINESS_RESPONSE_IDENTITY_MISMATCH')
        if (!receipt.readinessVerified && !(receipt.conversionStatus === 'VERIFIED_LOCAL' && receipt.files.length>0 && receipt.files.every(f=>f.status==='verified'))) status = 'BLOCKED'
        http = 200; code = receipt.conversionStatus === 'VERIFIED_LOCAL' && !receipt.readinessVerified ? (receipt.artifactStage === 'APPROVED' ? 'OWNER_REVIEW_APPROVED' : receipt.artifactStage ?? 'VERIFIED_LOCAL') : receipt.reasonCodes.join(' · ') || 'READINESS_VERIFIED'
        summary = `${reused ? 'Existing receipt reused; ' : ''}${receipt.readinessVerified ? `${receipt.files.length}/${receipt.artifact?.files.length ?? receipt.files.length} Registry files verified.` : receipt.conversionStatus === 'NOT_GENERATED' ? 'Conversion not generated.' : `${receipt.files.length}/${receipt.artifact?.files.length ?? receipt.conversionArtifact?.files.length ?? 0} files verified${receipt.conversionArtifact ? ' locally; Task authorization and technical checks are required for explicit Registry publication' : ''}.`} ${receipt.alreadyOwnerPublished ? 'Current Published source.' : 'Owner Publish required.'}`
        events.push({ time: new Date().toISOString(), level: receipt.readinessVerified || receipt.conversionStatus === 'VERIFIED_LOCAL' ? 'PASS' : 'BLOCKED', stage: 'Source / Snapshot / Registry', code, message: summary })
        callback.current(receipt);setFresh(true)
      } else if (operation === 'Check Device') {
        devices = await readRegisteredDevices(scope.localProjectId, abort.signal)
        if (abort.signal.aborted || epoch.current.generation !== chosen) return
        if (devices.schemaVersion !== '1.0.0' || devices.serverId !== scope.serverId || devices.taskId !== scope.taskId || !Array.isArray(devices.items) || devices.items.some(d => d.deviceCertification !== 'not-certified' || d.executionAuthorized !== false)) throw Error('DEVICE_SCOPE_OR_CONTRACT_MISMATCH')
        setDeviceFresh(true);setDeviceError('');http = 200; code = ''; summary = `${devices.items.length} registered devices. Device reports do not certify runtime.`
      }
    } catch (error) {
      if (abort.signal.aborted || epoch.current.generation !== chosen) return
      // Preserve exact Published identity even when eligibility fails before any Run exists.
      if(publishedReadOnly) setFresh(false)
      if(operation==='Verify Release' && !publishedReadOnly) {
        try { const fresh=await readReleaseReadiness(scope.localProjectId,abort.signal)
          if(readinessScopeMatches(fresh,scope) && (!releaseId || fresh.target.releaseId===releaseId))receipt=fresh
        } catch { /* Failed refresh must not erase the last authoritative receipt. */ }
      }
      status = receipt?.modelExport ? 'BLOCKED' : 'FAILED'; http = error instanceof HttpError ? error.status : undefined
      stage = error instanceof HttpError ? error.stage ?? stage : stage
      code = String(redactDetails(error instanceof Error ? error.message : 'Operation unavailable; no error code was provided.'))
      const workflowFailure=operation==='Verify Release'&&builderProfile==='ort-training-v1'
      if(receipt?.modelExport&&!workflowFailure){stage='MODEL_EXPORT_PREFLIGHT';code=receipt.modelExport.errorCode}
      const failure=error as {runtimeStage?:string;runtimeCode?:string}
      if(failure.runtimeStage)stage=failure.runtimeStage
      if(failure.runtimeCode)code=failure.runtimeCode
      if(http===0 || (http!==undefined && http>=500) || /failed to fetch|network|timed? ?out/i.test(code)){status='UNAVAILABLE';if(operation!=='Check Device')setFresh(false)}
      const reviewPending = code.includes('OWNER_REVIEW_REQUIRED') || code.includes('CANCELLED')
      if (reviewPending || /NO_PUBLISHED_RELEASE|UNSUPPORTED|CONTRACT_MISMATCH|APPROVAL_REQUIRED|REVIEW_REQUIRED/.test(code)) status = 'BLOCKED'
      if (publishedReadOnly && http !== 0 && !(http !== undefined && http >= 500)) status = 'BLOCKED'
      if (http === 409) status = code.includes('REGISTRY_OPERATION_IN_PROGRESS') ? 'RUNNING' : code.includes('REGISTRY_OPERATION_RESUMABLE') ? 'BLOCKED' : 'BLOCKED'
      const advice = code.includes('WORKFLOW_') ? 'Workflow state is retained. Resume Verify Release to reconcile existing jobs and Published pointer; do not repeat Publish manually after an unknown outcome.' : status === 'RUNNING' ? 'Registry upload/verification is still active. Check ArtifactSet to observe completion; do not reconvert or submit concurrent uploads.' : code.includes('REGISTRY_OPERATION_RESUMABLE') ? 'The Registry operation failed. Click Publish ArtifactSet to explicitly resume; already verified files are reused.' : http === 409 ? artifactConflictAdvice(code) : /ARTIFACT_REGISTRY_(AUTH_REJECTED|TOKEN_NOT_CONFIGURED|UPSTREAM_UNAVAILABLE)/.test(code) ? 'Administrator: repair the Backend ↔ Registry service URL/token configuration. This is not a Main user credential error. Then retry Publish ArtifactSet; the verified Source and completed files are preserved.' : code.includes('CANCELLED') ? 'No unconfirmed review/publication is performed. Click Publish ArtifactSet to resume from its persisted stage.' : reviewPending ? 'Current Task publisher authorization and technical evidence are required. Do not reconvert a verified Published Release.' : http === 401 ? 'Sign in again to the selected Local Server Profile.' : http === 403 ? 'Use the Task Owner or an explicitly approved Participant account; inspect the exact Backend rejection code.' : http === 404 ? 'Check the deployed Receipt route and exact source IDs.' : http === 422 ? 'Check the source contract.' : http === 504 || http === 0 ? 'Check connectivity and timeout; explicitly retry once ready.' : http === 503 ? 'Check the upstream service and failing stage.' : 'Inspect the exact source and approval; retry Verify Release.'
      summary = receipt?.modelExport&&!workflowFailure ? `${receipt.modelExport.classification}: ${receipt.modelExport.message} Required Action: ${receipt.modelExport.requiredAction}` : `${code}. ${advice} ${reviewPending ? "Artifact publication remains blocked; verified conversion is preserved." : "Operation is not confirmed."}`
      if (operation !== 'Check Device') { callback.current(receipt) }
      if (operation === 'Check Device') {setDeviceFresh(false);setDeviceError(summary)}
    } finally {
      if(publicationOwner.current===abort)publicationOwner.current=null
      if (!abort.signal.aborted && epoch.current.generation === chosen) {
        const finished = new Date().toISOString()
        events.push({ time: finished, level: status === 'SUCCEEDED' ? 'PASS' : status === 'FAILED' || status === 'UNAVAILABLE' ? 'ERROR' : status === 'BLOCKED' ? 'BLOCKED' : 'INFO', stage, code, message: summary })
        setState(previous => ({ generation: chosen, receipt, devices, selected: previous.selected, runs: previous.runs.map(row => row.id === id ? { ...row, status, finished, duration: Math.round(performance.now() - start), summary, http, code, stage, output:runtimeOutput,exitCode,progress, details: operation === 'Check Device' ? devices : receipt, events } : row) }))
        pending.current = false
      }
    }
  }
  const published=Boolean(fresh && current?.alreadyOwnerPublished && current.target.status==='published')
  const verified=Boolean(published && current?.conversionRunId && current.snapshotDigest && current.files.length && current.files.every(f=>f.status==='verified'))
  const currentAuthorization = fresh ? current?.authorizationSource ?? 'UNAVAILABLE' : 'UNAVAILABLE'
  const canPublish = currentAuthorization === 'TASK_OWNER'
  const canViewVerifiedRun = Boolean(verified && current?.conversionStatus === 'VERIFIED_LOCAL')
  function disabledReason(operation:Operation) {
    if(busy)return 'An operation is running.'
    if(!scope.taskId || !scope.accountKey || !scope.serverId)return 'Select an authenticated Task.'
    if(operation==='Check Device' || operation==='Check ArtifactSet')return ''
    if(!fresh)return 'Refresh Check ArtifactSet to confirm current server state.'
    if(operation === 'Publish ArtifactSet' && current?.artifact?.status === 'published')return 'No repeat publication. Check ArtifactSet for the current receipt.'
    if(!canPublish)return 'Current Task publisher permission is required.'
    if(!published)return 'Publish the Python Release in Main first.'
    if(operation==='Publish ArtifactSet' && (!verified || current?.reviewPolicy!=='TASK_AUTHORIZED'))return 'A verified Snapshot and current Task publisher permission are required.'
    return ''
  }
  const errorCategory=selected && ['FAILED','BLOCKED','UNAVAILABLE'].includes(selected.status) ? /NO_PUBLISHED_RELEASE/.test(selected.code??'')?'Release not published':/UNSUPPORTED/.test(selected.code??'')?'Conversion unsupported':/PARAMETER.*MISMATCH/.test(selected.code??'')?'Parameter Contract mismatch':/APPROVAL|REVIEW_REQUIRED/.test(selected.code??'')?'Snapshot approval required':/TRUST|TRUSTED_APPROVAL/.test(selected.code??'')?'Artifact trust unavailable':selected.operation==='Check Device'?(selected.http===403?'Device not authorized':'Device API unavailable'):selected.operation==='Publish ArtifactSet'?(selected.stage==='delivery-read'?'Delivery read failed; inspect Registry status':'Registry publication failed'):selected.operation==='Verify Release'?'Conversion failed':'Operation unavailable' : ''
  const snapshot = current?.snapshotDigest
    ? `${fresh ? 'Verified binding' : 'Last known binding; current check unavailable'} · Release ${current.target.releaseId} · Source ${current.sourceIdentityDigest ?? 'unavailable'} · Run ${current.conversionRunId ?? 'unavailable'} · Snapshot ${current.snapshotDigest}`
    : 'Snapshot binding unavailable'
  const integrity=current?.files.length?`${current.files.filter(f=>f.status==='verified').length}/${current.files.length} files verified`:'Not reported'
  const deviceValue=(value:string)=>deviceFresh?value:`${value} · Stale / Unavailable`
  // Additive response field; older Studio APIs/cached receipts remain readable.
  const delivery = (current as (ReleaseReadiness & {delivery?: {status?: string; reasonCode?: string; httpStatus?: number}}) | null)?.delivery
  const deliveryValue = !fresh ? 'Stale / Unavailable' : !delivery ? 'Not reported' :
    `${delivery.status ?? 'UNKNOWN'}${delivery.reasonCode ? ` · ${delivery.reasonCode}` : ''}${typeof delivery.httpStatus === 'number' ? ` · HTTP ${delivery.httpStatus}` : ''}`
  const groups:[string,[string,string][]][]=[
    ['Release',[['Published Revision',current?.currentPublished?.status==='published'?`R${current.currentPublished.revision}`:'No Published Release'],['Release ID',current?.currentPublishedReleaseId??'Not available'],['Model Version',current?.target.modelVersionId??'Not reported'],['Review Policy',current?.reviewPolicy??'Not reported']]],
    ['Conversion',[['Conversion',current?.readinessVerified && current.conversionStatus==='NOT_GENERATED'?'Published Registry verified; no current local Run':current?.conversionStatus??'Not reported'],['Snapshot',snapshot],['Integrity',integrity],['Parameter Contract',current?.readinessVerified?'Server-verified artifact':'See conversion evidence']]],
    ['Publication',[['Registry',current?.artifact ? `${fresh ? '' : 'Last known · '}${current.artifact.status.toUpperCase()}` : 'Registry state unavailable'],['ArtifactSet',current?.artifact?.artifactSetId??'ArtifactSet identity unavailable'],['Publication Status',artifactPublicationStatus(current,fresh)]]],
    ['Device',[['Delivery Readiness',deliveryValue],['Registered Devices',data.devices?deviceValue(String(data.devices.items.length)):'Unavailable'],['Device Certification',deviceValue(data.devices?.items.map(d=>d.deviceCertification).join(', ')||'Not reported')],['Device Access',deviceValue(data.devices?.items.map(d=>d.deliveryAuthorization).join(', ')||'Not reported')],['Installation',deviceValue(data.devices?.items.some(d=>d.installedArtifact)?'Device reported':'Not reported')],['Execution Authorization',deviceValue(data.devices?.items.some(d=>d.executionAuthorized)?'Authorized':'Not authorized')],['Pre-FL Readiness','Not reported by this status API']]],
  ]
  const overall=refreshing?'RUNNING':!fresh?'UNAVAILABLE':current?.modelExport || !published || current?.conversionStatus==='FAILED'?'BLOCKED':current?.artifactStage??current?.conversionStatus??'IDLE'
  return <section className="release-conversion-card" aria-label="Release & Conversion">

    <WorkspaceSection title="Current Published Release">
      <div className="android-release-heading"><strong>{current?.currentPublished?.status==='published'?`Revision ${current.currentPublished.revision}`:refreshing?'Loading Published Release…':'No confirmed Published Release'}</strong><span className="android-status" data-state={fresh?'SUCCEEDED':'UNAVAILABLE'}>{fresh?'Server confirmed':'Stale / Unavailable'}</span></div>
      <p className="android-muted">{fresh?`Checked ${current?.checkedAt ?? ''}`:'Last known values are display-only until the read-only refresh succeeds.'}</p>
      {refreshState.error && <div className="android-notice" role="alert">{refreshState.error}</div>}
      {current?.registryReleaseUrl && /^https?:\/\//.test(current.registryReleaseUrl) && <a href={current.registryReleaseUrl} target="_blank" rel="noreferrer">Open Main Registry Release</a>}
    </WorkspaceSection>
    <WorkspaceSection title="Workflow Status Summary">
      {workflowDisplay&&<details><summary>Workflow {workflowDisplay.phase} · {workflowDisplay.status} — Verify Release resumes this intent</summary><pre>{JSON.stringify(workflowDisplay,null,2)}</pre></details>}
      <div className="android-summary-grid">{groups.map(([name,fields])=><section key={name} aria-label={name}><h3>{name}</h3><dl>{fields.map(([label,value])=><div key={label}><dt>{label}</dt><dd title={value}>{value}</dd></div>)}</dl></section>)}</div>
      <div className="android-workflow-stage"><span className="android-status" data-state={overall}>{overall}</span><span>Stage: {fresh?lifecycle:`Last known ${lifecycle}`}</span><span>Responsible: {responsibleRole}</span></div>
    </WorkspaceSection>
    <WorkspaceSection title="Actions">
      <div className="studio-responsive-actions android-main-actions">{(['Verify Release','Check ArtifactSet','Check Device','Publish ArtifactSet'] as Operation[]).map(operation=>{
        const reason=disabledReason(operation)
        return <Button key={operation} variant={operation==='Verify Release'?'primary':'ghost'} disabled={Boolean(reason)} disabledReason={reason} onClick={()=>void operate(operation)}>{operation==='Publish ArtifactSet' ? publishedButtonLabel(current,fresh) : operation}</Button>
      })}</div>
      <p className="android-muted">Task authorization: {currentAuthorization}</p>
      <p className="android-muted" data-verify-path="R2">Verify route: {publishedReceiptShown(current) ? 'Published receipt (read-only)' : 'Source preparation / verification'}</p>
      <p className="android-muted">Verify checks conversion and Source integrity. Registry publication and device runtime verification remain separate technical operations. Backend Task authorization remains authoritative.</p>
    </WorkspaceSection>
    {children}
    <details className="android-device-details"><summary>Device Details · {deviceFresh?'Current server response':'Stale / Unavailable'}</summary>
      {deviceError && <p role="alert">{deviceError}</p>}
      {!data.devices?.items.length && <p>{data.devices?'No registered devices in the last response.':'Device state unavailable. Check Device to retry.'}</p>}
      {data.devices?.items.map(d=><article key={d.deviceId}><h4>{d.deviceId}</h4><p>API {d.androidApi} · {d.abis.join(', ')} · {d.registrationStatus}</p><p>Last seen: {d.lastSeenAt||'Unavailable'} · Certification: {d.deviceCertification}</p><pre>{JSON.stringify(redactDetails(d),null,2)}</pre></article>)}
    </details>
    <div className="android-session-grid">
      <WorkspaceSection title="Runtime Session History"><div aria-label="Runtime Session History">
        <p className="android-muted">Local operation records · not server approval or authorization evidence.</p>
        {!data.runs.length && <p className="android-muted">No operations yet.</p>}
        {data.runs.map(run=><button key={run.id} className="android-history-row" aria-pressed={selected?.id===run.id} onClick={()=>setState(previous=>({...previous,selected:run.id}))}>
          <strong>{run.operation}</strong><span className="android-status" data-state={run.status}>{run.status}</span><time>Started: {run.started}</time><time>Finished: {run.finished??'—'}</time><span>Duration: {run.duration===undefined?'—':`${run.duration} ms`}</span>{run.status!=='SUCCEEDED' && run.code && <span>Error: {run.code}</span>}
        </button>)}
      </div></WorkspaceSection>
      <WorkspaceSection title="Run Output"><div aria-label="Run Output">
        {selected?<><div className="android-run-facts">{[['Status',selected.status],['Action',selected.operation],['Started',selected.started],['Finished',selected.finished??'—'],['Duration',selected.duration===undefined?'—':`${selected.duration} ms`],['Exit Code',selected.exitCode??'Not provided'],['HTTP Status',selected.http??'Not provided'],['Stage',selected.stage??'Not provided']].map(([label,value])=><RunFact key={label} label={String(label)} value={String(value)} />)}</div>
          {selected.progress && <div className="android-progress"><label>{selected.progress.message} · {selected.progress.percent}%</label><progress max={100} value={selected.progress.percent} /></div>}
          <div className="android-notice" data-state={selected.status}><strong>{selected.status==='SUCCEEDED'?'Result':errorCategory}</strong><p>{selected.summary}</p>{selected.code && <code>{selected.code}</code>}</div>
          <RunLog output={[selected.output,...selected.events.map(e=>`${e.time} ${e.level} [${e.stage}] ${e.code} ${e.message}`)].filter(Boolean).join('\n') || 'No detailed output was provided.'} />
        </>:<p className="android-muted">Actual logs appear here after a run starts.</p>}
        <p><strong>Next Action:</strong> {next}</p>
        {publicationReadError && <p role="status" className="android-notice">{publicationReadError}</p>}
        {publicationJob && <WorkspaceSection title="Registry Publication Job">
          <div role="status"><strong>{publicationJob.status} · {publicationJob.runId}</strong>
            <p>{publicationJob.result?.publicationProgress ? `${publicationJob.result.publicationProgress.completed}/${publicationJob.result.publicationProgress.total} verified · uploaded ${publicationJob.result.publicationProgress.uploadedVerified} · reused ${publicationJob.result.publicationProgress.verifiedExisting} · remaining ${publicationJob.result.publicationProgress.remaining}` : 'Accepted; waiting for persisted progress'}</p>
            {publicationJob.result?.error && <p role="alert">{publicationJob.result.error.code} · {publicationJob.result.error.stage}{publicationJob.result.error.outcomeUnknown?' · Read server result; no automatic Publish retry.':''}</p>}
            <details><summary>Job identity / file progress</summary><pre>{JSON.stringify(redactDetails(publicationJob.result),null,2)}</pre></details>
          </div>
        </WorkspaceSection>}
        <TechnicalDetailsLogs logs={extraLogs} details={{source:current,diagnostics:technicalDetails}} />
      </div></WorkspaceSection>
    </div>
  </section>
}
