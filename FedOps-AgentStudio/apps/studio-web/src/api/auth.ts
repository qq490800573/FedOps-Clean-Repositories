import { getJson, postJson } from './http'

export interface ServerProfile { id: string; name: string; webUrl: string; allowHttp: boolean }
export const listServers = () => getJson<{ servers: ServerProfile[] }>('/api/v1/auth/servers')
export const addServer = (name: string, webUrl: string, allowHttp: boolean) =>
  postJson<ServerProfile>('/api/v1/auth/servers', { name, webUrl, allowHttp })

export interface StudioSession {
  server?: ServerProfile
  authenticated: boolean
  mode: 'anonymous' | 'fedops'
  username: string | null
  accountKey: string | null
  handle: string | null
  organization: string | null
  displayName: string | null
  isGuest: boolean
  isFedOps: boolean
}

/** POST /api/v1/auth/login -> features/auth/router.py:login */
export async function loginToFedOps(username: string, password: string, serverId = 'main'): Promise<StudioSession> {
  const result = await postJson<{ status: 'success'; session: StudioSession }>(
    '/api/v1/auth/login',
    { username, password, serverId },
  )
  return result.session
}

/** POST /api/v1/auth/logout -> features/auth/router.py:logout */
export async function logoutStudio(): Promise<void> {
  await postJson<{ status: 'success' }>('/api/v1/auth/logout')
}
