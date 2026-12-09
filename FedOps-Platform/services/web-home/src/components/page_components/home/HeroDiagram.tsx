// src/components/page_components/home/HeroDiagram.tsx
import React from 'react';
import { Box, Paper, Stack, Typography } from '@mui/material';
import { alpha, styled } from '@mui/material/styles';
import { visuallyHidden } from '@mui/utils';
import CloudOutlinedIcon from '@mui/icons-material/CloudOutlined';
import StorageOutlinedIcon from '@mui/icons-material/StorageOutlined';
import DnsOutlinedIcon from '@mui/icons-material/DnsOutlined';
import LaptopMacOutlinedIcon from '@mui/icons-material/LaptopMacOutlined';
import MemoryOutlinedIcon from '@mui/icons-material/MemoryOutlined';
import ViewInArOutlinedIcon from '@mui/icons-material/ViewInArOutlined';
import DevicesOutlinedIcon from '@mui/icons-material/DevicesOutlined';
import PhoneIphoneOutlinedIcon from '@mui/icons-material/PhoneIphoneOutlined';
import SwapVertIcon from '@mui/icons-material/SwapVert';
import SyncAltIcon from '@mui/icons-material/SyncAlt';

type DiagramMode = 'silo' | 'device';

const DiagramFrame = styled('figure')(({ theme }) => ({
  margin: 0,
  minWidth: 0,
  color: theme.palette.text.primary,
  containerType: 'inline-size',
}));

const Panel = styled(Paper)(({ theme }) => ({
  border: `1px solid ${theme.palette.divider}`,
  borderRadius: 12,
  backgroundColor: theme.palette.background.paper,
  boxShadow: `0 8px 30px ${alpha(theme.palette.common.black, 0.08)}`,
})) as typeof Paper;

const IconBadge = styled(Box)(({ theme }) => ({
  display: 'grid',
  placeItems: 'center',
  flex: 'none',
  width: 42,
  height: 42,
  borderRadius: 10,
  color: theme.palette.primary.main,
  backgroundColor: alpha(theme.palette.primary.main, 0.09),
  '& svg': { fontSize: 29 },
}));

function DiagramHeading({ icon, title, subtitle }: { icon: React.ReactNode; title: string; subtitle: string }) {
  return (
    <Stack direction="row" alignItems="center" gap={1.5}>
      <IconBadge>{icon}</IconBadge>
      <Box minWidth={0}>
        <Typography component="h2" variant="h4" sx={{ mb: 0.25, '@container(max-width:440px)': { fontSize: 18 } }}>
          {title}
        </Typography>
        <Typography component="p" variant="caption" color="text.secondary">
          {subtitle}
        </Typography>
      </Box>
    </Stack>
  );
}

function ModelCards() {
  return (
    <Box sx={{ display: 'grid', gridTemplateColumns: 'repeat(2,minmax(0,1fr))', gap: 1, mt: 1.25 }}>
      {[
        { icon: <MemoryOutlinedIcon />, label: 'LLM / sLM' },
        { icon: <ViewInArOutlinedIcon />, label: 'Tool AI models' },
      ].map((item) => (
        <Box
          key={item.label}
          sx={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            gap: 0.75,
            minWidth: 0,
            p: 1,
            border: 1,
            borderColor: 'divider',
            borderRadius: 1,
            bgcolor: 'primary.lighter',
            '@container(max-width:580px)': { flexDirection: 'column' },
            '@container(max-width:440px)': { flexDirection: 'row' },
          }}
        >
          <Box sx={{ color: 'primary.main', '& svg': { display: 'block', fontSize: 23 } }}>{item.icon}</Box>
          <Typography component="span" variant="caption" sx={{ fontWeight: 700, textAlign: 'center' }}>
            {item.label}
          </Typography>
        </Box>
      ))}
    </Box>
  );
}

