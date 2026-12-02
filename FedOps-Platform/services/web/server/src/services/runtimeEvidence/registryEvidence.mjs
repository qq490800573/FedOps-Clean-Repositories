import {createHash} from 'node:crypto';
const hex=x=>typeof x==='string'&&/^[a-f0-9]{64}$/.test(x);
const require=(v,c)=>{if(!v)throw Error(c)};
// Dependencies must be server-owned: never bind request-supplied model/object data.
export async function readRegistryBase({taskId,runtimeKey,baseVersion,bucket}, {findReadyGlobalModels,openObject}) {
 require(Number.isSafeInteger(baseVersion)&&baseVersion>0,'BASE_VERSION_INVALID');
 const rows=await findReadyGlobalModels(taskId,baseVersion);
 require(Array.isArray(rows)&&rows.length===1,'REGISTRY_BASE_NOT_UNIQUE');
 const m=rows[0];
 require(String(m.taskId)===taskId&&m.globalModelVersion===baseVersion&&m.status==='ready'&&m.role==='global'&&m.storageBackend==='s3'&&m.format==='pth','REGISTRY_BASE_SCOPE');
 require(typeof m.artifactKey==='string'&&m.artifactKey.startsWith(runtimeKey+'/')&&m.artifactKey.split('/').every(s=>s&&s!=='.'&&s!=='..')&&!m.artifactKey.includes('\\'),'REGISTRY_OBJECT_KEY');
 require(Number.isSafeInteger(m.size)&&m.size>0&&m.size<=512*1024*1024,'REGISTRY_SIZE');
 const obj=await openObject(bucket,m.artifactKey);
 const h=createHash('sha256');let count=0;
 for await(const bytes of obj.body){require(Buffer.isBuffer(bytes)||bytes instanceof Uint8Array,'OBJECT_BYTES_REQUIRED');count+=bytes.length;require(count<=m.size,'OBJECT_SIZE_MISMATCH');h.update(bytes);}
 require(count===m.size,'OBJECT_SIZE_MISMATCH');const sha=h.digest('hex');
 if(m.checksum!=null)require(hex(m.checksum)&&m.checksum===sha,'REGISTRY_CHECKSUM_MISMATCH');
 return {modelVersionId:String(m._id),taskId,baseVersion,bucket,objectKey:m.artifactKey,checkpointSha256:sha,size:count,registryChecksumPresent:hex(m.checksum),objectVersionId:obj.versionId??null,parameterSignatureFingerprint:m.parameterSignatureFingerprint??null};
}
