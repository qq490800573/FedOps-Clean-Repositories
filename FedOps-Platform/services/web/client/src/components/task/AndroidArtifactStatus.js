// Registry publication status is independent of delivery and execution authorization.
import React, {useCallback, useEffect, useRef, useState} from 'react';
import {Alert, Button, Chip, CircularProgress, Divider, Paper, Stack, Typography} from '@mui/material';
import client from '../../lib/api/client';
import {loadRegistryPublicationStatus} from './registryPublicationStatus';

const display = value => value == null ? 'Not exposed by API' : String(value);

const AndroidArtifactStatus = ({taskId, release}) => {
  const releaseId = release?.releaseId;
  const revision = release?.revision;
  const modelVersionId = release?.model?.modelVersionId || release?.modelVersionId;
  const generation = useRef(0);
  const [result,setResult] = useState(null);
  const [loading,setLoading] = useState(false);
  const [error,setError] = useState('');

  const refresh = useCallback(async () => {
    const current = ++generation.current;
    setLoading(true); setError(''); setResult(null);
    try {
      if (!taskId || !releaseId || !modelVersionId || !Number.isSafeInteger(revision))
        throw Error('Task, Release or Model identity unavailable.');
      const scope = {taskId,releaseId,revision,modelVersionId:String(modelVersionId),platform:'android'};
      const next = await loadRegistryPublicationStatus(
        (path, config)=>client.get(path, config), scope, ()=>current===generation.current,
      );
      if (next && current===generation.current) setResult(next);
    } catch (failure) {
      if (current !== generation.current) return;
      const http = failure?.response?.status;
      const code = failure?.response?.data?.code;
      const safeCode = typeof code === 'string' && /^[A-Z][A-Z0-9_]{1,100}$/.test(code) ? `: ${code}` : '';
      setError(http === 401 || http === 403 ? `Artifact status access denied (HTTP ${http}).` :
        http ? `Artifact status unavailable (HTTP ${http})${safeCode}.` :
        failure instanceof Error ? failure.message : 'Artifact status unavailable.');
    } finally {
      if (current === generation.current) setLoading(false);
    }
  },[taskId,releaseId,revision,modelVersionId]);
  useEffect(()=>{void refresh(); return ()=>{generation.current+=1;};},[refresh]);

  return (
    <Paper variant="outlined" sx={{mt:1.5,p:2,bgcolor:'background.default'}}>
      <Stack direction="row" justifyContent="space-between" alignItems="center" spacing={1}>
        <Typography variant="subtitle2">Android Artifact Status</Typography>
        <Button size="small" onClick={()=>void refresh()} disabled={loading}>Refresh status</Button>
      </Stack>
      <Divider sx={{my:1.25}} />
      {loading && <Stack direction="row" spacing={1} alignItems="center"><CircularProgress size={16}/><Typography variant="body2">Checking Registry status and file integrity...</Typography></Stack>}
      {!loading && error && <Alert severity="warning">Unavailable: {error}</Alert>}
      {!loading && !error && result?.kind === 'absent' && <Stack spacing={1}>
        <Chip size="small" label="Not Published" sx={{width:'fit-content'}} />
        <Typography variant="body2">No published Android ArtifactSet was found for this Release.</Typography>
        <Typography variant="caption" color="text.secondary">Source Release: {display(releaseId)}</Typography>
      </Stack>}
      {!loading && !error && result?.kind === 'legacy' && <Stack spacing={0.7}>
        <Chip size="small" label="Published (legacy binding)" color="success" sx={{width:'fit-content'}} />
        <Typography variant="body2">Source Release: {display(releaseId)}</Typography>
        <Typography variant="body2" sx={{overflowWrap:'anywhere'}}>ArtifactSet: {display(result.artifactSetId)}</Typography>
        <Typography variant="body2">Runtime Provider: {display(result.runtimeProviderId)}</Typography>
        <Typography variant="caption" color="text.secondary">Legacy Release binding; independent Registry publication not found. Device compatibility and execution require separate verification.</Typography>
      </Stack>}
      {!loading && !error && result?.kind === 'published' && <Stack spacing={1}>
        <Chip size="small" label="Published" color="success" sx={{width:'fit-content'}} />
        <Typography variant="body2">Source Revision: R{revision} · {result.items.length} ArtifactSet(s)</Typography>
        <Typography variant="body2" sx={{overflowWrap:'anywhere'}}>Source Release: {display(releaseId)}</Typography>
        {result.items.map(item=><Paper key={item.artifactSetId} variant="outlined" sx={{p:1,overflowWrap:'anywhere'}}>
          <Stack spacing={0.5}>
            <Typography variant="body2">ArtifactSet: {item.artifactSetId}</Typography>
            <Typography variant="body2">Runtime: {item.runtimeProviderId} · {item.runtimeVersion} · {item.capabilityProfile}</Typography>
            <Typography variant="body2">Files verified: {item.fileCount}/{item.fileCount}</Typography>
            <Typography variant="body2">Integrity: {item.integrityStatus} · {item.verificationLevel}</Typography>
            <Typography variant="body2">Manifest: {item.manifestStatus} · schema {item.schemaVersion}</Typography>
            <Typography variant="caption">Manifest SHA256: {item.manifestSha256}</Typography>
            <Typography variant="caption">Snapshot: {item.snapshotDigest}</Typography>
            <Typography variant="caption">Published: {display(item.publishedAt)} · Checked: {display(item.checkedAt)}</Typography>
          </Stack>
        </Paper>)}
        <Typography variant="caption" color="text.secondary">Independent Registry publication. Device Delivery: not evaluated. Device Certification: not certified. Execution: not authorized.</Typography>
      </Stack>}
    </Paper>
  );
};
export default AndroidArtifactStatus;
