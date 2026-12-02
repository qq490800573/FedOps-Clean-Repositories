// src/components/page_components/home/Lifecycle.tsx
import React from 'react';
import { Box, Typography } from '@mui/material';

import {
  Content,
  Eyebrow,
  Section,
  SectionHeading,
  SectionIntro,
  SoftPanel,
} from '@components/page_components/SitePrimitives';

const steps = [
  ['Create & Register', 'Prepare a local model and publish a Federated Task with an Initiative Model.'],
  ['Load & Join', 'Request access to a Task and prepare your approved release locally.'],
  ['Federated Learning', 'Train on local data and send model updates for aggregation.'],
  ['Global Model', 'Track the results of each Campaign as a new model version.'],
  ['Build & Serve', 'Pin model versions in an Agent Build, then use local chat or an API.'],
  ['Improve', 'Retrain a selected model, validate it, and build a new Agent revision.'],
];

const Lifecycle: React.FC = () => (
  <Section id="lifecycle">
    <Content>
      <SectionIntro>
        <Box>
          <Eyebrow variant="overline">The lifecycle</Eyebrow>
          <SectionHeading component="h2" variant="h2">
            Train together.
            <br />
            <span>Build on the result.</span>
          </SectionHeading>
        </Box>
        <Typography component="p" variant="body1">
          Federated learning creates a model you can use again. Agent Builds keep the selected versions fixed while new
          models are trained and evaluated.
        </Typography>
      </SectionIntro>
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: 'repeat(3,minmax(0,1fr))',
          gap: '1px',
          p: '1px',
          bgcolor: 'divider',
          mt: 5,
          '@media(max-width:850px)': { gridTemplateColumns: 'repeat(2,minmax(0,1fr))' },
          '@media(max-width:520px)': { gridTemplateColumns: '1fr' },
        }}
      >
        {steps.map(([title, description], index) => (
          <Box
            component="article"
            key={title}
            sx={{ p: 3.5, minHeight: 210, bgcolor: 'background.paper', '@media(max-width:520px)': { minHeight: 0 } }}
          >
            <Typography component="span" variant="subtitle2" color="primary.main">
              {String(index + 1).padStart(2, '0')}
            </Typography>
            <Typography component="h3" variant="h4" sx={{ mt: 3, mb: 1.5 }}>
              {title}
            </Typography>
            <Typography component="p" variant="body1" color="text.secondary" sx={{ lineHeight: 1.65 }}>
              {description}
            </Typography>
          </Box>
        ))}
      </Box>
      <SoftPanel
        sx={{
          display: 'flex',
          alignItems: 'center',
          gap: 2.5,
          p: 3,
          mt: 3,
          borderLeft: 3,
          borderColor: 'primary.main',
          borderRadius: 1,
          '@media(max-width:700px)': { display: 'block' },
        }}
      >
        <Typography component="strong" variant="subtitle1" sx={{ flexShrink: 0 }}>
          A new model. A deliberate update.
        </Typography>
        <Typography
          component="p"
          variant="body1"
          color="text.secondary"
          sx={{ m: 0, '@media(max-width:700px)': { mt: 1 } }}
        >
          A new Global Model does not silently replace a running Agent. Select the new version, validate it, and build a
          new revision.
        </Typography>
      </SoftPanel>
    </Content>
  </Section>
);

export default Lifecycle;
