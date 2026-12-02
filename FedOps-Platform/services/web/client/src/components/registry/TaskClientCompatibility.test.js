import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import TaskClientCompatibility, { TaskClientCompatibilityLegend } from './TaskClientCompatibility';

test('compatible Studio has a named check; Mobile remains coming soon', () => {
  render(<TaskClientCompatibility compatibility={{ agentStudio: {
    available: true, baselineVersion: '0.19.1',
  }, onDevice: { available: false, status: 'planned' } }} />);
  const studio = screen.getByLabelText('Agent Studio compatible');
  expect(studio.querySelector('[data-testid="CheckCircleRoundedIcon"]')).not.toBeNull();
  expect(screen.getByLabelText('OnDevice Mobile support coming soon')).toBeInTheDocument();
  expect(screen.queryByText('OnDevice compatible')).not.toBeInTheDocument();
});
test('legacy/unknown responses do not invent a compatible check', () => {
  render(<TaskClientCompatibility />);
  expect(screen.queryByLabelText('Agent Studio compatible')).not.toBeInTheDocument();
  expect(screen.getByLabelText('Agent Studio compatibility not confirmed')).toBeInTheDocument();
});
test('the hover explanation distinguishes compatibility from permission/readiness', async () => {
  render(<TaskClientCompatibility compatibility={{ agentStudio: { available: true, baselineVersion: '0.19.1' } }} />);
  fireEvent.mouseOver(screen.getByLabelText('Agent Studio compatible'));
  expect(await screen.findByRole('tooltip')).toHaveTextContent('Participation approval and local readiness are still required');
});
test('legend explains both clients without offering an unimplemented action', () => {
  render(<TaskClientCompatibilityLegend />);
  expect(screen.getByText('Agent Studio compatible')).toBeInTheDocument();
  expect(screen.getByText('OnDevice (Mobile) · Coming soon')).toBeInTheDocument();
  expect(screen.queryByRole('button')).not.toBeInTheDocument();
});
