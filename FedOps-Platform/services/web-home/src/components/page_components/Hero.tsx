// src/components/page_components/Hero.tsx
import React, { useState } from 'react';
import { Box, Button, Stack, ToggleButton, ToggleButtonGroup, Typography } from '@mui/material';
import HubOutlinedIcon from '@mui/icons-material/HubOutlined';
import PhoneIphoneOutlinedIcon from '@mui/icons-material/PhoneIphoneOutlined';
import { alpha } from '@mui/material/styles';

import { CONSOLE, doc } from '@src/config/links';
import HeroDiagram from '@components/page_components/home/HeroDiagram';
import { Content, Eyebrow } from './SitePrimitives';

type DiagramMode = 'silo' | 'device';

const Hero: React.FC = () => {
  const [diagramMode, setDiagramMode] = useState<DiagramMode>('silo');
  return (
    <Box
      component="section"
      sx={{
        position: 'relative',
        bgcolor: 'secondary.light',
        color: 'text.primary',
        '&::after': {
          content: '""',
          position: 'absolute',
          inset: 'auto 0 0',
          height: '62%',
          pointerEvents: 'none',
          background: (theme) =>
            `linear-gradient(to bottom, ${alpha(theme.palette.background.paper, 0)} 0%, ${alpha(theme.palette.background.paper, 0.06)} 20%, ${alpha(theme.palette.background.paper, 0.25)} 45%, ${alpha(theme.palette.background.paper, 0.6)} 70%, ${alpha(theme.palette.background.paper, 0.9)} 88%, ${theme.palette.background.paper} 100%)`,
        },
      }}
    >
      <Content
        sx={{
          position: 'relative',
          zIndex: 1,
          display: 'grid',
          gridTemplateColumns: 'minmax(0,.8fr) minmax(0,1.2fr)',
          alignItems: 'center',
          gap: 4.5,
          pt: 6,
          pb: 20,
          '@media(max-width:850px)': { gridTemplateColumns: '1fr', gap: 4, pt: 5, pb: 19 },
          '@media(max-width:520px)': { pt: 4, pb: 18 },
        }}
      >
        <Box>
          <Eyebrow
            variant="overline"
            sx={{
              color: 'primary.darker',
              mb: 2.75,
              fontSize: '0.875rem',
              letterSpacing: '.08em',
              textTransform: 'none',
            }}
          >
            FedOps — Federated AI AgentOps
          </Eyebrow>
          <Typography
            component="h1"
            variant="h1"
            sx={{
              fontSize: 'clamp(2rem,3.45vw,2.8rem)',
              lineHeight: 1.12,
              letterSpacing: '-.05em',
              fontWeight: 700,
              '@media(max-width:520px)': { fontSize: 'clamp(1.85rem,7.4vw,2.5rem)' },
            }}
          >
            Build Agents.
            <br />
            <Box component="span" sx={{ color: 'primary.darker' }}>
              Federate Intelligence.
            </Box>
            <br />
            Improve Continuously.
          </Typography>
          <Typography component="p" variant="body1" sx={{ mt: 3, mb: 3, maxWidth: 620, lineHeight: 1.7 }}>
            <Box component="strong">FedOps 1.3</Box> connects local AI development, federated learning, versioned model
            assets, and Agent delivery in one governed lifecycle. Organizations learn together while raw data remains
            under each participant’s control.
          </Typography>
          <Stack direction="row" flexWrap="wrap" gap={1.5}>
            <Button variant="contained" color="primary" href={doc('getting-started/')} sx={{ minHeight: 46 }}>
              Get Started{' '}
              <Box component="span" aria-hidden="true" sx={{ ml: 1.5 }}>
                →
              </Box>
            </Button>
            <Button
              variant="outlined"
              href={CONSOLE}
              target="_blank"
              rel="noopener noreferrer"
              sx={{
                minHeight: 46,
                color: 'primary.darker',
                borderColor: 'primary.main',
                '&:hover': { borderColor: 'primary.dark', bgcolor: (theme) => alpha(theme.palette.primary.main, 0.08) },
              }}
            >
              FedOps Console{' '}
              <Box component="span" aria-hidden="true" sx={{ ml: 1.5 }}>
                ↗
              </Box>
            </Button>
          </Stack>
        </Box>
        <Box sx={{ minWidth: 0 }}>
          <ToggleButtonGroup
            size="small"
            exclusive
            value={diagramMode}
            onChange={(_event, value: DiagramMode | null) => {
              if (value) setDiagramMode(value);
            }}
            aria-label="Federated learning diagram view"
            sx={{
              display: 'flex',
              justifyContent: 'flex-end',
              mb: 1,
              gap: 0.75,
              '& .MuiToggleButton-root': {
                color: 'primary.darker',
                border: 1,
                borderColor: 'primary.main',
                borderRadius: 1,
                px: 1.25,
                py: 0.5,
                fontSize: 11,
                fontWeight: 700,
                textTransform: 'none',
              },
              '& .MuiToggleButton-root.Mui-selected': {
                bgcolor: 'background.paper',
                color: 'primary.darker',
                '&:hover': { bgcolor: 'background.paper' },
              },
              '& .MuiToggleButton-root:not(.Mui-selected):hover': {
                bgcolor: (theme) => alpha(theme.palette.primary.main, 0.08),
              },
              '@media(max-width:520px)': { '& .MuiToggleButton-root span': { display: 'none' } },
            }}
          >
            <ToggleButton value="silo" aria-label="Cross-silo diagram">
              <HubOutlinedIcon sx={{ fontSize: 18, mr: 0.5 }} />
              <span>Cross-silo</span>
            </ToggleButton>
            <ToggleButton value="device" aria-label="Cross-device diagram">
              <PhoneIphoneOutlinedIcon sx={{ fontSize: 18, mr: 0.5 }} />
              <span>Cross-device</span>
            </ToggleButton>
          </ToggleButtonGroup>
          <HeroDiagram mode={diagramMode} />
        </Box>
      </Content>
    </Box>
  );
};

export default Hero;
