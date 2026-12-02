// src/pages/ThemePreviewPage.tsx
// 적용된 테마의 팔레트·타이포를 그대로 시각화하는 개발용 페이지 (/theme).
// 모든 값을 useTheme()에서 읽으므로 theme.tsx를 어떤 방식으로 바꾸든 그 결과가 그대로 보인다.
// "비교" 스위치를 켜면 현재 main 색만으로 MUI가 자동 생성한 팔레트를 옆 열에 렌더한다.
import React, { useMemo, useState } from 'react';
import {
  Alert,
  Box,
  Button,
  Chip,
  Container,
  Divider,
  FormControlLabel,
  Paper,
  Slider,
  Stack,
  Switch,
  Typography,
} from '@mui/material';
import { createTheme, ThemeProvider, useTheme, Theme } from '@mui/material/styles';

import Header from '@components/page_components/Header';
import Footer from '@components/page_components/Footer';

const COLORS = ['primary', 'secondary', 'error', 'warning', 'info', 'success'] as const;
const SHADES = ['lighter', 'light', 'main', 'dark', 'darker'] as const;

type ColorName = (typeof COLORS)[number];

/** "#abc" / "#aabbcc" / "rgb(1, 2, 3)" → "#aabbcc" (표시용). 그 외는 원문. */
const toHex = (c?: string): string => {
  if (!c) return '—';
  if (c.startsWith('#')) {
    const h = c.slice(1).toLowerCase();
    return h.length === 3
      ? '#' +
          h
            .split('')
            .map((x) => x + x)
            .join('')
      : '#' + h;
  }
  const m = c.match(/rgba?\(\s*(\d+)\D+(\d+)\D+(\d+)/);
  if (!m) return c;
  return '#' + [m[1], m[2], m[3]].map((n) => Number(n).toString(16).padStart(2, '0')).join('');
};

const isColorString = (v: unknown): v is string => typeof v === 'string' && (v.startsWith('#') || v.startsWith('rgb'));

const Swatch: React.FC<{ label: string; value?: string; textColor?: string }> = ({ label, value, textColor }) => (
  <Box sx={{ minWidth: 88, flex: 1 }}>
    <Box
      sx={{
        height: 48,
        borderRadius: 1,
        border: '1px solid',
        borderColor: 'divider',
        bgcolor: value ?? 'transparent',
        color: textColor,
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        fontWeight: 600,
      }}
    >
      {textColor ? 'Aa' : value ? '' : '—'}
    </Box>
    <Typography variant="caption" display="block" sx={{ mt: 0.5, lineHeight: 1.3 }}>
      {label}
      <br />
      <Box component="span" sx={{ fontFamily: 'monospace', color: 'text.secondary' }}>
        {toHex(value)}
      </Box>
    </Typography>
  </Box>
);

const Section: React.FC<{ title: string; children: React.ReactNode }> = ({ title, children }) => (
  <Box sx={{ mb: 4 }}>
    <Typography variant="h5" gutterBottom>
      {title}
    </Typography>
    {children}
  </Box>
);

/** 테마 하나를 받아 팔레트·컴포넌트를 렌더. ThemeProvider 안에서 쓴다. */
const PaletteBoard: React.FC = () => {
  const theme = useTheme();
  const palette = theme.palette as unknown as Record<string, Record<string, string>>;

  return (
    <Box>
      <Section title="Palette colors">
        <Stack spacing={2}>
          {COLORS.map((name) => {
            const c = palette[name] ?? {};
            return (
              <Box key={name}>
                <Typography variant="subtitle2" sx={{ mb: 0.5, textTransform: 'uppercase' }}>
                  {name}
                </Typography>
                <Stack direction="row" spacing={1}>
                  {SHADES.map((s) => (
                    <Swatch key={s} label={s} value={c[s]} />
                  ))}
                  <Swatch label="contrastText" value={c.main} textColor={c.contrastText} />
                </Stack>
              </Box>
            );
          })}
        </Stack>
      </Section>

      <Section title="Semantic tokens">
        <Stack direction="row" spacing={1} flexWrap="wrap" useFlexGap>
          <Swatch label="text.primary" value={palette.text?.primary} />
          <Swatch label="text.secondary" value={palette.text?.secondary} />
          <Swatch label="text.disabled" value={palette.text?.disabled} />
          <Swatch label="background.default" value={palette.background?.default} />
          <Swatch label="background.paper" value={palette.background?.paper} />
          <Swatch label="divider" value={palette.divider as unknown as string} />
        </Stack>
      </Section>

      <Section title="Grey">
        <Stack direction="row" spacing={1} flexWrap="wrap" useFlexGap>
          {Object.entries(palette.grey ?? {})
            .filter(([k, v]) => !k.endsWith('Channel') && isColorString(v))
            .map(([k, v]) => (
              <Swatch key={k} label={k} value={v} />
            ))}
        </Stack>
      </Section>

      <Section title="Buttons (hover → dark)">
        <Stack spacing={1}>
          {COLORS.map((name) => (
            <Stack key={name} direction="row" spacing={1} alignItems="center">
              <Button variant="contained" color={name} sx={{ minWidth: 110 }}>
                {name}
              </Button>
              <Button variant="outlined" color={name} sx={{ minWidth: 110 }}>
                {name}
              </Button>
              <Button variant="text" color={name} sx={{ minWidth: 110 }}>
                {name}
              </Button>
            </Stack>
          ))}
        </Stack>
      </Section>

      <Section title="Alerts (standard → light 배경 / filled → main + contrastText)">
        <Stack spacing={1}>
          {(['error', 'warning', 'info', 'success'] as const).map((sev) => (
            <Stack key={sev} direction={{ xs: 'column', sm: 'row' }} spacing={1}>
              <Alert severity={sev} sx={{ flex: 1 }}>
                standard {sev}
              </Alert>
              <Alert severity={sev} variant="outlined" sx={{ flex: 1 }}>
                outlined {sev}
              </Alert>
              <Alert severity={sev} variant="filled" sx={{ flex: 1 }}>
                filled {sev}
              </Alert>
            </Stack>
          ))}
        </Stack>
      </Section>

      <Section title="Chips">
        <Stack direction="row" spacing={1} flexWrap="wrap" useFlexGap>
          {COLORS.map((name) => (
            <Chip key={`f-${name}`} label={name} color={name} />
          ))}
          {COLORS.map((name) => (
            <Chip key={`o-${name}`} label={name} color={name} variant="outlined" />
          ))}
        </Stack>
      </Section>

      <Section title="Typography">
        <Paper variant="outlined" sx={{ p: 2 }}>
          <Typography variant="h1">h1 — {theme.typography.h1.fontSize as string}</Typography>
          <Typography variant="h2">h2 — {theme.typography.h2.fontSize as string}</Typography>
          <Typography variant="h3">h3 — {theme.typography.h3.fontSize as string}</Typography>
          <Typography variant="h4">h4 — {theme.typography.h4.fontSize as string}</Typography>
          <Typography variant="h5">h5 — {theme.typography.h5.fontSize as string}</Typography>
          <Typography variant="h6">h6 — {theme.typography.h6.fontSize as string}</Typography>
          <Typography variant="subtitle1">subtitle1</Typography>
          <Typography variant="subtitle2">subtitle2</Typography>
          <Typography variant="body1">body1 — text.primary</Typography>
          <Typography variant="body2" color="text.secondary">
            body2 — text.secondary
          </Typography>
          <Typography variant="caption" display="block">
            caption
          </Typography>
          <Typography variant="caption" display="block" color="text.secondary" sx={{ mt: 1, fontFamily: 'monospace' }}>
            fontFamily: {theme.typography.fontFamily}
          </Typography>
        </Paper>
      </Section>
    </Box>
  );
};

const ThemePreviewPage: React.FC = () => {
  const appTheme = useTheme();
  const [compare, setCompare] = useState(false);
  const [tonalOffset, setTonalOffset] = useState(0.2);

  // 현재 테마의 primary/secondary main만 넘겨 MUI가 나머지를 자동 생성하게 한 비교용 테마.
  // error/warning/info/success·text·background는 MUI 기본값이 된다.
  const autoTheme: Theme = useMemo(
    () =>
      createTheme({
        palette: {
          primary: { main: appTheme.palette.primary.main },
          secondary: { main: appTheme.palette.secondary.main },
          tonalOffset,
        },
        typography: appTheme.typography,
      }),
    [appTheme, tonalOffset]
  );

  return (
    <>
      <Header />
      <Container maxWidth="xl" sx={{ flexGrow: 1, py: 4 }}>
        <Typography variant="h3" gutterBottom>
          Theme Preview
        </Typography>
        <Typography color="text.secondary" sx={{ mb: 2 }}>
          모든 값은 적용된 테마(<code>useTheme()</code>)에서 읽는다. 비교를 켜면 현재 <code>main</code>만으로 MUI가 자동
          생성한 팔레트를 오른쪽에 렌더한다.
        </Typography>

        <Paper variant="outlined" sx={{ p: 2, mb: 3 }}>
          <Stack direction={{ xs: 'column', md: 'row' }} spacing={3} alignItems={{ md: 'center' }}>
            <FormControlLabel
              control={<Switch checked={compare} onChange={(e) => setCompare(e.target.checked)} />}
              label="MUI 자동생성(main만 지정)과 나란히 비교"
            />
            <Box sx={{ minWidth: 280, opacity: compare ? 1 : 0.4 }}>
              <Typography variant="caption">
                tonalOffset = {tonalOffset.toFixed(2)} (light/dark 밝기 폭, MUI 기본 0.2)
              </Typography>
              <Slider
                size="small"
                min={0.05}
                max={0.5}
                step={0.05}
                value={tonalOffset}
                onChange={(_, v) => setTonalOffset(v as number)}
                disabled={!compare}
              />
            </Box>
          </Stack>
        </Paper>

        <Divider sx={{ mb: 3 }} />

        <Box
          sx={{
            display: 'grid',
            gridTemplateColumns: { xs: '1fr', lg: compare ? '1fr 1fr' : '1fr' },
            gap: 4,
          }}
        >
          <Box>
            <Typography variant="h4" gutterBottom>
              적용된 테마
            </Typography>
            <PaletteBoard />
          </Box>
          {compare && (
            <Box>
              <Typography variant="h4" gutterBottom>
                MUI 자동생성 (main만 지정, tonalOffset {tonalOffset.toFixed(2)})
              </Typography>
              <ThemeProvider theme={autoTheme}>
                <PaletteBoard />
              </ThemeProvider>
            </Box>
          )}
        </Box>
      </Container>
      <Footer />
    </>
  );
};

export default ThemePreviewPage;
