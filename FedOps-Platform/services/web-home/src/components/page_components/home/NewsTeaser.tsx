// src/components/page_components/home/NewsTeaser.tsx
import React from 'react';
import { Box, Typography } from '@mui/material';

import { NEWS } from '@src/config/links';
import { Content, Eyebrow, Section, SectionHeading, TextLink } from '@components/page_components/SitePrimitives';

const NewsTeaser: React.FC = () => (
  <Section id="news">
    <Content>
      <Box
        sx={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'end',
          gap: 2,
          mb: 4,
          '@media(max-width:520px)': { alignItems: 'start', flexDirection: 'column' },
        }}
      >
        <Box>
          <Eyebrow variant="overline">News &amp; updates</Eyebrow>
          <SectionHeading component="h2" variant="h2">
            What’s next for FedOps.
          </SectionHeading>
        </Box>
        <TextLink href={NEWS}>
          All news <span aria-hidden="true">→</span>
        </TextLink>
      </Box>
      <Box
        component="a"
        href={NEWS}
        sx={{
          display: 'grid',
          gridTemplateColumns: '150px 1fr 180px',
          gap: 4,
          alignItems: 'center',
          py: 3.75,
          borderTop: 1,
          borderBottom: 1,
          borderColor: 'secondary.light',
          color: 'text.primary',
          '&:hover': { bgcolor: 'secondary.lighter' },
          '&:hover h3': { color: 'primary.main' },
          '@media(max-width:700px)': { gridTemplateColumns: '1fr', gap: 1.5 },
        }}
      >
        <Typography
          component="span"
          variant="caption"
          color="primary.main"
          sx={{ fontWeight: 700, letterSpacing: '.08em' }}
        >
          NEWS &amp; UPDATES
        </Typography>
        <Box>
          <Typography component="h3" variant="h4" sx={{ mb: 1 }}>
            Follow FedOps development
          </Typography>
          <Typography component="p" variant="body1" color="text.secondary">
            Release information, documentation updates, and development progress.
          </Typography>
        </Box>
        <Typography
          component="span"
          variant="subtitle2"
          color="primary.main"
          sx={{ justifySelf: 'end', '@media(max-width:700px)': { justifySelf: 'start' } }}
        >
          Read news →
        </Typography>
      </Box>
    </Content>
  </Section>
);

export default NewsTeaser;
