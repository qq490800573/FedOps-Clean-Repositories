// src/components/page_components/Header.tsx
import React, { useEffect, useState } from 'react';
import { AppBar, Box, Button, Chip, Typography } from '@mui/material';
import { useLocation } from 'react-router-dom';

import { asset } from '@assets/assets';
import { BLOG, CONSOLE, DOCS, HOME, NEWS } from '@src/config/links';
import { Content } from './SitePrimitives';

export const Brand: React.FC = () => (
  <Box
    component="a"
    href={HOME}
    aria-label="FedOps home"
    sx={{
      display: 'inline-flex',
      alignItems: 'center',
      gap: { xs: 0.75, sm: 1.25 },
      flexShrink: 0,
      color: 'text.primary',
      textDecoration: 'none',
    }}
  >
    <Box
      component="img"
      src={asset('fedops_icon.png')}
      alt=""
      sx={{ width: { xs: 30, sm: 36 }, height: { xs: 30, sm: 36 }, objectFit: 'contain' }}
    />
    <Typography
      component="span"
      variant="h4"
      sx={{ fontWeight: 800, letterSpacing: '-0.03em', fontSize: { xs: 18, sm: 24 } }}
    >
      FedOps
    </Typography>
  </Box>
);

const navigation = [
  { id: 'home', label: 'Home', href: HOME },
  { id: 'document', label: 'Docs', href: DOCS },
  { id: 'blog', label: 'Blog', href: BLOG },
  { id: 'news', label: 'News', href: NEWS },
];

const Header: React.FC = () => {
  const [open, setOpen] = useState(false);
  const { pathname } = useLocation();
  useEffect(() => {
    const onEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setOpen(false);
    };
    const desktop = window.matchMedia('(min-width:851px)');
    const onResize = () => {
      if (desktop.matches) setOpen(false);
    };
    document.addEventListener('keydown', onEscape);
    desktop.addEventListener('change', onResize);
    return () => {
      document.removeEventListener('keydown', onEscape);
      desktop.removeEventListener('change', onResize);
    };
  }, []);
  const section = pathname.startsWith('/document') ? 'document' : 'home';

  return (
    <AppBar
      component="header"
      position="sticky"
      color="inherit"
      elevation={0}
      sx={{
        bgcolor: 'background.paper',
        color: 'text.primary',
        borderBottom: 1,
        borderColor: 'divider',
        zIndex: 'appBar',
      }}
    >
      <Content
        sx={{ display: 'flex', alignItems: 'center', gap: { xs: 0.75, sm: 1.5 }, minHeight: 76, position: 'relative' }}
      >
        <Brand />
        <Chip
          label="1.3 beta"
          size="small"
          variant="outlined"
          color="primary"
          sx={{ bgcolor: 'primary.lighter', fontWeight: 700, '@media(max-width:520px)': { display: 'none' } }}
        />
        <Box
          component="nav"
          id="primary-navigation"
          aria-label="Primary navigation"
          sx={{
            display: 'flex',
            alignItems: 'center',
            alignSelf: 'stretch',
            ml: 'auto',
            mr: 2.5,
            gap: 3.5,
            '@media(max-width:850px)': {
              display: open ? 'flex' : 'none',
              position: 'absolute',
              top: 76,
              left: -20,
              right: -20,
              zIndex: 2,
              bgcolor: 'background.paper',
              borderBottom: 1,
              borderColor: 'divider',
              flexDirection: 'column',
              alignItems: 'stretch',
              gap: 0,
              p: 2,
              m: 0,
              boxShadow: 3,
            },
          }}
        >
          {navigation.map((item) => (
            <Box
              component="a"
              key={item.id}
              href={item.href}
              aria-current={item.id === section ? 'page' : undefined}
              onClick={() => setOpen(false)}
              sx={{
                display: 'inline-flex',
                alignItems: 'center',
                alignSelf: 'stretch',
                position: 'relative',
                color: item.id === section ? 'primary.main' : 'text.primary',
                textDecoration: 'none',
                fontSize: 13,
                fontWeight: 600,
                '&:hover': { color: 'primary.main' },
                '&[aria-current="page"]::after': {
                  content: '""',
                  position: 'absolute',
                  bottom: 0,
                  left: 0,
                  right: 0,
                  height: 3,
                  bgcolor: 'primary.main',
                },
                '@media(max-width:850px)': { minHeight: 44, '&[aria-current="page"]::after': { display: 'none' } },
              }}
            >
              {item.label}
            </Box>
          ))}
        </Box>
        <Button
          type="button"
          variant="outlined"
          color="primary"
          aria-controls="primary-navigation"
          aria-expanded={open}
          onClick={() => setOpen(!open)}
          sx={{
            display: 'none',
            ml: 'auto',
            '@media(max-width:850px)': { display: 'inline-flex' },
            '@media(max-width:520px)': { minWidth: 45, px: 0.75, fontSize: 10 },
          }}
        >
          {open ? 'Close' : 'Menu'}
        </Button>
        <Button
          variant="contained"
          color="primary"
          href={CONSOLE}
          target="_blank"
          rel="noopener noreferrer"
          sx={{
            minHeight: 40,
            whiteSpace: 'nowrap',
            fontWeight: 700,
            px: 2.25,
            '@media(max-width:520px)': { minWidth: 0, px: 1, fontSize: 10 },
          }}
        >
          Open Console{' '}
          <Box component="span" aria-hidden="true" sx={{ ml: { xs: 0.5, sm: 1.5 } }}>
            ↗
          </Box>
        </Button>
      </Content>
    </AppBar>
  );
};

export default Header;
