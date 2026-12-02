import test from 'node:test';import assert from 'node:assert/strict';import fs from 'node:fs';import os from 'node:os';import path from 'node:path';
import {makeParticipantModelAccess} from '../../src/services/participantModelAccessCore.js';import {makeParticipantInstallation} from '../../src/services/participantInstallationCore.js';import {makeSourceDeviceDelivery} from '../../src/services/sourceDeviceDelivery.js';
import {serverManifest} from './server-artifact-sample.mjs';import {bytes,owner} from './source-artifact-sample.mjs';import {manifestDigest} from '../../src/services/platformArtifactSets.js';import {immutableArtifactFileName} from '../../src/lib/platformArtifactRegistry.js';
const participant='f'.repeat(24),other='e'.repeat(24),deviceId='device-'+'a'.repeat(64),user=_id=>({_id}),clone=x=>x==null?x:structuredClone(x),match=(r,q)=>Object.entries(q).every(([k,v])=>String(k.split('.').reduce((o,part)=>o?.[part],r))===String(v));
function store(){const rows=new Map();return {rows,find:async q=>clone([...rows.values()].filter(r=>match(r,q))),findOne:async q=>clone([...rows.values()].find(r=>match(r,q))),create:async r=>{const key=r._id||r.deliveryReleaseId;if(rows.has(key))throw Object.assign(Error('duplicate'),{code:11000});rows.set(key,clone(r));return clone(r);},findOneAndUpdate:async(q,u)=>{const r=[...rows.values()].find(r=>match(r,q));if(!r)return null;Object.assign(r,u.$set);for(const[k,v]of Object.entries(u.$inc||{}))r[k]=(r[k]||0)+v;for(const[k,v]of Object.entries(u.$push||{}))(r[k]||=[]).push(v);return clone(r);}};}
function fixture({crossAuthority=false, variant=0, developer=true}={}){let time=new Date('2030-11-01T00:00:00Z'),allow=true,approved=true,authorityAllowed=true;
 const deliveryServerId=crossAuthority?'isolated-delivery':'local';
 const manifest=serverManifest(),source=manifest.provenance.source;
 if(variant){
  const fingerprint=String(variant).repeat(64);
  manifest.taskId=source.taskId=String(variant).repeat(24);
  manifest.modelVersionId=source.modelVersionId=String(variant+3).repeat(24);
  manifest.modelContract.architectureId=variant===1?'vector-regression-v1':'sequence-projection-v1';
  manifest.modelContract.parameters=[{name:'projection.weight',shape:variant===1?[1,5]:[3,7,2],dtype:'float32'}];
  manifest.modelContract.parameterSignatureFingerprint=source.parameterSignatureFingerprint=fingerprint;
  source.releaseId='release-550e8400-e29b-41d4-a716-44665544000'+variant;
  const {sourceIdentityDigest,verifiedAt,releaseStatusAtVerification,...identity}=source;
  manifest.sourceFingerprint=source.sourceIdentityDigest=manifestDigest(identity);
 }
 const task={_id:manifest.taskId,ownerId:owner,runtimeKey:'task-dynamic',registryStatus:'published',currentPublishedReleaseId:source.releaseId};
 const release={taskId:task._id,releaseId:source.releaseId,revision:source.revision,status:'published',modelVersionId:manifest.modelVersionId,bundleSha256:source.sourceReleaseBundleSha256,manifestSha256:source.sourceReleaseManifestSha256};
 const set={targetPlatform:'android',taskId:task._id,artifactSetId:manifest.artifactSetId,modelVersionId:manifest.modelVersionId,status:'published',schemaVersion:'1.2.0',manifest,manifestSha256:manifestDigest(manifest),files:manifest.files.map(f=>({...f,registryFileName:immutableArtifactFileName(manifest.artifactSetId,f)}))};
 const requests=store(),deliveries=store(),devices=store();devices.rows.set(deviceId,{_id:deviceId,accountId:participant,taskId:task._id,serverId:deliveryServerId,status:'registered',androidApi:37,abis:['arm64-v8a'],runtimeCapabilities:['ort-library-loaded']});
 const deps={tasks:{findById:async id=>String(id)===task._id?clone(task):null},releases:{findOne:async q=>match(release,q)?clone(release):null},sets:{find:async q=>match(set,q)?[clone(set)]:[],findOne:async q=>match(set,q)?clone(set):null},permissions:async u=>({isOwner:u._id===owner,canDownloadModels:u._id===owner||allow&&[participant,other].includes(u._id),isParticipant:allow&&[participant,other].includes(u._id),canDevelop:u._id===owner||developer&&allow&&[participant,other].includes(u._id)}),devices,requests,serverId:()=>deliveryServerId,now:()=>time};
 const delivery=makeSourceDeviceDelivery({...deps,deliveries,sourceMatches:()=>false,resolveAuthority:async(m,canonical)=>authorityAllowed&&crossAuthority&&canonical===deliveryServerId&&m.provenance.source.serverId===source.serverId?{canonicalServerId:deliveryServerId,historicalServerId:source.serverId,taskId:source.taskId,releaseId:source.releaseId,revision:source.revision,modelVersionId:source.modelVersionId,sourceIdentityDigest:source.sourceIdentityDigest}:null,approval:async(m,stage,sha)=>({approved,registryEligible:approved,sourceOwnerId:owner,stage,manifestSha256:sha,sourceIdentityDigest:m.provenance.source.sourceIdentityDigest,snapshotDigest:m.provenance.snapshotDigest,approvalRecordDigest:m.provenance.approvalRecordDigest,runtimeEvidenceDigest:m.provenance.runtimeEvidenceDigest}),registry:{downloadArtifactFile:async(_id,_path,target)=>fs.writeFileSync(target,bytes)}});
 const executionRows=[];
 const core=makeParticipantModelAccess({...deps,delivery,manifestDigest,requirements:async()=>({androidApplicationAbi:{minimumVersion:'2.1.0'},serverVerification:{ortVersion:'1.19.2'}})});
 const api={request:core.request,...makeParticipantInstallation({...deps,core,delivery})};
 const body={deviceId,runtime:{applicationAbi:'2.1.0',ortVersion:'1.19.2',trainingApiAvailable:true}};
 return {api,delivery,task,release,set,devices,requests,deliveries,body,executionRows,deny:()=>allow=false,unapprove:()=>approved=false,denyAuthority:()=>authorityAllowed=false,tick:ms=>time=new Date(time.getTime()+ms),create:()=>api.request(task._id,user(participant),body)};
}

export {fixture,user,owner,participant,other,deviceId,clone};
