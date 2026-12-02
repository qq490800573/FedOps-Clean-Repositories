import fs from 'fs';
import path from 'path';
import theme, { consoleTokens } from './fedOpsTheme';

test('Console matches the Home brand seeds and typography', () => {
  const home = fs.readFileSync(path.resolve(__dirname, '../../../../web-home/src/theme/theme.tsx'), 'utf8');
  expect(home).toContain("primary: '" + consoleTokens.primary + "'");
  expect(home).toContain("secondary: '" + consoleTokens.secondary + "'");
  expect(home).toContain("Typography('" + theme.typography.fontFamily + "')");
  expect(theme.typography.h3.fontSize).toBe('1.5rem');
  expect(theme.palette.primary.contrastText).toBe('#ffffff');
  expect(theme.palette.background.default).toBe('#fafafb');
});

test('plain CSS and MUI share a single palette', () => {
  expect(theme.components.MuiCssBaseline.styleOverrides[':root']['--fedops-accent'])
    .toBe(theme.palette.primary.main);
  const css = fs.readFileSync(path.join(__dirname, '../index.css'), 'utf8');
  expect(css).not.toMatch(/#[0-9a-f]{3,8}/i);
  expect(css).toContain('var(--fedops-font');
});
