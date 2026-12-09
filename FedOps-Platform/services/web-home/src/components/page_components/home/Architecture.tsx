// src/components/page_components/home/Architecture.tsx
import React from 'react';
import { Box, Typography } from '@mui/material';

import { CONSOLE, REGISTRY, doc } from '@src/config/links';
import ExternalLink from '@components/common/ExternalLink';
import { Content, Eyebrow, Section, SectionHeading, SectionIntro } from '@components/page_components/SitePrimitives';

const parts = [
  {
    number: '01 / COORDINATE',
    name: 'FedOps Console',
    description: 'Publish Tasks, approve participants, configure Campaigns, and monitor training.',
    href: CONSOLE,
    label: 'Open Console',
    external: true,
  },
  {
    number: '02 / WORK LOCALLY',
    name: 'Agent Studio',
    description: 'Prepare local data and models, join federated learning, and build your Agent.',
    href: doc('getting-started/'),
    label: 'Get started',
    external: false,
  },
  {
    number: '03 / TRAIN TOGETHER',
    name: 'FL Server',
    description: 'Coordinate training rounds and aggregate model updates into Global Models.',
    href: doc('task-owner/create-task/'),
    label: 'Read the guide',
    external: false,
  },
  {
    number: '04 / FIND & REUSE',
    name: 'Registry',
    description: 'Discover published Tasks and follow model versions back to their source.',
    href: REGISTRY,
    label: 'Open Registry',
    external: true,
  },
];

const Architecture: React.FC = () => (
  <Section id="architecture" sx={{ bgcolor: 'background.paper', color: 'text.primary', py: { xs: 5, md: 7 } }}>
    <Content sx={{ border: 1, borderColor: 'secondary.main', borderRadius: 3, p: { xs: 2.5, md: 4 } }}>
      <SectionIntro sx={{ '& > p': { color: 'text.secondary' } }}>
        <Box>
          <Eyebrow variant="overline" sx={{ color: 'primary.darker' }}>
            How it connects
          </Eyebrow>
          <SectionHeading
            component="h2"
            variant="h2"
            sx={{ color: 'text.primary', '& span': { color: 'primary.main' } }}
          >
            Shared coordination.
            <br />
            <span>Local execution.</span>
          </SectionHeading>
        </Box>
        <Typography component="p" variant="body1">
          Four components connect the workflow. Your workspace handles local data and execution; shared services
          coordinate participation and model reuse.
        </Typography>
      </SectionIntro>
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: 'repeat(4,minmax(0,1fr))',
          gap: '1px',
          border: 1,
          borderColor: 'primary.light',
          bgcolor: 'primary.light',
          '@media(max-width:850px)': { gridTemplateColumns: 'repeat(2,minmax(0,1fr))' },
          '@media(max-width:520px)': { gridTemplateColumns: '1fr' },
        }}
      >
        {parts.map((part) => (
          <Box
            component="article"
            key={part.number}
            sx={{
              display: 'flex',
              flexDirection: 'column',
              p: 3,
              minHeight: 270,
              bgcolor: 'background.paper',
              color: 'text.primary',
              '@media(max-width:850px)': { minHeight: 220 },
            }}
          >
            <Typography
              component="span"
              variant="caption"
              color="primary.main"
              sx={{ mb: 5, '@media(max-width:520px)': { mb: 2 } }}
            >
              {part.number}
            </Typography>
            <Typography component="h3" variant="h4" sx={{ mb: 1.5 }}>
              {part.name}
            </Typography>
            <Typography component="p" variant="body2" sx={{ color: 'text.secondary', lineHeight: 1.7, mb: 3 }}>
              {part.description}
            </Typography>
            {part.external ? (
              <Box
                component={ExternalLink}
                href={part.href}
                sx={{ color: 'primary.dark', fontWeight: 700, fontSize: 13, mt: 'auto' }}
              >
                {part.label}
              </Box>
            ) : (
              <Box
                component="a"
                href={part.href}
                sx={{ color: 'primary.dark', fontWeight: 700, fontSize: 13, mt: 'auto' }}
              >
                {part.label} <span aria-hidden="true">→</span>
              </Box>
            )}
          </Box>
        ))}
      </Box>
    </Content>
  </Section>
);

export default Architecture;