function WebServices({ mobile }: { mobile: boolean }) {
  return (
    <Panel component="div" sx={{ p: 2.25, '@container(max-width:580px)': { p: 1.75 } }}>
      <DiagramHeading
        icon={<CloudOutlinedIcon />}
        title="FedOps Web"
        subtitle="Manage Tasks, models & federated learning"
      />
      <Box sx={{ display: 'grid', gridTemplateColumns: 'repeat(2,minmax(0,1fr))', gap: 1.5, mt: 2 }}>
        <Paper
          variant="outlined"
          sx={{
            display: 'flex',
            alignItems: 'center',
            gap: 1.25,
            p: 1.5,
            minWidth: 0,
            borderColor: 'success.light',
            bgcolor: (theme) => alpha(theme.palette.success.main, 0.05),
            position: 'relative',
            '@container(max-width:440px)': { display: 'block', p: 1.25 },
          }}
        >
          <StorageOutlinedIcon color="success" sx={{ fontSize: 29, flexShrink: 0 }} />
          <Box>
            <Typography component="h3" variant="subtitle1">
              FedOps Registry
            </Typography>
            <Typography component="p" variant="caption" color="text.secondary">
              Model assets &amp; versions
            </Typography>
          </Box>
          {mobile && (
            <Typography
              component="span"
              variant="caption"
              color="primary.main"
              sx={{
                position: 'absolute',
                top: 3,
                right: 5,
                bgcolor: 'primary.lighter',
                borderRadius: 3,
                px: 0.75,
                fontWeight: 700,
                fontSize: 9,
              }}
            >
              Mobile-ready Tasks
            </Typography>
          )}
        </Paper>
        <Paper
          variant="outlined"
          sx={{
            display: 'flex',
            alignItems: 'center',
            gap: 1.25,
            p: 1.5,
            minWidth: 0,
            borderColor: 'secondary.main',
            bgcolor: (theme) => alpha(theme.palette.secondary.main, 0.09),
            '@container(max-width:440px)': { display: 'block', p: 1.25 },
          }}
        >
          <DnsOutlinedIcon color="secondary" sx={{ fontSize: 29, flexShrink: 0 }} />
          <Box>
            <Typography component="h3" variant="subtitle1">
              FedOps Server
            </Typography>
            <Typography component="p" variant="caption" color="text.secondary">
              Federated aggregation
            </Typography>
          </Box>
        </Paper>
      </Box>
    </Panel>
  );
}

function ModelLink({ mobile }: { mobile: boolean }) {
  return (
    <Stack
      direction="row"
      alignItems="center"
      justifyContent="center"
      gap={1}
      sx={{ height: 48, color: 'primary.darker' }}
    >
      <SwapVertIcon fontSize="small" />
      <Typography component="span" variant="caption">
        {mobile ? 'Tool AI access & updates' : 'Model access & updates'}
      </Typography>
    </Stack>
  );
}

function LocalTraining() {
  return (
    <Paper
      variant="outlined"
      sx={{
        display: 'flex',
        alignItems: 'center',
        gap: 1.25,
        mt: 1.25,
        p: 1.25,
        bgcolor: 'primary.lighter',
        borderColor: 'divider',
      }}
    >
      <StorageOutlinedIcon color="primary" sx={{ fontSize: 27, flexShrink: 0 }} />
      <Box>
        <Typography component="h3" variant="subtitle2">
          Local training · Your data
        </Typography>
        <Typography component="p" variant="caption" color="text.secondary">
          Data stays local
        </Typography>
      </Box>
    </Paper>
  );
}

