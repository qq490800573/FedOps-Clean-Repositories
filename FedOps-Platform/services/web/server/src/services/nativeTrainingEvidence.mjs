import { createHash, randomBytes, createPublicKey, verify } from 'node:crypto';

// No HTTP route, certificate issuance, or production Join authority in this module.
// Callers must obtain expected scope from current Registry + installed artifact state,
// and provision public keys of independently trusted native execution witnesses.
export const CHALLENGE_TTL_MS = 300_000;
const scopeKeys = ['serverId','accountId','taskId','deviceId','requestId','releaseId','modelVersionId','artifactSetId','manifestSha256','artifactSetManifestSha256','sourceIdentityDigest','snapshotDigest','parameterSignatureFingerprint','mappingSha256','trainingContractSha256','runtimeId','runtimeVersion','optimizerStatePolicy','parameterCount'];
const digestKeys = new Set(['manifestSha256','artifactSetManifestSha256','sourceIdentityDigest','snapshotDigest','parameterSignatureFingerprint','mappingSha256','trainingContractSha256']);
const hex = v => typeof v === 'string' && /^[a-f0-9]{64}$/.test(v);
const text = v => typeof v === 'string' && /^[A-Za-z0-9_.:@-]{1,128}$/.test(v);
const id = v => typeof v === 'string' && /^[a-f0-9]{24}$/.test(v);
const int = v => Number.isSafeInteger(v);
const fail = (code) => {throw new Error(code);};
const need = (ok, code) => {if (!ok) fail(code);};
function exact(o, keys) {return o && typeof o === 'object' && !Array.isArray(o) && Object.keys(o).length === keys.length && keys.every(k=>Object.hasOwn(o,k));}
export function evidenceScope(s) {
  need(exact(s, scopeKeys),'NATIVE_SCOPE_INVALID');
  for (const k of scopeKeys) {
    let ok;
    if (digestKeys.has(k)) ok=hex(s[k]);
    else if (['accountId','taskId','modelVersionId'].includes(k)) ok=id(s[k]);
    else if (k==='deviceId') ok=typeof s[k]==='string' && /^device-[a-f0-9]{64}$/.test(s[k]);
    else if (k==='requestId') ok=typeof s[k]==='string' && /^download-[a-f0-9]{64}$/.test(s[k]);
    else if (k==='optimizerStatePolicy') ok=['reset-each-fit','persist-per-client'].includes(s[k]);
    else if (k==='parameterCount') ok=int(s[k]) && s[k]>0;
    else ok=text(s[k]);
    need(ok,'NATIVE_SCOPE_INVALID');
  }
  return Object.fromEntries(scopeKeys.map(k=>[k,s[k]]));
}
const sha = x=>createHash('sha256').update(x).digest('hex');
const scopeDigest = s=>sha(JSON.stringify(evidenceScope(s)));
const proofKeys=['schemaVersion','challengeId','nonce','scope','witnessId','issuedAt','sampleCount','parameterCount','initialParametersSha256','updatedParametersSha256','loss','allParametersFinite','fullParameterLayoutVerified','optimizerStatePolicyVerified','nativeTrainingExecuted'];
// Deterministic encoding: explicit field order, fixed scalar types, no extra keys.
export function evidenceSigningBytes(p) {
  need(exact(p,proofKeys) && p.schemaVersion==='1.0.0' && hex(p.challengeId) && hex(p.nonce) && text(p.witnessId) && int(p.issuedAt) && p.issuedAt>=0,'NATIVE_EVIDENCE_INVALID');
  const s=evidenceScope(p.scope);
  need(int(p.sampleCount) && p.sampleCount>0 && p.sampleCount<=1_000_000 && p.parameterCount===s.parameterCount && hex(p.initialParametersSha256) && hex(p.updatedParametersSha256) && p.initialParametersSha256!==p.updatedParametersSha256 && typeof p.loss==='number' && Number.isFinite(p.loss),'NATIVE_EVIDENCE_INVALID');
  for(const k of ['allParametersFinite','fullParameterLayoutVerified','optimizerStatePolicyVerified','nativeTrainingExecuted']) need(p[k]===true,'NATIVE_EVIDENCE_INVALID');
  return Buffer.from(JSON.stringify(['fedops.native-training-witness.v1',...proofKeys.map(k=>k==='scope'?s:p[k])]),'utf8');
}
// Store must provide atomic compare-and-consume; this core never supplies a production store.
// resolveCurrentScope is server-owned and MUST revalidate current permission, installation,
// immutable Registry bytes and policy. resolveWitnessKey is a trusted server key registry,
// never an Android request field. Signed assertions are not hardware attestation by themselves.
export function makeNativeTrainingEvidence({store,resolveCurrentScope,resolveWitnessKey,clock=()=>Date.now()}) {
  need(store && ['insert','get','consume'].every(k=>typeof store[k]==='function') && typeof resolveCurrentScope==='function' && typeof resolveWitnessKey==='function','NATIVE_PROVIDER_REQUIRED');
  const current=async scope=>{
    const expected=evidenceScope(scope), live=evidenceScope(await resolveCurrentScope(expected));
    need(scopeDigest(live)===scopeDigest(expected),'NATIVE_SCOPE_CHANGED');return live;
  };
  return {
    async issue(expectedScope){
      const s=await current(expectedScope), now=clock();need(int(now)&&now>=0&&int(now+CHALLENGE_TTL_MS),'NATIVE_CLOCK_INVALID');
      const challengeId=randomBytes(32).toString('hex'), nonce=randomBytes(32).toString('hex');
      const row={challengeId,nonce,scopeDigest:scopeDigest(s),createdAt:now,expiresAt:now+CHALLENGE_TTL_MS,consumedAt:null};
      await store.insert({...row});return {...row,scope:s};
    },
    async verifyEvidence(expectedScope,proof,signature){
      const s=evidenceScope(expectedScope), bytes=evidenceSigningBytes(proof);
      need(scopeDigest(proof.scope)===scopeDigest(s),'NATIVE_SCOPE_CHANGED');
      const row=await store.get(proof.challengeId), now=clock();
      const check=(t)=>need(int(t)&&row&&row.challengeId===proof.challengeId&&row.consumedAt===null&&row.nonce===proof.nonce&&row.scopeDigest===scopeDigest(s)&&int(row.createdAt)&&int(row.expiresAt)&&row.expiresAt-row.createdAt===CHALLENGE_TTL_MS&&row.createdAt<=proof.issuedAt&&proof.issuedAt<=t&&t<row.expiresAt,'NATIVE_CHALLENGE_EXPIRED_OR_USED');
      check(now);
      need(typeof signature==='string'&&/^[A-Za-z0-9_-]{86}$/.test(signature),'NATIVE_SIGNATURE_INVALID');
      const sig=Buffer.from(signature,'base64url');need(sig.length===64&&sig.toString('base64url')===signature,'NATIVE_SIGNATURE_INVALID');
      const witness=async()=>{
        const record=await resolveWitnessKey(proof.witnessId,s);
        need(record&&record.active===true&&record.purpose==='independent-native-execution-witness'&&record.witnessId===proof.witnessId&&typeof record.publicKeyPem==='string','NATIVE_WITNESS_UNTRUSTED');
        let key;try{key=createPublicKey(record.publicKeyPem);}catch{fail('NATIVE_WITNESS_UNTRUSTED');}
        need(key.asymmetricKeyType==='ed25519'&&verify(null,bytes,key,sig),'NATIVE_SIGNATURE_INVALID');
        return sha(key.export({type:'spki',format:'der'}));
      };
      const keyDigest=await witness(); await current(s);
      need(await witness()===keyDigest,'NATIVE_WITNESS_CHANGED');
      const at=clock();check(at);
      need(await store.consume({...row},at)===true,'NATIVE_CHALLENGE_EXPIRED_OR_USED');
      // Recheck after asynchronous consume; a revoked scope must not receive a receipt.
      await current(s);need(await witness()===keyDigest,'NATIVE_WITNESS_CHANGED');checkTime(clock(),row.expiresAt);
      return {schemaVersion:'1.0.0',purpose:'native-training-witness-receipt',scope:s,challengeId:row.challengeId,witnessId:proof.witnessId,witnessKeySha256:keyDigest,evidenceSha256:sha(bytes),verifiedAt:at,expiresAt:row.expiresAt,nativeEvidenceVerified:true,deviceFlCertified:false,executionAuthorized:false,productionJoinAllowed:false};
    }
  };
}
function checkTime(now,expires){need(int(now)&&now<expires,'NATIVE_CHALLENGE_EXPIRED_OR_USED');}
