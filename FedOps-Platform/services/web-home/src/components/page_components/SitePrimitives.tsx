// src/components/page_components/SitePrimitives.tsx
import { Box, Paper, Typography } from '@mui/material';
import { alpha, styled } from '@mui/material/styles';

export const SiteShell = styled(Box)(({ theme }) => ({
  minHeight: '100vh',
  display: 'flex',
  flexDirection: 'column',
  backgroundColor: theme.palette.background.paper,
  color: theme.palette.text.primary,
  fontFamily: theme.typography.fontFamily,
  '& main': { flex: 1 },
  '& a': { textDecoration: 'none' },
  '& img': { maxWidth: '100%' },
}));

export const SkipLink = styled('a')(({ theme }) => ({
  position: 'fixed',
  top: -80,
  left: 20,
  zIndex: theme.zIndex.tooltip + 1,
  padding: theme.spacing(1.5),
  color: theme.palette.text.primary,
  backgroundColor: theme.palette.background.paper,
  '&:focus': { top: 10 },
}));

export const Content = styled('div')(({ theme }) => ({
  width: 'calc(100% - 64px)',
  maxWidth: 1240,
  marginInline: 'auto',
  [theme.breakpoints.down('sm')]: { width: 'calc(100% - 40px)' },
}));

export const Section = styled('section')(({ theme }) => ({
  paddingBlock: theme.spacing(11),
  [theme.breakpoints.down('sm')]: { paddingBlock: theme.spacing(7) },
}));

export const Eyebrow = styled(Typography)(({ theme }) => ({
  display: 'block',
  marginBottom: theme.spacing(2.25),
  color: theme.palette.primary.main,
  fontSize: '0.75rem',
  fontWeight: 700,
  letterSpacing: '0.15em',
  textTransform: 'uppercase',
})) as typeof Typography;

export const SectionHeading = styled(Typography)(({ theme }) => ({
  margin: 0,
  fontSize: 'clamp(2rem, 3.4vw, 3.2rem)',
  fontWeight: 700,
  lineHeight: 1.13,
  letterSpacing: '-0.04em',
  color: theme.palette.text.primary,
  '& span': { color: theme.palette.primary.main },
})) as typeof Typography;

export const SectionIntro = styled('div')(({ theme }) => ({
  display: 'grid',
  gridTemplateColumns: '1.05fr .95fr',
  gap: theme.spacing(8),
  alignItems: 'end',
  marginBottom: theme.spacing(5),
  '& > p': { maxWidth: 490, margin: 0, color: theme.palette.text.secondary, lineHeight: 1.7 },
  [theme.breakpoints.down('md')]: { gap: theme.spacing(4) },
  [theme.breakpoints.down('sm')]: { gridTemplateColumns: '1fr', gap: theme.spacing(2) },
}));

export const TextLink = styled('a')(({ theme }) => ({
  display: 'inline-flex',
  alignItems: 'center',
  gap: theme.spacing(1),
  color: theme.palette.primary.main,
  fontSize: '0.875rem',
  fontWeight: 700,
  textDecoration: 'none',
  '&:hover': { textDecoration: 'underline' },
}));

export const BorderedCard = styled(Paper)(({ theme }) => ({
  border: `1px solid ${theme.palette.divider}`,
  borderRadius: theme.shape.borderRadius,
  backgroundColor: theme.palette.background.paper,
  boxShadow: 'none',
})) as typeof Paper;

export const SoftPanel = styled(Box)(({ theme }) => ({
  backgroundColor: alpha(theme.palette.primary.main, 0.045),
}));
