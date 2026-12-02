import React, { act } from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import TaskHubContent from './TaskHubContent';

jest.mock('@uiw/react-md-editor', () => () => null);
jest.mock('react-markdown', () => ({ children }) => <div>{children}</div>);
jest.mock('remark-gfm', () => () => {});
jest.mock('react-chartjs-2', () => ({ Line: () => null }));

const task = {
  title: 'mnist', slug: 'mnist', summary: 'Test Task', owner: { handle: 'owner' },
  visibility: 'public', registryStatus: 'published', currentPublishedReleaseId: 'release-1',
};
const renderTask = (props = {}) => render(
  <MemoryRouter><TaskHubContent task={task} {...props} /></MemoryRouter>,
);

test('centers the whole Task hub in a bounded reading width', () => {
  const { container } = renderTask();
  expect(container.firstChild).toHaveStyle({
    width: '100%', maxWidth: '1200px', marginLeft: 'auto', marginRight: 'auto',
  });
});

test('removes the header shortcut but keeps the files tab and locked access notice', () => {
  renderTask();
  expect(screen.queryByRole('button', { name: 'Files & versions', exact: true })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('tab', { name: 'Files & versions', exact: true }));
  expect(screen.getByRole('tab', { name: 'Files & versions' })).toHaveAttribute('aria-selected', 'true');
  expect(screen.queryByRole('button', { name: 'Download' })).not.toBeInTheDocument();
  expect(screen.getByText(/Join.*Federated Learning.*access/i)).toBeInTheDocument();
});

test('keeps owner management and authorized model downloads through the files tab', async () => {
  const model = { id: 'model-1', name: 'global.safetensors', version: 1 };
  const onDownloadModel = jest.fn().mockResolvedValue();
  renderTask({ task: { ...task, permissions: { canDownloadModels: true, canManage: true } },
    models: [model], onDownloadModel });
  expect(screen.queryByRole('button', { name: 'Use Model', exact: true })).not.toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Manage Federated Task' }))
    .toHaveAttribute('href', '/fedops/console/task/mnist');
  expect(screen.getByRole('button', { name: 'Browse files & versions' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('tab', { name: 'Files & versions', exact: true }));
  await act(async () => fireEvent.click(screen.getByRole('button', { name: 'Download', exact: true })));
  await waitFor(() => expect(onDownloadModel).toHaveBeenCalledWith(model));
  expect(onDownloadModel).toHaveBeenCalledTimes(1);
});

test('keeps authorized Task file downloads through the lower access card', async () => {
  const file = { id: 'file-1', name: 'README.md', path: 'README.md', kind: 'documentation' };
  const onDownloadFile = jest.fn().mockResolvedValue();
  renderTask({ task: { ...task, permissions: { canDownloadModels: true } },
    files: [file], onDownloadFile });
  fireEvent.click(screen.getByRole('button', { name: 'Browse files & versions' }));
  expect(screen.getByRole('tab', { name: 'Files & versions' })).toHaveAttribute('aria-selected', 'true');
  await act(async () => fireEvent.click(screen.getByRole('button', { name: 'Download', exact: true })));
  await waitFor(() => expect(onDownloadFile).toHaveBeenCalledWith(file));
  expect(onDownloadFile).toHaveBeenCalledTimes(1);
});

test('keeps all Registry sections and participation action after layout changes', () => {
  const onRequestParticipation = jest.fn();
  renderTask({
    task: { ...task, permissions: { canRequestParticipation: true } },
    isAuthenticated: true,
    onRequestParticipation,
  });
  expect(screen.getAllByRole('tab').map((tab) => tab.textContent)).toEqual([
    'Federated Task Card', 'Training', 'Files & versions', 'Data & Setup',
    'Community & usage', 'My Participation',
  ]);
  fireEvent.click(screen.getByRole('button', { name: 'Join Federated Learning', exact: true }));
  expect(onRequestParticipation).toHaveBeenCalledTimes(1);
});

test('keeps busy participation disabled and completed training visible', () => {
  renderTask({
    task: { ...task, permissions: { canRequestParticipation: true } },
    isAuthenticated: true,
    onRequestParticipation: jest.fn(),
    participationBusy: true,
    activity: { run: { status: 'completed', currentRound: 2, totalRounds: 2, progressPercent: 100 } },
  });
  expect(screen.getByRole('button', { name: 'Join Federated Learning', exact: true })).toBeDisabled();
  expect(screen.getByText('Completed')).toBeInTheDocument();
  expect(screen.getByText('100%')).toBeInTheDocument();
  expect(screen.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '100');
});
