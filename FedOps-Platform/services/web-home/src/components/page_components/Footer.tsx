// src/components/page_components/Footer.tsx
import React from 'react';
import { Box, Typography } from '@mui/material';

import { BLOG, CONSOLE, DOCS, GITHUB, HOME, NEWS } from '@src/config/links';
import ExternalLink from '@components/common/ExternalLink';
import { Brand } from './Header';
import { Content } from './SitePrimitives';

const groups = [
  {
    label: 'Platform',
    links: [
      { label: 'Home', href: HOME },
      { label: 'Open Console ↗', href: CONSOLE, external: true },
    ],
  },
  {
    label: 'Learn & follow',
    links: [
      { label: 'Docs', href: DOCS },
      { label: 'Blog', href: BLOG },
      { label: 'News', href: NEWS },
    ],
  },
  {
    label: 'Community',
    links: [
      { label: 'GitHub ↗', href: GITHUB, external: true },
      { label: 'Flower Hub ↗', href: 'https://flower.ai/profile/gfedops/apps', external: true },
      { label: 'Gachon CCL ↗', href: 'https://sites.google.com/view/keylee', external: true },
    ],
  },
];

const Footer: React.FC = () => (
  <Box
    component="footer"
    sx={{ bgcolor: 'grey.50', color: 'text.primary', borderTop: 1, borderColor: 'divider', pt: 6 }}
  >
    <Content>
      <Box sx={{ display: 'flex', justifyContent: 'space-between', gap: 5, flexWrap: 'wrap', pb: 5 }}>
        <Box>
          <Brand />
          <Typography component="p" variant="body2" color="text.secondary" sx={{ mt: 1.5, lineHeight: 1.8 }}>
            Gachon University · Cognitive Computing Lab
            <br />
            Local intelligence. Shared progress.
          </Typography>
        </Box>
        <Box
          sx={{
            display: 'grid',
            gridTemplateColumns: 'repeat(3, minmax(0,1fr))',
            gap: { xs: 2, sm: 5 },
            width: { xs: '100%', md: 'auto' },
            '@media(max-width:520px)': { gridTemplateColumns: 'repeat(2, minmax(0,1fr))' },
          }}
        >
          {groups.map((group) => (
            <Box
              component="nav"
              aria-label={`${group.label} links`}
              key={group.label}
              sx={{ display: 'flex', flexDirection: 'column', gap: 1 }}
            >
              <Typography variant="subtitle2" sx={{ mb: 0.5 }}>
                {group.label}
              </Typography>
              {group.links.map((link) =>
                link.external ? (
                  <Box
                    component={ExternalLink}
                    key={link.label}
                    href={link.href}
                    arrow={false}
                    sx={{ color: 'text.secondary', fontSize: 12, '&:hover': { color: 'primary.main' } }}
                  >
                    {link.label}
                  </Box>
                ) : (
                  <Box
                    component="a"
                    key={link.label}
                    href={link.href}
                    sx={{ color: 'text.secondary', fontSize: 12, '&:hover': { color: 'primary.main' } }}
                  >
                    {link.label}
                  </Box>
                )
              )}
            </Box>
          ))}
        </Box>
      </Box>
      <Box sx={{ py: 2.5, borderTop: 1, borderColor: 'divider' }}>
        <Typography component="p" variant="caption" color="text.secondary">
          © 2026 Cognitive Computing Lab, Gachon University
        </Typography>
      </Box>
    </Content>
  </Box>
);

export default Footer;
