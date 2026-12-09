import type { FederatedParticipation } from '../../api/federatedLearning'

export const ACTIVE_STATES = new Set(['starting', 'stopping', 'connecting', 'downloading_global', 'training', 'evaluating', 'preparing_update', 'uploading', 'waiting_aggregation'])
export const WAITING_STATES = new Set(['waiting_round', 'waiting_aggregation'])

// A read started before Start/Finish must not overwrite its newer response.
export function createClientSnapshotGuard() {
  let revision = 0
  return {
    beginRead: () => revision,
    invalidate: () => { revision += 1 },
    isCurrent: (ticket: number) => ticket === revision,
  }
}

export function isRunning(item: FederatedParticipation) {
  return item.runtime.sessionStatus
    ? ['active', 'stopping'].includes(item.runtime.sessionStatus)
    : ['starting', 'running', 'stopping'].includes(item.runtime.status) || ACTIVE_STATES.has(item.runtime.clientState)
}

export function isCompleted(item: FederatedParticipation) {
  return item.runtime.status === 'completed' || item.runtime.clientState === 'completed'
}

export function canStopClient(item: FederatedParticipation) {
  return item.runtime.sessionStatus
    ? item.runtime.sessionStatus === 'active'
    : item.runtime.status !== 'stopping' && (isRunning(item) || isCompleted(item) || ['failed', 'disconnected'].includes(item.runtime.status) || ACTIVE_STATES.has(item.runtime.clientState) || WAITING_STATES.has(item.runtime.clientState))
}
