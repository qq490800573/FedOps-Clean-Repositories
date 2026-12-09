import {createHash,createPublicKey,verify} from 'node:crypto';
import {evidenceScope,evidenceSigningBytes,CHALLENGE_TTL_MS} from './nativeTrainingEvidence.mjs';
import {CHALLENGE_COLLECTION,WITNESS_COLLECTION,makeMongoNativeChallengeStore,makeMongoNativeWitnessResolver} from './nativeTrainingEvidenceMongo.mjs';
export const EVIDENCE_RECEIPT_COLLECTION='fl.native_training_receipt_v1';
const sha=b=>createHash('sha256').update(b).digest('hex');
const digest=s=>sha(JSON.stringify(evidenceScope(s)));
const read={readPreference:'primary',readConcern:{level:'majority'}};
const write={writeConcern:{w:'majority'}};
const fail=(ok,code='NATIVE_CURRENT_EVIDENCE_REQUIRED')=>{if(!ok)throw Object.assign(new Error(code),{status:409});};
// An immutable record of verified evidence, NOT a certification or execution grant.
// Scope and witness are re-resolved at both record and use; no bearer token or private key stored.
export function makeVerifiedEvidenceReceipts({db,resolveCurrentScope,clock=()=>Date.now()}){
 const collection=db.collection(EVIDENCE_RECEIPT_COLLECTION);
 const challenges=makeMongoNativeChallengeStore(db.collection(CHALLENGE_COLLECTION));
 const witness=makeMongoNativeWitnessResolver(db.collection(WITNESS_COLLECTION),clock);
 async function validate(row,expected){
  const scope=evidenceScope(expected), hash=digest(scope), r=row?.receipt, p=row?.proof;
  fail(r&&p&&row._id===r.challengeId&&row.scopeDigest===hash&&digest(r.scope)===hash&&digest(p.scope)===hash);
  const bytes=evidenceSigningBytes(p);
  fail(r.schemaVersion==='1.0.0'&&r.purpose==='native-training-witness-receipt'&&r.nativeEvidenceVerified===true&&r.deviceFlCertified===false&&r.executionAuthorized===false&&r.productionJoinAllowed===false&&r.challengeId===p.challengeId&&r.witnessId===p.witnessId&&r.evidenceSha256===sha(bytes));
  fail(typeof row.signature==='string'&&/^[A-Za-z0-9_-]{86}$/.test(row.signature));
  const sig=Buffer.from(row.signature,'base64url');fail(sig.length===64&&sig.toString('base64url')===row.signature);
  const checkTime=()=>{const now=clock();fail(Number.isSafeInteger(now)&&Number.isSafeInteger(r.verifiedAt)&&Number.isSafeInteger(r.expiresAt)&&r.verifiedAt<=now&&now<r.expiresAt&&r.expiresAt-r.verifiedAt<=CHALLENGE_TTL_MS&&row.expiresAt instanceof Date&&row.expiresAt.getTime()===r.expiresAt,'NATIVE_EVIDENCE_RECEIPT_EXPIRED');};
  const current=async()=>fail(digest(await resolveCurrentScope(scope))===hash,'NATIVE_SCOPE_CHANGED');
  const checkWitness=async()=>{
   const w=await witness(r.witnessId,scope);fail(w,'NATIVE_WITNESS_UNTRUSTED');
   let key;try{key=createPublicKey(w.publicKeyPem);}catch{fail(false,'NATIVE_WITNESS_UNTRUSTED');}
   fail(key.asymmetricKeyType==='ed25519'&&sha(key.export({type:'spki',format:'der'}))===r.witnessKeySha256&&verify(null,bytes,key,sig),'NATIVE_WITNESS_CHANGED');
  };
  checkTime();const c=await challenges.get(r.challengeId);
  fail(c&&c.scopeDigest===hash&&c.nonce===p.nonce&&c.consumedAt===r.verifiedAt&&c.expiresAt===r.expiresAt&&c.createdAt<=p.issuedAt&&p.issuedAt<=r.verifiedAt);
  await checkWitness();await current();await checkWitness();checkTime();
  return {...r,scope};
 }
 return {
  async record(receipt,proof,signature){
   const row={_id:receipt.challengeId,scopeDigest:digest(receipt.scope),receipt,proof,signature,expiresAt:new Date(receipt.expiresAt)};
   const validated=await validate(row,receipt.scope);
   const result=await collection.insertOne(row,write);fail(result?.acknowledged===true&&result.insertedId===row._id,'NATIVE_EVIDENCE_PERSISTENCE_FAILED');
   // Revocation during the write cannot produce an authorized response.
   await validate(row,validated.scope);return validated;
  },
  async requireCurrent(expected){
   const scope=evidenceScope(expected),now=clock();fail(Number.isSafeInteger(now));
   const row=await collection.findOne({scopeDigest:digest(scope),expiresAt:{$gt:new Date(now)}},{...read,sort:{'receipt.verifiedAt':-1,_id:-1}});
   return validate(row,scope);
  }
 };
}
