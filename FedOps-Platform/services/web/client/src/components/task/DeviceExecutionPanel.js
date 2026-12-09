import React, {useCallback, useEffect, useState} from 'react';
import {Alert, Box, Button, Paper, Stack, Typography} from '@mui/material';
import client from '../../lib/api/client';

export default function DeviceExecutionPanel({taskId, rows: suppliedRows, onChanged, embedded = false}) {
  const [localItems, setItems] = useState([]), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  const items = suppliedRows ?? localItems;
  const root = `/fedops/api/task-releases/tasks/${encodeURIComponent(taskId)}/execution-authorizations`;
  const load = useCallback(async () => {
    if (suppliedRows !== undefined) { await onChanged?.(); return; }
    if (!taskId) return;
    setBusy(true); setError('');
    try {setItems((await client.get(root)).data.items || []);}
    catch (e) {setError(e.response?.data?.code || 'Execution reviews could not be loaded.');}
    finally {setBusy(false);}
  }, [root, taskId, suppliedRows, onChanged]);
  useEffect(() => {if (suppliedRows === undefined) load();}, [load, suppliedRows]);
  const act = async (row, action) => {
    const prompt = action === 'certify' ? 'Certify this device-reported verification after reviewing its evidence?'
      : action === 'authorize' ? 'Authorize this exact device/account/release to execute for 1 hour?'
        : 'Revoke execution for this device/account/release?';
    if (!window.confirm(`${prompt}\nDevice: ${row.binding.deviceId}\nParticipant: ${row.binding.participantId}\nRelease: ${row.binding.releaseId}\nBinding: ${row.bindingSha256}\nEvidence: ${row.evidenceSha256}`)) return;
    setBusy(true); setError('');
    const body = action === 'revoke' ? {bindingSha256: row.bindingSha256}
      : {bindingSha256: row.bindingSha256, evidenceSha256: row.evidenceSha256,
        ...(action === 'certify' ? {acknowledgeDeviceReportedEvidence: true} : {acknowledgeExecution: true, durationSeconds: 3600})};
    try {await client.post(`${root}/${encodeURIComponent(row.executionId)}/${action}`, body); await load();}
    catch (e) {setError(e.response?.data?.code || 'Execution review failed.');}
    finally {setBusy(false);}
  };
  return <Paper variant="outlined" sx={{p: 3, mt: 3}}>
    <Stack spacing={2}>
      <Typography variant={embedded ? "h6" : "h5"}>{embedded ? "Execution evidence — separate safety review" : "Device Execution Reviews"}</Typography>
      <Typography>Download authorization remains separate. Review device-reported verification, certify it, then explicitly approve execution for the displayed device and account.</Typography>
      <Button disabled={busy} onClick={load}>Refresh execution requests</Button>
      {error && <Alert severity="error">{error}</Alert>}
      {!items.length && <Alert severity="info">No device verification report submitted. No execution approval is available yet.</Alert>}
      {items.map(row => <Box key={row.executionId} sx={{border: '1px solid', borderColor: 'divider', p: 2, overflowWrap: 'anywhere'}}>
        <Typography fontWeight={600}>{row.status === 'authorized' && !row.executionAuthorized && new Date(row.expiresAt).getTime() <= Date.now() ? 'Expired (authorized grant)' : row.status} · {row.scopeValid ? 'Current scope verified' : row.scopeError}</Typography>
        <Typography>Execution ID: {row.executionId}</Typography>
        <Typography>Device: {row.binding.deviceId} · Participant: {row.binding.participantId}</Typography>
        <Typography>Release: {row.binding.releaseId} · Delivery: {row.binding.deliveryReleaseId}</Typography>
        {row.status === 'authorized' && !row.executionAuthorized && <Alert severity="info">Execution is not authorized. Submit verification again from Android to request a new review after expiry.</Alert>}
        <Typography>Execution binding SHA256: {row.bindingSha256}</Typography>
        <Typography>Artifact manifest SHA256: {row.binding.artifactSetManifestSha256}</Typography>
        <Typography>Account manifest SHA256: {row.binding.manifestSha256}</Typography>
        <Typography>Evidence SHA256: {row.evidenceSha256} · expires: {row.expiresAt || 'No grant'}</Typography>
        <details><summary>Verification evidence and audit</summary><pre style={{whiteSpace: 'pre-wrap'}}>{JSON.stringify({evidence: row.evidence, audit: row.audit}, null, 2)}</pre></details>
        <Stack direction="row" spacing={1} sx={{mt: 2}}>
          <Button disabled={busy || !row.scopeValid || row.status !== 'reported'} onClick={() => act(row, 'certify')}>Certify reviewed device</Button>
          <Button disabled={busy || !row.scopeValid || row.status !== 'certified'} onClick={() => act(row, 'authorize')}>Authorize Execution</Button>
          <Button color="warning" disabled={busy || row.status === 'revoked'} onClick={() => act(row, 'revoke')}>Revoke Execution</Button>
        </Stack>
      </Box>)}
    </Stack>
  </Paper>;
}
