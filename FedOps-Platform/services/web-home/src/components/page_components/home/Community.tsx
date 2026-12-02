// src/components/page_components/home/Community.tsx
import React from 'react';
import { Box, Button, Stack, Typography } from '@mui/material';

import { doc } from '@src/config/links';
import { Content, SectionHeading } from '@components/page_components/SitePrimitives';

const Community: React.FC = () => (
  <Box
    component="section"
    id="joincommunity"
    sx={{ bgcolor: 'secondary.light', color: 'text.primary', py: 7.5, textAlign: 'center' }}
  >
    <Content>
      <SectionHeading component="h2" variant="h2" sx={{ color: 'text.primary' }}>
        Join our Community!
      </SectionHeading>
      <Typography component="p" variant="body1" sx={{ maxWidth: 620, mx: 'auto', mt: 1.75, color: 'text.secondary' }}>
        Join us on our journey to make federated approaches available to everyone.
      </Typography>
      <Stack direction="row" gap={1.5} flexWrap="wrap" justifyContent="center" sx={{ mt: 3.75 }}>
        <Button
          variant="contained"
          color="primary"
          href="https://join.slack.com/t/fedopshq/shared_invite/zt-3h73abys7-ms07FlAVG7EP2108BzevcA"
          target="_blank"
          rel="noopener noreferrer"
        >
          Join our Slack ↗
        </Button>
        <Button variant="outlined" color="primary" href={doc('getting-started/')}>
          Read the Getting Started guide →
        </Button>
      </Stack>
    </Content>
  </Box>
);

export default Community;
