import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { ThemeProvider } from '@mui/material/styles';
import Header from './Header';
import theme from '../../theme/fedOpsTheme';

jest.mock('../../modules/user', () => ({ logout: () => ({ type: 'user/LOGOUT' }) }));
jest.mock('react-redux', () => ({
  useSelector: (select) => select({ user: { user: null } }),
  useDispatch: () => jest.fn(),
}));

beforeEach(() => {
  window.matchMedia = jest.fn(() => ({
    matches: false, addEventListener: jest.fn(), removeEventListener: jest.fn(),
  }));
});

test('Home brand has an unframed icon and matching menu typography', () => {
  render(<ThemeProvider theme={theme}><MemoryRouter initialEntries={['/fedops/console/registry']}><Header /></MemoryRouter></ThemeProvider>);
  const brand = screen.getByRole('link', { name: 'FedOps home' });
  expect(brand).toHaveAttribute('href', `${window.location.origin}/fedops/`);
  expect(new URL(brand.href).origin).toBe(window.location.origin);
  // The image is directly inside the brand link, not a framed Box.
  expect(brand.querySelector(':scope > img')).not.toBeNull();
  expect(screen.getByText('1.3 beta')).toBeInTheDocument();
  const registry = screen.getByRole('link', { name: 'Registry' });
  expect(registry).toHaveAttribute('aria-current', 'page');
  expect(registry).toHaveStyle({ fontSize: '13px', fontWeight: 600 });
  expect(screen.getByRole('link', { name: 'My Federated Tasks' }))
    .toHaveStyle({ fontSize: '13px', fontWeight: 600 });
});

test('mobile navigation toggles and closes on Escape', () => {
  render(<ThemeProvider theme={theme}><MemoryRouter><Header /></MemoryRouter></ThemeProvider>);
  // jsdom does not evaluate viewport media queries; visual visibility is checked in Chrome.
  fireEvent.click(screen.getByText('Menu'));
  expect(screen.getByText('Close')).toHaveAttribute('aria-expanded', 'true');
  fireEvent.keyDown(document, { key: 'Escape' });
  expect(screen.getByText('Menu')).toHaveAttribute('aria-expanded', 'false');
});