function SiloEnvironment() {
  return (
    <Box
      sx={{
        display: 'grid',
        gridTemplateColumns: '140px 34px minmax(0,1fr)',
        gridTemplateAreas: '"app api studio"',
        alignItems: 'stretch',
        gap: 1,
        '@container(max-width:580px)': { gridTemplateColumns: '115px 28px minmax(0,1fr)', gap: 0.75 },
        '@container(max-width:440px)': {
          gridTemplateColumns: '1fr',
          gridTemplateAreas: '"studio" "api" "app"',
          gap: 0,
        },
      }}
    >
      <Panel component="div" sx={{ gridArea: 'studio', p: 2, minWidth: 0 }}>
        <DiagramHeading
          icon={<LaptopMacOutlinedIcon />}
          title="FedOps Agent Studio"
          subtitle="Build, train & serve locally"
        />
        <Paper variant="outlined" sx={{ mt: 1.75, p: 1.5, borderColor: 'divider' }}>
          <Typography component="h3" variant="subtitle1">
            Build Agent &amp; Serving
          </Typography>
          <ModelCards />
        </Paper>
        <LocalTraining />
      </Panel>
      <Stack
        alignItems="center"
        justifyContent="center"
        gap={0.5}
        sx={{
          gridArea: 'api',
          color: 'primary.darker',
          '@container(max-width:440px)': { flexDirection: 'row', height: 44 },
        }}
      >
        <SyncAltIcon sx={{ fontSize: 28, '@container(max-width:440px)': { transform: 'rotate(90deg)' } }} />
        <Typography component="span" variant="caption">
          API
        </Typography>
      </Stack>
      <Panel
        component="div"
        sx={{
          gridArea: 'app',
          display: 'flex',
          flexDirection: 'column',
          justifyContent: 'center',
          alignItems: 'center',
          gap: 1,
          p: 1.5,
          textAlign: 'center',
          '@container(max-width:440px)': { flexDirection: 'row', textAlign: 'left' },
        }}
      >
        <DevicesOutlinedIcon color="primary" sx={{ fontSize: 40 }} />
        <Box>
          <Typography component="h3" variant="subtitle2">
            Your Application
          </Typography>
          <Typography component="p" variant="caption" color="text.secondary">
            Use your Agents
            <br />
            via API
          </Typography>
        </Box>
      </Panel>
    </Box>
  );
}

function DeviceEnvironment() {
  return (
    <Panel
      component="div"
      sx={{ width: 'min(76%,520px)', mx: 'auto', p: 2, '@container(max-width:520px)': { width: '100%', p: 1.75 } }}
    >
      <DiagramHeading icon={<PhoneIphoneOutlinedIcon />} title="Mobile Device" subtitle="Run agents on device" />
      <Paper variant="outlined" sx={{ mt: 1.75, p: 1.5, borderColor: 'divider' }}>
        <Typography component="h3" variant="subtitle1">
          On-device AI Agent
        </Typography>
        <ModelCards />
      </Paper>
      <LocalTraining />
    </Panel>
  );
}

const HeroDiagram: React.FC<{ mode: DiagramMode }> = ({ mode }) => {
  const mobile = mode === 'device';
  return (
    <DiagramFrame aria-label={mobile ? 'FedOps cross-device architecture' : 'FedOps cross-silo architecture'}>
      <WebServices mobile={mobile} />
      <ModelLink mobile={mobile} />
      <Box sx={{ display: 'grid', alignItems: 'start', '& > *': { gridArea: '1 / 1', minWidth: 0 } }}>
        <Box aria-hidden={mobile} sx={{ visibility: mobile ? 'hidden' : 'visible' }}>
          <SiloEnvironment />
        </Box>
        <Box aria-hidden={!mobile} sx={{ visibility: mobile ? 'visible' : 'hidden' }}>
          <DeviceEnvironment />
        </Box>
      </Box>
      <Box
        component="figcaption"
        sx={{ mt: 1, minHeight: 16, textAlign: 'center', color: 'primary.darker', fontSize: 10 }}
      >
        {mobile ? (
          'Proposed mobile extension'
        ) : (
          <Box component="span" sx={visuallyHidden}>
            FedOps Web connects the Registry and federated aggregation Server to Agent Studio through model access and
            updates. Agent Studio trains on local data and combines language models with Tool AI models. Your
            application uses the Agent through API requests and responses.
          </Box>
        )}
      </Box>
    </DiagramFrame>
  );
};

export default HeroDiagram;
