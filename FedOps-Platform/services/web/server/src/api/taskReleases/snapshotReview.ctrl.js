// Fixed, operator-configured Studio upstream. Never proxy arbitrary URLs/headers.
export const makeSnapshotReview=(fetcher=fetch)=>async ctx=>{
 ctx.set('Cache-Control','private, no-store');
 const base=process.env.FEDOPS_STUDIO_REVIEW_URL;
 if(!base){ctx.status=503;ctx.body={code:'STUDIO_REVIEW_UPSTREAM_NOT_CONFIGURED'};return;}
 const token=ctx.cookies.get('access_token')||ctx.get('Authorization').replace(/^Bearer /,'');
 if(!token){ctx.status=401;ctx.body={code:'MAIN_SESSION_REQUIRED'};return;}
 try{
  const action=ctx.params.action; if(action&&!['approve','reject'].includes(action)){ctx.status=404;return;}
  const response=await fetcher(base.replace(/\/$/,'')+'/api/v1/main-snapshot-review/tasks/'+encodeURIComponent(ctx.params.taskId)+(action?'/'+action:''),{method:action?'POST':'GET',redirect:'error',signal:AbortSignal.timeout(30000),headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},...(action?{body:JSON.stringify(ctx.request.body)}:{})});
  ctx.status=response.status;ctx.body=await response.json();
 }catch{ctx.status=503;ctx.body={code:'SNAPSHOT_REVIEW_UPSTREAM_UNAVAILABLE'};}
};
export const snapshotReview=makeSnapshotReview();
