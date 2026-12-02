import assert from 'node:assert/strict'
import test from 'node:test'
import { readinessScopeMatches, type ReleaseReadiness } from './releaseReadiness'

const scope = {serverId:'fixture-server', accountKey:'fixture-account', localProjectId:'local:fixture', taskId:'fixture-task'}
const file = {path:'model.bin', size:12, sha256:'f'.repeat(64), status:'verified'}
const published = {
  ...scope,
  schemaVersion:'1.0.0', status:'PASS', reviewPolicy:'TASK_AUTHORIZED',
  approval:{status:'technically-verified', reviewType:'TASK_AUTHORIZED', approvalRecordDigest:'e'.repeat(64)},
  currentPublishedReleaseId:'revision-3', currentPublished:{releaseId:'revision-3',status:'published'},
  target:{releaseId:'revision-3',status:'published'}, alreadyOwnerPublished:true,
  readinessVerified:true, canCreateDraft:true, canPrepare:false, deliveryAuthorized:false,
  deviceCertification:'not-certified', executionAuthorized:false,
  conversionRunId:'run', sourceIdentityDigest:'source', snapshotDigest:'snapshot',
  files:[file], artifact:{status:'published',files:[file],provenance:{source:{releaseId:'revision-3',sourceIdentityDigest:'source'},snapshotDigest:'snapshot',conversionRunId:'run'}},
} as unknown as ReleaseReadiness

test('current TASK_AUTHORIZED technical Published receipt is accepted', () => {
  assert.equal(readinessScopeMatches(published, scope), true)
})

test('changed account, file integrity, or snapshot cannot inherit a Published receipt', () => {
  assert.equal(readinessScopeMatches(published,{...scope,accountKey:'other'}),false)
  assert.equal(readinessScopeMatches({...published, files:[{...file,sha256:'0'.repeat(64)}] as typeof published.files},scope),false)
  assert.equal(readinessScopeMatches({...published,snapshotDigest:'other-snapshot'},scope),false)
})

test('technical evidence requires the exact review policy', () => {
  assert.equal(readinessScopeMatches({...published,approval:{...published.approval!, reviewType:'unknown'}},scope),false)
})
