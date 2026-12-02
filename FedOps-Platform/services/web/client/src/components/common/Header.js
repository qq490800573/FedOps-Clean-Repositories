import React, { useEffect, useState } from 'react';
import { useDispatch, useSelector } from 'react-redux';
import { Link, useLocation } from 'react-router-dom';
import { AppBar, Box, Button, Chip, Stack, Typography } from '@mui/material';
import { logout } from '../../modules/user';
import { loginPathFor } from '../../lib/authNavigation';
import logo from '../../img/fedops_icon.png';

const pages = [
  { name: 'Registry', path: '/fedops/console/registry', aliases: ['/fedops/console/tasks'] },
  { name: 'My Federated Tasks', path: '/fedops/console/task' },
];

// Mirror Home's Brand, Content, header and navigation styles without importing
// its separate MUI 6 application. Authentication stays owned by Console.
const Header = () => {
  const user = useSelector((state) => state.user.user);
  const dispatch = useDispatch();
  const location = useLocation();
  const [open, setOpen] = useState(false);
  const loginPath = loginPathFor(location.pathname + location.search + location.hash);
  const accountLabel = user?.handle ? '@' + user.handle : user?.organization || user?.username;

  useEffect(() => { setOpen(false); }, [location.pathname]);
  useEffect(() => {
    const onEscape = (event) => { if (event.key === 'Escape') setOpen(false); };
    const desktop = window.matchMedia('(min-width:851px)');
    const onResize = () => { if (desktop.matches) setOpen(false); };
    document.addEventListener('keydown', onEscape);
    desktop.addEventListener('change', onResize);
    return () => {
      document.removeEventListener('keydown', onEscape);
      desktop.removeEventListener('change', onResize);
    };
  }, []);

  const isActive = (page) => [page.path, ...(page.aliases || [])].some(
    (path) => location.pathname === path || location.pathname.startsWith(path + '/'),
  );

  return (
    <AppBar
      component="header"
      position="sticky"
      color="inherit"
      elevation={0}
      sx={{ bgcolor: 'background.paper', color: 'text.primary', borderBottom: 1, borderColor: 'divider', zIndex: 'appBar' }}
    >
      <Box sx={{
        width: { xs: 'calc(100% - 40px)', sm: 'calc(100% - 64px)' },
        maxWidth: 1240, mx: 'auto', display: 'flex', alignItems: 'center',
        gap: { xs: 0.75, sm: 1.5 }, minHeight: 76, position: 'relative',
      }}>
        <Box
          component="a"
          href={`${window.location.origin}/fedops/`}
          aria-label="FedOps home"
          sx={{
            display: 'inline-flex', alignItems: 'center', gap: { xs: 0.75, sm: 1.25 },
            flexShrink: 0, color: 'text.primary', textDecoration: 'none',
          }}
        >
          <Box
            component="img"
            src={logo}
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
        <Chip
          label="1.3 beta"
          size="small"
          variant="outlined"
          color="primary"
          sx={{ bgcolor: 'primary.light', fontWeight: 700, '@media(max-width:520px)': { display: 'none' } }}
        />
        <Box
          component="nav"
          id="primary-navigation"
          aria-label="Primary navigation"
          sx={{
            display: 'flex', alignItems: 'center', alignSelf: 'stretch',
            position: 'absolute', left: '50%', transform: 'translateX(-50%)',
            top: 0, bottom: 0, gap: 3.5,
            '@media(max-width:850px)': {
              display: open ? 'flex' : 'none', position: 'absolute',
              top: 76, bottom: 'auto', left: -20, right: -20, transform: 'none', zIndex: 2,
              bgcolor: 'background.paper', borderBottom: 1, borderColor: 'divider',
              flexDirection: 'column', alignItems: 'stretch', gap: 0, p: 2, m: 0, boxShadow: 3,
            },
          }}
        >
          {pages.map((page) => (
            <Box
              component={Link}
              key={page.name}
              to={page.path}
              aria-current={isActive(page) ? 'page' : undefined}
              onClick={() => setOpen(false)}
              sx={{
                display: 'inline-flex', alignItems: 'center', alignSelf: 'stretch',
                position: 'relative', color: isActive(page) ? 'primary.main' : 'text.primary',
                textDecoration: 'none', fontSize: 13, fontWeight: 600,
                '&:hover': { color: 'primary.main' },
                '&[aria-current="page"]::after': {
                  content: '""', position: 'absolute', bottom: 0, left: 0, right: 0,
                  height: 3, bgcolor: 'primary.main',
                },
                '@media(max-width:850px)': { minHeight: 44, '&[aria-current="page"]::after': { display: 'none' } },
              }}
            >
              {page.name}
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
            display: 'none', ml: 'auto',
            '@media(max-width:850px)': { display: 'inline-flex' },
            '@media(max-width:520px)': { minWidth: 45, px: 0.75, fontSize: 10 },
          }}
        >
          {open ? 'Close' : 'Menu'}
        </Button>
        {user ? (
          <Stack direction="row" spacing={1.5} alignItems="center" sx={{ ml: 'auto', '@media(max-width:850px)': { ml: 0 } }}>
            <Typography variant="body2" noWrap sx={{ maxWidth: { xs: 100, lg: 160 }, '@media(max-width:1000px)': { display: 'none' } }}>
              {accountLabel}
            </Typography>
            <Button
              variant="outlined"
              onClick={() => { setOpen(false); dispatch(logout()); }}
              sx={{ minHeight: 40, whiteSpace: 'nowrap', fontWeight: 700, '@media(max-width:520px)': { minWidth: 0, px: 1, fontSize: 10 } }}
            >
              Logout
            </Button>
          </Stack>
        ) : (
          <Button
            component={Link}
            to={loginPath}
            variant="contained"
            color="primary"
            sx={{ ml: 'auto', minHeight: 40, whiteSpace: 'nowrap', fontWeight: 700, px: 2.25, '@media(max-width:850px)': { ml: 0 }, '@media(max-width:520px)': { minWidth: 0, px: 1, fontSize: 10 } }}
          >
            Login
          </Button>
        )}
      </Box>
    </AppBar>
  );
};

export default Header;
