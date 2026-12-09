import React, {useCallback, useEffect, useRef, useState} from 'react';
import {Alert, Button, Paper, Stack, Typography, Box, Chip} from '@mui/material';
import client from '../../lib/api/client';
const date=value=>value?new Date(value).toLocaleString():'Not reported';
export default function DeviceDownloadRequestsPanel({taskId,release}) {
 const key=JSON.stringify([taskId,release?.releaseId]);const sequence=useRef(0);
 const [state,setState]=useState({key:null,data:null,error:'',busy:true});
 const current=state.key===key?state:{data:null,error:'',busy:true};
 const {data,error,busy}=current;const artifact=data?.artifact;
 const root=`/fedops/api/task-releases/tasks/${encodeURIComponent(taskId)}/model-access`;
 const load=useCallback(async()=>{if(!taskId)return;const ticket=++sequence.current;
  setState(previous=>({key,data:previous.key===key?previous.data:null,error:'',busy:true}));
  try{const result=(await client.get(root+(release?.releaseId?`?releaseId=${encodeURIComponent(release.releaseId)}`:''))).data;
   if(result.taskId&&result.taskId!==taskId)throw Error('Response Task identity does not match this card.');
   if(release?.releaseId&&result.releaseId!==release.releaseId)throw Error('Response Release identity does not match this card.');
   if(sequence.current===ticket)setState({key,data:result,error:'',busy:false});
  }catch(e){if(sequence.current===ticket)setState(previous=>({...previous,key,error:e.response?.data?.code||e.message||'Delivery status unavailable',busy:false}));}
 },[root,taskId,key,release?.releaseId]);
 useEffect(()=>{const guard=sequence;load();return()=>{guard.current++;};},[load]);
 return <Paper variant="outlined" sx={{p:2,mt:2}}><Stack spacing={2}>
  <Stack direction="row" justifyContent="space-between" alignItems="center"><Typography variant="h6">Android Artifact Status</Typography><Button disabled={busy} onClick={load}>Refresh status</Button></Stack>
  <Stack direction="row" spacing={1}><Chip size="small" label={busy?'Loading':error?'Unavailable':artifact?.status==='PUBLISHED'?'Published':artifact?.status||'Unavailable'} color={!error&&artifact?.status==='PUBLISHED'?'success':'default'}/><Typography variant="body2">Python Release remains {release?.status||'unchanged'}.</Typography></Stack>
  {error&&<Alert severity="error">Unavailable · {error}. Previous values are stale; authorization actions are disabled.</Alert>}
  {!busy&&!error&&artifact?.status==='NOT_PUBLISHED'&&<Alert severity="info">Not Published — prepare and publish Android artifacts in Studio. Python Release is unaffected.</Alert>}
  {artifact?.artifactSetId&&<Box sx={{display:'grid',gridTemplateColumns:{xs:'1fr',md:'1fr 1fr'},gap:1,overflowWrap:'anywhere'}}>
   <Typography variant="body2">Source: {artifact.sourceReleaseId} · R{artifact.revision}</Typography>
   <Typography variant="body2">ArtifactSet: {artifact.artifactSetId}</Typography>
   <Typography variant="body2">Snapshot: {artifact.snapshotReview?.status||'Not reported'}</Typography>
   <Typography variant="body2">Integrity: {artifact.integrity?.status||'Not reported'}</Typography>
   <Typography variant="body2">Minimum App ABI: {data?.runtimeRequirements?.androidApplicationAbi?.minimumVersion||'Unavailable'}</Typography>
   <Typography variant="body2">Updated: {date(artifact.updatedAt)}</Typography>
  </Box>}
  {data?.runtimeError&&<Alert severity="warning">Runtime contract unavailable · {data.runtimeError}</Alert>}
  <details><summary>Technical Details</summary><Typography component="pre" variant="caption" sx={{whiteSpace:'pre-wrap',overflowWrap:'anywhere'}}>{JSON.stringify({artifact,runtimeRequirements:data?.runtimeRequirements,reasonCodes:data?.reasonCodes},null,2)}</Typography></details>

 </Stack></Paper>;
}
