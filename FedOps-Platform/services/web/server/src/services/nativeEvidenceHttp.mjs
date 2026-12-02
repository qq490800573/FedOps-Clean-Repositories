import {installationSelection} from './nativeEvidenceScope.mjs';
import {makeMongoNativeTrainingEvidence} from './nativeTrainingEvidenceMongo.mjs';
const exact=(v,ks)=>v&&typeof v==='object'&&!Array.isArray(v)&&Object.keys(v).length===ks.length&&ks.every(k=>Object.hasOwn(v,k));
export function makeNativeEvidenceHandlers({enabled,resolveScope,db,persistVerified}){
 const handle=verify=>async ctx=>{
  ctx.set('Cache-Control','private, no-store');ctx.set('X-Content-Type-Options','nosniff');
  const reject=(status,code)=>{ctx.status=status;ctx.body={code};};
  if(!enabled())return reject(503,'NATIVE_EVIDENCE_DISABLED');
  if(!ctx.state?.user?._id)return reject(401,'NATIVE_LOGIN_REQUIRED');
  try{
   const body=ctx.request.body;
   if(!exact(body,verify?['selection','proof','signature']:['selection']))return reject(400,'NATIVE_SELECTION_INVALID');
   const selection=installationSelection(body.selection);
   if(selection.deviceId!==ctx.get('X-FedOps-Device-ID'))return reject(403,'NATIVE_DEVICE_MISMATCH');
   if(verify&&(!body.proof||typeof body.signature!=='string'||body.signature.length!==86))return reject(400,'NATIVE_EVIDENCE_INVALID');
   const request={accountId:String(ctx.state.user._id),taskId:ctx.params.taskId,selection};
   const scope=await resolveScope(request);
   const service=makeMongoNativeTrainingEvidence({db:db(),resolveCurrentScope:()=>resolveScope(request)});
   if(verify){
    const receipt=await service.verifyEvidence(scope,body.proof,body.signature);
    if(persistVerified)await persistVerified({request,receipt,proof:body.proof,signature:body.signature});
    ctx.body=receipt;
   }else ctx.body=await service.issue(scope);
   ctx.status=verify?200:201;
  }catch(e){
   const code=typeof e?.message==='string'&&/^NATIVE_[A-Z0-9_]+$/.test(e.message)?e.message:'NATIVE_EVIDENCE_UNAVAILABLE';
   const status=Number.isInteger(e?.status)&&e.status>=400&&e.status<500?e.status:code==='NATIVE_EVIDENCE_UNAVAILABLE'?503:409;
   reject(status,code);
  }
 };
 return {issue:handle(false),verify:handle(true)};
}
