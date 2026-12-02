import React from 'react';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import PublicTasksPage from './PublicTasksPage';
import * as tasksAPI from '../lib/api/tasks';

jest.mock('../components/hooks/useAuth', () => {
  const user = { username: 'owner@example.com' };
  return () => user;
});
jest.mock('../components/common/Header', () => () => <header>FedOps Console</header>);
jest.mock('../lib/api/tasks', () => ({ listPublicTasks: jest.fn() }));

test('Registry cards display backend compatibility without changing their destination', async () => {
  tasksAPI.listPublicTasks.mockResolvedValue({ data: [
    { id: 'owner/modern', slug: 'modern', owner: { handle: 'owner' }, title: 'Modern Task',
      registryStatus: 'published', clientCompatibility: { agentStudio: { available: true, baselineVersion: '0.19.1' } } },
    { id: 'owner/legacy', slug: 'legacy', owner: { handle: 'owner' }, title: 'Legacy Task' },
  ] });
  render(<MemoryRouter><PublicTasksPage /></MemoryRouter>);
  expect(await screen.findByText('Modern Task')).toBeInTheDocument();
  expect(screen.getByLabelText('Agent Studio compatible')).toBeInTheDocument();
  expect(screen.getByLabelText('Agent Studio compatibility not confirmed')).toBeInTheDocument();
  expect(screen.getAllByLabelText('OnDevice Mobile support coming soon')).toHaveLength(2);
  expect(screen.getByRole('link', { name: /Modern Task/ }))
    .toHaveAttribute('href', '/fedops/console/registry/owner/modern');
  expect(tasksAPI.listPublicTasks).toHaveBeenCalledTimes(1);
});
