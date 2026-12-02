import { useEffect, useState } from 'react'
import { addServer, listServers, type ServerProfile } from '../api/auth'
import FedOpsLogo from '../ui/FedOpsLogo'
import { C } from '../ui/UIKit'
import { useStudio } from './StudioProvider'
import { useI18n } from './i18n'

export default function SessionGate() {
  const studio = useStudio()
  const { t } = useI18n()
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [localError, setLocalError] = useState<string | null>(null)
  const [servers, setServers] = useState<ServerProfile[]>([])
  const [serverId, setServerId] = useState('main')
  const [adding, setAdding] = useState(false)
  const [serverName, setServerName] = useState('')
  const [serverUrl, setServerUrl] = useState('')
  const [allowHttp, setAllowHttp] = useState(false)
  const [savingServer, setSavingServer] = useState(false)
  const selected = servers.find(server => server.id === serverId)
  useEffect(() => {
    listServers().then(result => setServers(result.servers)).catch(error => setLocalError(String(error)))
  }, [])

  async function saveServer() {
    setSavingServer(true)
    setLocalError(null)
    try {
      const profile = await addServer(serverName, serverUrl, allowHttp)
      setServers((await listServers()).servers)
      setServerId(profile.id)
      setPassword('')
      setAdding(false)
    } catch (error) { setLocalError(error instanceof Error ? error.message : String(error)) }
    finally { setSavingServer(false) }
  }

  async function handleLogin(event: React.FormEvent) {
    event.preventDefault()
    setLocalError(null)
    try {
      await studio.login(username.trim(), password, serverId)
      setPassword('')
    } catch (cause) {
      setLocalError(cause instanceof Error ? cause.message : String(cause))
    }
  }

  return (
    <main style={{ width: '100%', height: '100%', background: C.bg, color: C.text, display: 'grid', placeItems: 'center' }}>
      <section style={{ width: 420, background: C.surface, border: `1px solid ${C.border}`, borderRadius: C.radius, padding: 28, boxShadow: C.shadow }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 9, marginBottom: 8 }}>
          <FedOpsLogo size={34} />
          <div style={{ fontFamily: 'Public Sans, sans-serif', color: C.text, fontSize: 22, fontWeight: 800, letterSpacing: '-0.03em' }}>
            FedOps Agent Studio
          </div>
        </div>
        <div style={{ fontFamily: 'Public Sans, sans-serif', color: C.muted, fontSize: 13, lineHeight: 1.6, marginBottom: 22 }}>
          {t('Sign in to use Registry, Workspace, and Federated Learning with your FedOps account.')}
        </div>

        <form onSubmit={handleLogin}>
          <label htmlFor="fedops-server">FedOps server</label>
          <select id="fedops-server" value={serverId} disabled={studio.sessionBusy || savingServer}
            onChange={event => { setServerId(event.target.value); setPassword(''); setLocalError(null) }} style={inputStyle}>
            {servers.map(server => <option key={server.id} value={server.id}>{server.name}</option>)}
          </select>
          <div style={{ color: C.muted, fontSize: 12, overflowWrap: 'anywhere', margin: '6px 0' }}>{selected?.webUrl}</div>
          {selected?.allowHttp && <div role="note" style={{ color: C.red, fontSize: 12 }}>HTTP login and same-host downloads are allowed. Traffic is not encrypted. Trusted test networks only.</div>}
          <button type="button" disabled={studio.sessionBusy || savingServer} onClick={() => setAdding(!adding)} style={{ ...buttonStyle, marginBottom: 12 }}>{adding ? 'Cancel' : 'Add server'}</button>
          {adding && <fieldset disabled={savingServer} style={{ margin: '0 0 16px', border: `1px solid ${C.border}` }}>
            <legend>Add FedOps server</legend>
            <label>Name<input value={serverName} onChange={event => setServerName(event.target.value)} style={inputStyle} /></label>
            <label>Web URL<input value={serverUrl} onChange={event => setServerUrl(event.target.value)} placeholder="https://fedops.example" style={inputStyle} /></label>
            <label style={{ display: 'block', fontSize: 12, margin: '8px 0' }}><input type="checkbox" checked={allowHttp} onChange={event => setAllowHttp(event.target.checked)} /> Allow HTTP login and downloads for this test server</label>
            <button type="button" disabled={!serverName.trim() || !serverUrl.trim() || savingServer} onClick={saveServer} style={buttonStyle}>{savingServer ? 'Adding…' : 'Add server'}</button>
          </fieldset>}
          <label style={{ display: 'block', fontFamily: 'Public Sans, sans-serif', fontSize: 12, color: C.muted, marginBottom: 6 }}>FedOps ID</label>
          <input
            autoFocus
            autoComplete="username"
            value={username}
            onChange={event => setUsername(event.target.value)}
            disabled={studio.sessionBusy}
            style={inputStyle}
          />
          <label style={{ display: 'block', fontFamily: 'Public Sans, sans-serif', fontSize: 12, color: C.muted, margin: '14px 0 6px' }}>{t('Password')}</label>
          <input
            type="password"
            autoComplete="current-password"
            value={password}
            onChange={event => setPassword(event.target.value)}
            disabled={studio.sessionBusy}
            style={inputStyle}
          />

          {(localError || studio.error) && (
            <div role="alert" style={{ marginTop: 12, padding: '8px 10px', borderRadius: C.radius, border: `1px solid ${C.redBorder}`, background: C.redDim, color: C.red, fontFamily: 'Public Sans, sans-serif', fontSize: 12 }}>
              {localError || studio.error}
            </div>
          )}

          <button
            type="submit"
            disabled={studio.sessionBusy || savingServer || adding || !selected || !username.trim() || !password}
            style={{ ...buttonStyle, marginTop: 18, color: C.primaryText, borderColor: C.primaryBorder, background: C.primaryBg }}
          >
            {studio.sessionBusy ? t('Connecting…') : t('Sign in with FedOps')}
          </button>
        </form>

        <div style={{ marginTop: 18, paddingTop: 16, borderTop: `1px solid ${C.border}`, textAlign: 'center', color: C.muted, fontFamily: 'Public Sans, sans-serif', fontSize: 12 }}>
          {t('Don’t have a FedOps account?')}{' '}
          <a href={selected ? `${selected.webUrl}/register` : undefined} target="_blank" rel="noopener noreferrer" style={{ color: C.accent, textDecoration: 'none' }}>
            {t('Create a FedOps account ↗')}
          </a>
        </div>
      </section>
    </main>
  )
}

const inputStyle: React.CSSProperties = {
  width: '100%', boxSizing: 'border-box', background: C.inputBg,
  border: `1px solid ${C.controlBorder}`, borderRadius: C.radius, color: C.text,
  padding: '9px 10px', outline: 'none', fontFamily: 'Public Sans, sans-serif', fontSize: 13,
}

const buttonStyle: React.CSSProperties = {
  width: '100%', minHeight: C.buttonMinHeight, border: `1px solid ${C.controlBorder}`, borderRadius: C.pillRadius,
  background: C.controlBg, color: C.text, padding: '9px 16px', cursor: 'pointer',
  fontFamily: 'Public Sans, sans-serif', fontSize: 13, fontWeight: 600,
}
