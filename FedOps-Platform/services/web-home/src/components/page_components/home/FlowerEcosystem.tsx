// src/components/page_components/home/FlowerEcosystem.tsx
import React from 'react';
import { Box, Typography } from '@mui/material';

import { asset } from '@assets/assets';
import { flowerProfile } from '@src/data/flowerProfile';
import ExternalLink from '@components/common/ExternalLink';
import { BorderedCard, Content, Section, SectionHeading } from '@components/page_components/SitePrimitives';

const logos = [
  ['tum.png', 'Technical University of Munich'],
  ['mit.png', 'Massachusetts Institute of Technology'],
  ['harvard.png', 'Harvard University'],
  ['cambridge.png', 'University of Cambridge'],
  ['owkin.png', 'Owkin'],
  ['mozilla.png', 'Mozilla'],
  ['jpmorgan.png', 'J.P. Morgan'],
  ['bankingcircle.png', 'Banking Circle'],
  ['nhs.png', 'NHS'],
  ['gachon.png', 'Gachon University'],
];

const metrics = [
  {
    label: 'FLOWER HUB',
    title: 'Apps others can reuse.',
    link: flowerProfile.profileUrl,
    linkText: 'View @gfedops apps',
    values: [
      ['Created Apps', String(flowerProfile.createdApps)],
      ['Total Stars', String(flowerProfile.totalStars)],
    ],
  },
  {
    label: 'FLOWERTUNE',
    title: 'Public fine-tuning results.',
    link: 'https://flower.ai/benchmarks/llm-leaderboard',
    linkText: 'View leaderboard',
    values: [
      ['General NLP', 'Rank 02'],
      ['Medical', 'Rank 04'],
    ],
  },
];

const FlowerEcosystem: React.FC = () => (
  <Section id="ecosystem" sx={{ pt: 3.5, pb: 5 }}>
    <Content>
      <SectionHeading component="h2" variant="h2" sx={{ fontSize: 'clamp(1.65rem,2.5vw,2.25rem)', mb: 2.75 }}>
        Built with Flower. <Box component="span">Extended by Gachon CCL.</Box>
      </SectionHeading>
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: 'repeat(2,minmax(0,1fr))',
          gap: 1.75,
          '@media(max-width:700px)': { gridTemplateColumns: '1fr' },
        }}
      >
        {metrics.map((item) => (
          <BorderedCard
            component="article"
            key={item.label}
            sx={{
              display: 'flex',
              flexDirection: 'column',
              gap: 1.5,
              p: 3.25,
              minWidth: 0,
              minHeight: { xs: 190, md: 215 },
            }}
          >
            <Box
              sx={{
                display: 'flex',
                alignItems: 'baseline',
                justifyContent: 'space-between',
                gap: 1.5,
                flexWrap: 'wrap',
              }}
            >
              <Typography component="span" variant="overline" color="primary.main" sx={{ letterSpacing: '.12em' }}>
                {item.label}
              </Typography>
              <Box
                component={ExternalLink}
                href={item.link}
                sx={{
                  display: 'inline-flex',
                  gap: 1,
                  alignItems: 'center',
                  color: 'primary.main',
                  fontSize: 11,
                  fontWeight: 700,
                  '&:hover': { textDecoration: 'underline' },
                }}
              >
                {item.linkText}
              </Box>
            </Box>
            <Typography component="h3" variant="h4">
              {item.title}
            </Typography>
            <Box component="dl" sx={{ display: 'flex', flexWrap: 'wrap', gap: 3.25, m: 0, mt: 'auto' }}>
              {item.values.map(([label, value]) => (
                <Box key={label} sx={{ display: 'flex', alignItems: 'baseline', gap: 0.75 }}>
                  <Typography
                    component="dd"
                    variant="h4"
                    color="primary.main"
                    sx={{ m: 0, fontVariantNumeric: 'tabular-nums' }}
                  >
                    {value}
                  </Typography>
                  <Typography component="dt" variant="caption" color="text.secondary">
                    {label}
                  </Typography>
                </Box>
              ))}
            </Box>
          </BorderedCard>
        ))}
      </Box>
      <Box sx={{ mt: 3, pt: 2.5, borderTop: 1, borderColor: 'divider' }}>
        <Box sx={{ display: 'flex', alignItems: 'end', justifyContent: 'space-between', gap: 2 }}>
          <Typography component="h3" variant="subtitle1">
            Organizations featured by Flower
          </Typography>
          <Box
            component={ExternalLink}
            href="https://flower.ai/"
            sx={{ color: 'primary.main', fontSize: 11, fontWeight: 700 }}
          >
            View Flower
          </Box>
        </Box>
        <Box
          aria-label="Organizations featured by Flower"
          sx={{
            display: 'grid',
            gridTemplateColumns: 'repeat(5,minmax(0,1fr))',
            gap: '1px',
            mt: 2,
            bgcolor: 'divider',
            '@media(max-width:700px)': {
              display: 'flex',
              gap: 0.75,
              overflowX: 'auto',
              bgcolor: 'transparent',
              pb: 1,
              scrollSnapType: 'x proximity',
            },
          }}
        >
          {logos.map(([file, name]) => (
            <Box
              key={file}
              sx={{
                display: 'grid',
                placeItems: 'center',
                minWidth: 0,
                minHeight: 60,
                p: 1,
                bgcolor: file === 'gachon.png' ? 'primary.lighter' : 'background.paper',
                '@media(max-width:700px)': {
                  flex: '0 0 132px',
                  border: 1,
                  borderColor: file === 'gachon.png' ? 'primary.main' : 'divider',
                  scrollSnapAlign: 'start',
                },
              }}
            >
              <Box
                component="img"
                src={asset(`partners/${file}`)}
                alt={name}
                width="300"
                height="150"
                loading="lazy"
                sx={{
                  display: 'block',
                  width: '100%',
                  maxWidth: 122,
                  maxHeight: 48,
                  height: 'auto',
                  objectFit: 'contain',
                  filter: file === 'gachon.png' ? 'none' : 'grayscale(1)',
                  opacity: file === 'gachon.png' ? 1 : 0.72,
                }}
              />
            </Box>
          ))}
        </Box>
      </Box>
    </Content>
  </Section>
);

export default FlowerEcosystem;
