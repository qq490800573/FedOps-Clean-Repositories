// src/components/page_components/home/StartingPoints.tsx
import React from 'react';
import { Box, Typography } from '@mui/material';

import { doc } from '@src/config/links';
import {
  BorderedCard,
  Content,
  Eyebrow,
  Section,
  SectionHeading,
  TextLink,
} from '@components/page_components/SitePrimitives';

const paths = [
  {
    role: 'FOR TASK OWNERS',
    title: (
      <>
        Bring a model.
        <br />
        Start a shared Task.
      </>
    ),
    description: 'Prepare your local project, create an Initiative Model, and publish a Task for others to join.',
    label: 'Create a Federated Task',
    href: doc('task-owner/'),
  },
  {
    role: 'FOR PARTICIPANTS',
    title: (
      <>
        Find a Task.
        <br />
        Contribute locally.
      </>
    ),
    description: 'Request access to a published Task and train with your own data from Agent Studio.',
    label: 'Join federated learning',
    href: doc('participant/'),
  },
];

const StartingPoints: React.FC = () => (
  <Section id="start" sx={{ bgcolor: 'grey.50', py: { xs: 8, md: 12 } }}>
    <Content>
      <Eyebrow variant="overline">Choose your starting point</Eyebrow>
      <SectionHeading component="h2" variant="h2">
        Your next step with FedOps.
      </SectionHeading>
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: 'repeat(2,minmax(0,1fr))',
          gap: 2.75,
          mt: 5,
          '@media(max-width:700px)': { gridTemplateColumns: '1fr' },
        }}
      >
        {paths.map((path) => (
          <BorderedCard component="article" key={path.role} sx={{ px: 4.25, py: 4.75 }}>
            <Typography component="span" variant="overline" color="primary.main">
              {path.role}
            </Typography>
            <Typography component="h3" variant="h3" sx={{ mt: 3, mb: 2 }}>
              {path.title}
            </Typography>
            <Typography component="p" variant="body1" color="text.secondary" sx={{ maxWidth: 480, mb: 2 }}>
              {path.description}
            </Typography>
            <TextLink href={path.href}>
              {path.label} <span aria-hidden="true">→</span>
            </TextLink>
          </BorderedCard>
        ))}
      </Box>
    </Content>
  </Section>
);

export default StartingPoints;
