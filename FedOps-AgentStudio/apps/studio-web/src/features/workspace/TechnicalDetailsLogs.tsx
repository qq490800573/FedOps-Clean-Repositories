import { useCallback, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { Button } from '../../ui/UIKit'
export type LogLevel = 'INFO' | 'PASS' | 'WARNING' | 'BLOCKED' | 'ERROR'
export interface OperationLog {time: string; stage: string; level: LogLevel; code: string; message: string}
const sensitive = /cookie|password|passwd|token|authorization|credential|secret|api[-_]?key|approval[-_]?keys?|private[-_]?keys?|auth[-_]?keys?/i
export function redactDetails(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(redactDetails)
  if (value && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, sensitive.test(key) ? '[REDACTED]' : redactDetails(item)]))
  if (typeof value !== 'string') return value
  return value.replace(/([\"']?[A-Za-z0-9_-]*(?:cookie|password|passwd|token|authorization|secret|api[-_]?keys?|approval[-_]?keys?|private[-_]?keys?|auth[-_]?keys?)[A-Za-z0-9_-]*[\"']?\s*[:=]\s*)[^\r\n]*/gi, '$1[REDACTED]')
    .replace(/((?:set-cookie|cookie|authorization)\s*:\s*)[^\r\n]*/gi, '$1[REDACTED]')
    .replace(/(?:Bearer|Basic)\s+[A-Za-z0-9+\/_.=:-]+/gi, '[REDACTED]')
    .replace(/([\"']?(?:set-cookie|cookie|password|passwd|token|authorization|secret|api[-_]?key|approval[-_]?key)[\"']?\s*[:=]\s*)(?:"[^"\n]*"|'[^'\n]*'|[^\s;,]+)/gi, '$1[REDACTED]')
    .replace(/(https?:\/\/)[^\s/@]+:[^\s/@]+@/gi, '$1[REDACTED]@')
    .replace(/([?&](?:token|key|password|secret|signature|authorization)=)[^&#\s]*/gi, '$1[REDACTED]')
}
export function useOperationLogs(scope: string) {
  const current = useRef({scope, logs: [] as OperationLog[]})
  const [, render] = useState(0)
  if (current.current.scope !== scope) current.current = {scope, logs: []}
  const add = useCallback((level: LogLevel, stage: string, code: string, message: string) => {
    if (current.current.scope !== scope) return
    const next = redactDetails({time: new Date().toISOString(), level, stage, code, message}) as OperationLog
    const last = current.current.logs.at(-1)
    if (last && ['level', 'stage', 'code', 'message'].every(key => last[key as keyof OperationLog] === next[key as keyof OperationLog])) return
    current.current.logs = [...current.current.logs.slice(-199), next]
    render(value => value + 1)
  }, [scope])
  return {logs: current.current.logs, add}
}
export default function TechnicalDetailsLogs({logs, details, children}: {logs: OperationLog[]; details?: unknown; children?: ReactNode}) {
  const [copyStatus, setCopyStatus] = useState('')
  const text = JSON.stringify(redactDetails({events: logs, details}), null, 2)
  async function copyLogs() {
    const focused = document.activeElement as HTMLElement | null
    try {
      if (navigator.clipboard?.writeText) await navigator.clipboard.writeText(text)
      else {
        const input = document.createElement('textarea')
        input.value = text; input.setAttribute('readonly', ''); input.style.position = 'fixed'; input.style.opacity = '0'
        document.body.append(input)
        try {input.select(); if (!document.execCommand('copy')) throw Error('Copy unavailable')}
        finally {input.remove(); focused?.focus()}
      }
      setCopyStatus('Logs copied.')
    } catch {setCopyStatus('Copy failed. Select the visible logs to copy.')}
  }
  return <details className="technical-logs"><summary>Technical Details &amp; Logs</summary>
    <p className="muted">This page session only. Refresh reads current server state; these events are not a persistent audit history.</p>
    <Button variant="ghost" onClick={() => void copyLogs()}>Copy Logs</Button>
    {copyStatus && <p role="status">{copyStatus}</p>}
    <pre aria-label="Operation logs">{logs.length ? logs.map(log => `${log.time} ${log.level} ${log.stage} ${log.code} ${log.message}`).join('\n') : 'No operations recorded in this page session.'}</pre>
    {details !== undefined && <pre aria-label="Full source identity">{JSON.stringify(redactDetails(details), null, 2)}</pre>}
    {children}
  </details>
}
