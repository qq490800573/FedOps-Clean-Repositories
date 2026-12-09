import { createHash } from 'node:crypto';
import { evidenceScope, makeNativeTrainingEvidence, CHALLENGE_TTL_MS } from './nativeTrainingEvidence.mjs';

// Explicit composition only: no connections, schema migration, routes, keys or writes at import.
// The caller must supply the Platform-owned DB and a live server-owned scope resolver.
export const CHALLENGE_COLLECTION = 'fl.native_training_challenge_v1';
export const WITNESS_COLLECTION = 'fl.native_training_witness_v1';
const readOptions = { readPreference: 'primary', readConcern: { level: 'majority' } };
const writeOptions = { writeConcern: { w: 'majority' } };
const hex = v => typeof v === 'string' && /^[a-f0-9]{64}$/.test(v);
const id = v => typeof v === 'string' && /^[A-Za-z0-9_.:@-]{1,128}$/.test(v);
const time = v => Number.isSafeInteger(v) && v >= 0;
const fail = code => { throw new Error(code); };
const need = (v, code) => { if (!v) fail(code); };
const keys = ['challengeId','nonce','scopeDigest','createdAt','expiresAt','consumedAt'];
const scopeHash = scope => createHash('sha256').update(JSON.stringify(evidenceScope(scope))).digest('hex');
function validRow(r) {
  return r && hex(r.challengeId) && hex(r.nonce) && hex(r.scopeDigest) && time(r.createdAt) && time(r.expiresAt) && r.expiresAt-r.createdAt===CHALLENGE_TTL_MS && (r.consumedAt===null || (time(r.consumedAt)&&r.consumedAt>=r.createdAt&&r.consumedAt<r.expiresAt));
}
function rowFields(r) { return Object.fromEntries(keys.map(k=>[k,r[k]])); }
export function makeMongoNativeChallengeStore(collection) {
  need(collection && ['insertOne','findOne','updateOne'].every(k=>typeof collection[k]==='function'),'NATIVE_MONGO_PROVIDER_REQUIRED');
  return {
    async insert(row) {
      need(validRow(row)&&row.consumedAt===null,'NATIVE_CHALLENGE_ROW_INVALID');
      // _id uniqueness is provided by MongoDB; never upsert or reset a consumed challenge.
      const result=await collection.insertOne({_id:row.challengeId,...rowFields(row)},writeOptions);
      need(result?.acknowledged===true&&result.insertedId===row.challengeId,'NATIVE_CHALLENGE_INSERT_UNCONFIRMED');
    },
    async get(challengeId) {
      need(hex(challengeId),'NATIVE_CHALLENGE_ID_INVALID');
      const row=await collection.findOne({_id:challengeId},readOptions);
      if(row===null)return null;
      need(validRow(row)&&row._id===challengeId&&row.challengeId===challengeId,'NATIVE_CHALLENGE_ROW_INVALID');
      return rowFields(row);
    },
    async consume(row,at) {
      need(validRow(row)&&row.consumedAt===null&&time(at),'NATIVE_CHALLENGE_ROW_INVALID');
      if(at<row.createdAt||at>=row.expiresAt)return false;
      // Full compare-and-set, no read/modify/write window. $type excludes missing fields.
      const result=await collection.updateOne({_id:row.challengeId,challengeId:row.challengeId,nonce:row.nonce,scopeDigest:row.scopeDigest,createdAt:row.createdAt,expiresAt:{$eq:row.expiresAt,$gt:at},consumedAt:{$type:10}},{$set:{consumedAt:at}},{...writeOptions,upsert:false});
      need(result?.acknowledged===true,'NATIVE_CHALLENGE_CONSUME_UNCONFIRMED');
      return result.matchedCount===1&&result.modifiedCount===1;
    }
  };
}
// Provisioning is external and privileged; this adapter cannot create witness records.
// Exact scope allowlist prevents a trusted key for one installation signing for another.
export function makeMongoNativeWitnessResolver(collection,clock=()=>Date.now()) {
  need(collection&&typeof collection.findOne==='function'&&typeof clock==='function','NATIVE_MONGO_PROVIDER_REQUIRED');
  return async (witnessId,scope)=>{
    need(id(witnessId),'NATIVE_WITNESS_UNTRUSTED');
    const digest=scopeHash(scope);
    const r=await collection.findOne({_id:witnessId},readOptions);
    const now=clock();need(time(now),'NATIVE_CLOCK_INVALID');
    if(!r||r._id!==witnessId||r.witnessId!==witnessId||r.active!==true||r.purpose!=='independent-native-execution-witness'||typeof r.publicKeyPem!=='string'||r.publicKeyPem.length>4096||!Array.isArray(r.scopeDigests)||!r.scopeDigests.includes(digest)||!time(r.validFrom)||!time(r.validUntil)||now<r.validFrom||now>=r.validUntil)return null;
    return {witnessId:r.witnessId,active:true,purpose:r.purpose,publicKeyPem:r.publicKeyPem};
  };
}
export function makeMongoNativeTrainingEvidence({db,resolveCurrentScope,clock=()=>Date.now()}) {
  need(db&&typeof db.collection==='function'&&typeof resolveCurrentScope==='function','NATIVE_MONGO_PROVIDER_REQUIRED');
  return makeNativeTrainingEvidence({store:makeMongoNativeChallengeStore(db.collection(CHALLENGE_COLLECTION)),resolveCurrentScope,resolveWitnessKey:makeMongoNativeWitnessResolver(db.collection(WITNESS_COLLECTION),clock),clock});
}
