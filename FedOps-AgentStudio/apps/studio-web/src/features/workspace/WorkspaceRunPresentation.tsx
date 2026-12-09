import type { ReactNode } from 'react'
import { C, SectionLabel } from '../../ui/UIKit'
/** Shared with Python Task Test: presentation only, no runtime or authority inference. */
export function WorkspaceSection({ title, children }: { title: string; children: ReactNode }) {
  return <section style={{ background: C.surface, border: `1px solid ${C.border}`, borderRadius: C.radius, padding: '12px 14px' }}><SectionLabel>{title}</SectionLabel>{children}</section>
}
export function RunFact({ label, value }: { label: string; value: ReactNode }) {
  return <div style={{ padding: '7px 8px', background: C.bg, border: `1px solid ${C.borderSubtle}`, borderRadius: 3 }}><div style={{ color: C.dim, fontSize: 9, textTransform: 'uppercase', letterSpacing: '.07em' }}>{label}</div><div style={{ color: C.muted, fontSize: 11, marginTop: 4, minHeight: 16, overflowWrap: 'anywhere' }}>{value}</div></div>
}
export function RunLog({ output, compact = false }: { output: string; compact?: boolean }) {
 return <pre aria-label="Detailed Logs" style={{ margin: 0, height: compact ? 105 : 290, overflow: 'auto', padding: 10, borderRadius: 4, background: '#1c1917', border: '1px solid #292524', color: '#d6d3d1', fontFamily: 'JetBrains Mono, monospace', fontSize: 11, lineHeight: 1.5, whiteSpace: 'pre-wrap' }}>{output}</pre>
}
