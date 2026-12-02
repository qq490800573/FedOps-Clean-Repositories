import type { FederatedParticipation } from '../../api/federatedLearning'
import { useI18n } from '../../app/i18n'
import { Button } from '../../ui/UIKit'
import { canStopClient, isCompleted, isRunning } from './clientLifecycle'

interface Props {
  item: FederatedParticipation
  busy: 'start' | 'stop' | null
  readinessActive: boolean
  onOpenWorkspace: () => void
  onStart: () => void
  onStop: () => void
}

export default function ClientSessionActions({ item, busy, readinessActive, onOpenWorkspace, onStart, onStop }: Props) {
  const { t } = useI18n()
  const canStop = canStopClient(item)
  const stopping = busy === 'stop' || item.runtime.sessionStatus === 'stopping' || item.runtime.status === 'stopping'
  const showStop = busy !== 'start' && (stopping || canStop || isRunning(item))
  const startDisabled = Boolean(busy) || isRunning(item) || canStop || readinessActive
    || Boolean(item.unavailableReason) || !item.workspace.readyToStart

  return <>
    <Button variant="ghost" onClick={onOpenWorkspace}>{t('Open Workspace')}</Button>
    {showStop
      ? <Button variant="danger" disabled={Boolean(busy) || stopping || !canStop} onClick={onStop}>■ {t(stopping ? 'Stopping…' : isCompleted(item) ? 'Finish Client Session' : 'Stop Client')}</Button>
      : <Button variant="success" disabled={startDisabled} onClick={onStart}>▷ {t(busy === 'start' ? 'Starting…' : 'Start Client')}</Button>}
  </>
}
