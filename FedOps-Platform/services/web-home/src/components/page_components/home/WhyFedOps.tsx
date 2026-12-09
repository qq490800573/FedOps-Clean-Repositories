// src/components/page_components/home/WhyFedOps.tsx
import React from 'react';
import { Box, Typography } from '@mui/material';

import { Content, Eyebrow, Section, SectionHeading } from '@components/page_components/SitePrimitives';

const reasons = [
  ['Start with your models & data', 'Prepare code, connect local data, and train a model in Agent Studio.'],
  ['Coordinate learning together', 'Use Console to manage Tasks, participation, Campaigns, and training progress.'],
  [
    'Make models reusable',
    'Discover published Tasks and trace model versions back to their Releases and training runs in the Registry.',
  ],
  [
    'Bring models into an Agent',
    'Select the model versions for an Agent Build, validate it, and use local chat or a Serving API.',
  ],
  [
    'Keep improving deliberately',
    'Retrain a selected model, review the outcome, and create a new Agent revision when it is ready.',
  ],
];

const WhyFedOps: React.FC = () => (
  <Section id="whyfedops" sx={{ pb: 5 }}>
    <Content>
      <Eyebrow variant="overline">Federated learning operations</Eyebrow>
      <SectionHeading component="h2" variant="h2">
        Why FedOps?
      </SectionHeading>
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: 'repeat(6,minmax(0,1fr))',
          gap: '1px',
          mt: 5,
          p: '1px',
          bgcolor: 'divider',
          '@media(max-width:850px)': { gridTemplateColumns: 'repeat(2,minmax(0,1fr))' },
          '@media(max-width:520px)': { gridTemplateColumns: '1fr' },
        }}
      >
        {reasons.map(([title, description], index) => (
          <Box
            component="article"
            key={title}
            sx={{
              gridColumn: index > 2 ? 'span 3' : 'span 2',
              p: 3.5,
              bgcolor: 'background.paper',
              '@media(max-width:850px)': { gridColumn: index === reasons.length - 1 ? '1 / -1' : 'span 1' },
              '@media(max-width:520px)': { gridColumn: 'span 1' },
            }}
          >
            <Typography component="span" variant="subtitle2" color="primary.main">
              {String(index + 1).padStart(2, '0')}
            </Typography>
            <Typography component="h3" variant="h4" sx={{ mt: 3, mb: 1.5 }}>
              {title}
            </Typography>
            <Typography component="p" variant="body1" color="text.secondary" sx={{ lineHeight: 1.65, m: 0 }}>
              {description}
            </Typography>
          </Box>
        ))}
      </Box>
    </Content>
  </Section>
);

export default WhyFedOps;
