import React from 'react';
import { Chip, Stack, Tooltip, Typography } from '@mui/material';
import CheckCircleRoundedIcon from '@mui/icons-material/CheckCircleRounded';
import DesktopMacOutlinedIcon from '@mui/icons-material/DesktopMacOutlined';
import PhoneIphoneOutlinedIcon from '@mui/icons-material/PhoneIphoneOutlined';

const reasons = {
  'published-baseline-required': 'A published, validated Federated Task Baseline Release is required.',
  'runtime-not-compatible': 'This Task does not use the Agent Studio federated-learning Runtime contract.',
};

export function TaskClientCompatibilityLegend() {
  return (
    <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.5}
      alignItems={{ sm: 'center' }} sx={{ mt: -1, mb: 3 }} aria-label="Client compatibility guide">
      <Stack direction="row" spacing={0.75} alignItems="center">
        <CheckCircleRoundedIcon sx={{ color: 'primary.main', fontSize: 17 }} />
        <Typography variant="caption" color="text.secondary">Agent Studio compatible</Typography>
      </Stack>
      <Stack direction="row" spacing={0.75} alignItems="center" sx={{ color: '#737b86' }}>
        <PhoneIphoneOutlinedIcon sx={{ fontSize: 17 }} />
        <Typography variant="caption">OnDevice (Mobile) · Coming soon</Typography>
      </Stack>
    </Stack>
  );
}

export default function TaskClientCompatibility({ compatibility }) {
  const studio = compatibility?.agentStudio;
  const available = studio?.available === true;
  const detail = available
    ? `Federated Task Baseline ${studio.baselineVersion || ''} · Compatible published Release. Participation approval and local readiness are still required.`
    : reasons[studio?.reason] || 'Compatibility has not been confirmed for this Task.';
  return (
    <Stack direction="row" spacing={0.75} useFlexGap flexWrap="wrap" sx={{ mb: 2 }}
      aria-label="Supported clients">
      <Tooltip title={detail} arrow>
        <Chip size="small" icon={available ? <CheckCircleRoundedIcon /> : <DesktopMacOutlinedIcon />}
          label={available ? 'Agent Studio' : 'Agent Studio · Unconfirmed'}
          aria-label={available ? 'Agent Studio compatible' : 'Agent Studio compatibility not confirmed'}
          sx={available ? {
            color: 'primary.dark', backgroundColor: 'primary.light',
            '& .MuiChip-icon': { color: 'primary.main' },
          } : { color: '#737b86', backgroundColor: '#f4f5f7' }} />
      </Tooltip>
      <Tooltip title="Mobile support is not enabled yet. A validated ONNX/OnDevice contract will be required." arrow>
        <Chip size="small" variant="outlined" icon={<PhoneIphoneOutlinedIcon />}
          label="OnDevice · Coming soon" aria-label="OnDevice Mobile support coming soon"
          sx={{ color: '#737b86', borderColor: 'divider', '& .MuiChip-icon': { color: '#737b86' } }} />
      </Tooltip>
    </Stack>
  );
}
