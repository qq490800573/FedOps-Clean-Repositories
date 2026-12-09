import { createTheme } from '@mui/material/styles';

// Match services/web-home/src/theme: brand seeds, neutral palette and type scale.
// Home also uses the system sans-serif fallback when Public Sans is unavailable.
export const consoleTokens = {
  primary: '#006CEF',
  primaryDark: '#0053c9',
  primaryLight: '#e6f4ff',
  secondary: '#6EC1FD',
  canvas: '#fafafb',
  paper: '#ffffff',
  text: '#000000',
  muted: '#141414',
  border: '#f0f0f0',
  inputBorder: '#d9d9d9',
  fontFamily: 'Public Sans, sans-serif',
};

const t = consoleTokens;
const fedOpsTheme = createTheme({
  palette: {
    mode: 'light',
    primary: { main: t.primary, dark: t.primaryDark, light: t.primaryLight, contrastText: t.paper },
    secondary: { main: t.secondary, contrastText: t.text },
    background: { default: t.canvas, paper: t.paper },
    text: { primary: t.text, secondary: t.muted },
    divider: t.border,
  },
  shape: { borderRadius: 4 },
  typography: {
    fontFamily: t.fontFamily,
    fontWeightLight: 300,
    fontWeightRegular: 400,
    fontWeightMedium: 500,
    fontWeightBold: 600,
    h1: { fontSize: '2.375rem', fontWeight: 600, lineHeight: 1.21 },
    h2: { fontSize: '1.875rem', fontWeight: 600, lineHeight: 1.27 },
    h3: { fontSize: '1.5rem', fontWeight: 600, lineHeight: 1.33 },
    h4: { fontSize: '1.25rem', fontWeight: 600, lineHeight: 1.4 },
    h5: { fontSize: '1rem', fontWeight: 600, lineHeight: 1.5 },
    h6: { fontSize: '0.875rem', fontWeight: 400, lineHeight: 1.57 },
    body1: { fontSize: '0.875rem', lineHeight: 1.57 },
    body2: { fontSize: '0.75rem', lineHeight: 1.66 },
    subtitle1: { fontSize: '0.875rem', fontWeight: 600, lineHeight: 1.57 },
    subtitle2: { fontSize: '0.75rem', fontWeight: 500, lineHeight: 1.66 },
    caption: { fontSize: '0.75rem', lineHeight: 1.66 },
    button: { fontSize: '0.875rem', fontWeight: 500, textTransform: 'none' },
  },
  components: {
    MuiCssBaseline: {
      styleOverrides: {
        ':root': {
          '--fedops-canvas': t.canvas,
          '--fedops-surface': t.paper,
          '--fedops-text': t.text,
          '--fedops-muted': t.muted,
          '--fedops-border': t.border,
          '--fedops-accent': t.primary,
          '--fedops-accent-edge': t.primaryDark,
          '--fedops-accent-wash': t.primaryLight,
          '--fedops-font': t.fontFamily,
        },
        body: { backgroundColor: t.canvas },
      },
    },
    MuiAppBar: { styleOverrides: { root: { boxShadow: 'none', backgroundImage: 'none' } } },
    MuiPaper: { styleOverrides: { root: { backgroundImage: 'none' } } },
    MuiCard: {
      defaultProps: { variant: 'outlined' },
      styleOverrides: {
        root: { borderColor: t.border, boxShadow: 'none', transition: 'border-color 160ms ease' },
      },
    },
    MuiButton: {
      defaultProps: { disableElevation: true },
      styleOverrides: { root: { minHeight: 38, borderRadius: 4, paddingLeft: 16, paddingRight: 16 } },
    },
    MuiChip: { styleOverrides: { root: { fontWeight: 500 } } },
    MuiOutlinedInput: {
      styleOverrides: {
        root: {
          backgroundColor: t.paper,
          '& .MuiOutlinedInput-notchedOutline': { borderColor: t.inputBorder },
        },
      },
    },
    MuiTabs: { styleOverrides: { indicator: { height: 2 } } },
    MuiTab: { styleOverrides: { root: { minHeight: 44, textTransform: 'none', fontWeight: 500 } } },
  },
});

export default fedOpsTheme;
