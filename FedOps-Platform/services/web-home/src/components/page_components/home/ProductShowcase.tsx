// src/components/page_components/home/ProductShowcase.tsx
import React, { useRef, useState } from 'react';
import { Box, ButtonBase, Paper, Typography } from '@mui/material';

import { asset } from '@assets/assets';
import { screens } from '@src/data/screens';
import { Content, Eyebrow, Section, SectionHeading } from '@components/page_components/SitePrimitives';

const ProductShowcase: React.FC = () => {
  const [selected, setSelected] = useState(0);
  const tabs = useRef<(HTMLButtonElement | null)[]>([]);
  const current = screens[selected];
  function onKeyDown(event: React.KeyboardEvent<HTMLButtonElement>, index: number) {
    const next: Record<string, number> = {
      ArrowRight: (index + 1) % screens.length,
      ArrowDown: (index + 1) % screens.length,
      ArrowLeft: (index - 1 + screens.length) % screens.length,
      ArrowUp: (index - 1 + screens.length) % screens.length,
      Home: 0,
      End: screens.length - 1,
    };
    if (!(event.key in next)) return;
    event.preventDefault();
    setSelected(next[event.key]);
    tabs.current[next[event.key]]?.focus();
  }

  return (
    <Section id="product" sx={{ bgcolor: 'grey.50', py: 3 }}>
      <Content
        sx={{
          display: 'grid',
          gridTemplateColumns: '360px minmax(0,1fr)',
          gridTemplateAreas: '"intro visual" "tabs visual"',
          columnGap: 4,
          alignItems: 'start',
          '@media(max-width:850px)': { display: 'block' },
        }}
      >
        <Box sx={{ gridArea: 'intro', mb: 2.5 }}>
          <Eyebrow variant="overline">Inside Agent Studio</Eyebrow>
          <SectionHeading component="h2" variant="h2" sx={{ fontSize: 'clamp(2rem,2.6vw,2.25rem)' }}>
            One workspace.
            <br />
            <span>From model to Agent.</span>
          </SectionHeading>
          <Typography
            component="p"
            variant="body1"
            color="text.secondary"
            sx={{ mt: 2, maxWidth: 460, lineHeight: 1.6 }}
          >
            Follow the work from a local project to a reusable model and an Agent Build. Each step stays connected to
            the Task and model versions behind it.
          </Typography>
        </Box>
        <Box
          role="tablist"
          aria-label="Agent Studio screens"
          sx={{
            gridArea: 'tabs',
            display: 'flex',
            flexDirection: 'column',
            gap: 0.25,
            '@media(max-width:850px)': { my: 2 },
          }}
        >
          {screens.map((screen, index) => (
            <ButtonBase
              key={screen.image}
              id={`product-tab-${index}`}
              ref={(node) => {
                tabs.current[index] = node;
              }}
              role="tab"
              aria-selected={index === selected}
              aria-controls="productPanel"
              tabIndex={index === selected ? 0 : -1}
              onClick={() => setSelected(index)}
              onKeyDown={(event) => onKeyDown(event, index)}
              sx={{
                display: 'block',
                width: '100%',
                textAlign: 'left',
                borderLeft: 3,
                borderColor: index === selected ? 'primary.main' : 'transparent',
                bgcolor: index === selected ? 'background.paper' : 'transparent',
                px: 1.75,
                py: 0.75,
                '&:hover': { bgcolor: 'background.paper' },
              }}
            >
              <Typography component="span" variant="subtitle2" sx={{ display: 'block' }}>
                {String(index + 1).padStart(2, '0')} · {screen.label}
              </Typography>
              <Typography component="span" variant="caption" color="text.secondary">
                {screen.subtitle}
              </Typography>
            </ButtonBase>
          ))}
        </Box>
        <Box sx={{ gridArea: 'visual', minWidth: 0 }}>
          <Paper
            component="figure"
            id="productPanel"
            role="tabpanel"
            aria-labelledby={`product-tab-${selected}`}
            tabIndex={0}
            variant="outlined"
            sx={{ m: 0, overflow: 'hidden', borderRadius: 1 }}
          >
            <Box
              aria-hidden="true"
              sx={{
                height: 33,
                bgcolor: 'grey.50',
                borderBottom: 1,
                borderColor: 'divider',
                display: 'flex',
                alignItems: 'center',
                px: 1.75,
                gap: 0.75,
              }}
            >
              <Box component="i" sx={{ width: 7, height: 7, borderRadius: '50%', bgcolor: 'grey.300' }} />
              <Box component="i" sx={{ width: 7, height: 7, borderRadius: '50%', bgcolor: 'grey.300' }} />
              <Box component="i" sx={{ width: 7, height: 7, borderRadius: '50%', bgcolor: 'grey.300' }} />
              <Typography component="span" variant="caption" color="text.secondary" sx={{ ml: 'auto' }}>
                FedOps Agent Studio
              </Typography>
            </Box>
            <Box
              component="img"
              src={asset(current.image)}
              alt={`${current.title} — FedOps 1.3 development screen`}
              width="1920"
              height="1080"
              loading="lazy"
              sx={{
                display: 'block',
                width: '100%',
                height: 'auto',
                aspectRatio: '16/9',
                objectFit: 'contain',
                bgcolor: 'background.paper',
              }}
            />
            <Box
              component="figcaption"
              sx={{ display: { xs: 'block', md: 'none' }, p: 2, borderTop: 1, borderColor: 'divider' }}
            >
              <Typography variant="subtitle1">{current.title}</Typography>
              <Typography variant="body2" color="text.secondary">
                {current.description}
              </Typography>
            </Box>
          </Paper>
          <Typography
            component="p"
            variant="caption"
            color="text.secondary"
            sx={{ display: { xs: 'block', md: 'none' }, mt: 1 }}
          >
            FedOps 1.3 development screens. Interfaces and workflows may change before release.
          </Typography>
        </Box>
      </Content>
    </Section>
  );
};

export default ProductShowcase;
