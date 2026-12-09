/** Same-origin HTTP transport used by Agent Studio feature APIs. */

export interface SourceList<T> {
  items: T[]
  source: string
}

/** A bounded request keeps UI controls from staying locked after a stalled connection.
 * Aborting a write does not prove that the server cancelled it; callers must read
 * current state before allowing another write. No automatic retry is performed. */
async function boundedRequest<T>(path: string, init: RequestInit, read: (response: Response) => Promise<T>, timeoutMs?: number): Promise<T> {
  const controller = new AbortController()
  let timedOut = false
  const abort = () => controller.abort()
  if (init.signal?.aborted) abort()
  init.signal?.addEventListener('abort', abort, { once: true })
  const timer = timeoutMs ? setTimeout(() => { timedOut = true; controller.abort() }, timeoutMs) : undefined
  try {
    const response = await fetch(path, { ...init, signal: controller.signal, credentials: 'include' })
    if (!response.ok) throw await responseError(response)
    return await read(response)
  } catch (error) {
    if (timedOut) throw new HttpError('REQUEST_TIMEOUT: Request timed out. Read current server state before retrying a write.', 0, 'transport', false)
    if (controller.signal.aborted) throw new HttpError('REQUEST_CANCELLED: Request was cancelled.', 0, 'transport', false)
    if (error instanceof TypeError) throw new HttpError('NETWORK_ERROR: Connection interrupted. Read current server state before retrying a write.', 0, 'transport', false)
    throw error
  } finally {
    clearTimeout(timer)
    init.signal?.removeEventListener('abort', abort)
  }
}

export async function getJson<T>(path: string, signal?: AbortSignal, timeoutMs?: number, headers?: HeadersInit): Promise<T> {
  if (timeoutMs === undefined) {
    const response = await fetch(path, { headers, credentials: 'include', signal })
      if (!response.ok) throw await mainResponseError(response)
      return response.json() as Promise<T>
  }
  return boundedRequest(path, { signal, headers }, response => response.json() as Promise<T>, timeoutMs)
}

export async function postJson<T>(path: string, body?: object, signal?: AbortSignal, timeoutMs?: number): Promise<T> {
  if (timeoutMs === undefined) {
    const response = await fetch(path, {
        method: 'POST',
        credentials: 'include',
        headers: body ? { 'Content-Type': 'application/json' } : undefined,
        body: body ? JSON.stringify(body) : undefined,
        signal,
      })
      if (!response.ok) throw await mainResponseError(response)
      return response.json() as Promise<T>
  }
  return boundedRequest(path, { method: 'POST', headers: body ? { 'Content-Type': 'application/json' } : undefined,
    body: body ? JSON.stringify(body) : undefined, signal }, response => response.json() as Promise<T>, timeoutMs)
}

export async function postNdjson<T>(
  path: string,
  body: object,
  onEvent: (event: T) => void,
  signal?: AbortSignal,
): Promise<void> {
  const response = await fetch(path, {
    method: 'POST',
    credentials: 'include',
    headers: { 'Content-Type': 'application/json', Accept: 'application/x-ndjson' },
    body: JSON.stringify(body),
    signal,
  })
  if (!response.ok) throw await mainResponseError(response)
  if (!response.body) throw new Error('The Studio API did not provide a response stream.')

  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let pending = ''
  while (true) {
    const { done, value } = await reader.read()
    pending += decoder.decode(value, { stream: !done })
    const lines = pending.split('\n')
    pending = lines.pop() ?? ''
    for (const line of lines) {
      if (line.trim()) onEvent(JSON.parse(line) as T)
    }
    if (done) break
  }
  if (pending.trim()) onEvent(JSON.parse(pending) as T)
}

export async function putJson<T>(path: string, body: object): Promise<T> {
  const response = await fetch(path, {
    method: 'PUT',
    credentials: 'include',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  if (!response.ok) throw await mainResponseError(response)
  return response.json() as Promise<T>
}

export async function deleteJson<T>(path: string, body?: object): Promise<T> {
  const response = await fetch(path, {
    method: 'DELETE',
    credentials: 'include',
    headers: body ? { 'Content-Type': 'application/json' } : undefined,
    body: body ? JSON.stringify(body) : undefined,
  })
  if (!response.ok) throw await mainResponseError(response)
  return response.json() as Promise<T>
}

export function queryString(values: Record<string, string | number | undefined>): string {
  const query = new URLSearchParams()
  Object.entries(values).forEach(([key, value]) => {
    if (value !== undefined && value !== '') query.set(key, String(value))
  })
  const encoded = query.toString()
  return encoded ? `?${encoded}` : ''
}

export class HttpError extends Error {
  constructor(message: string, public readonly status: number, public readonly stage?: string, public readonly retryable?: boolean) { super(message) }
}

async function responseError(response: Response): Promise<Error> {
  let message = `Studio API request failed (${response.status})`
  let stage: string | undefined
  let retryable: boolean | undefined
  try {
    const payload = await response.json() as { error?: unknown; detail?: unknown; code?: unknown }
    if (payload.detail && typeof payload.detail === 'object' && !Array.isArray(payload.detail)) {
      const recovery = payload.detail as { stage?: unknown; retryable?: unknown }
      if (typeof recovery.stage === 'string') stage = recovery.stage
      if (typeof recovery.retryable === 'boolean') retryable = recovery.retryable
    }
    const describe = (value: unknown): string | undefined => {
      if (typeof value === 'string') return value
      if (Array.isArray(value)) return value.map(item => typeof item?.msg === 'string' ? item.msg : undefined).filter(Boolean).join('; ') || undefined
      if (value && typeof value === 'object') {
        const detail = value as { message?: unknown; code?: unknown }
        if (typeof detail.message === 'string') return typeof detail.code === 'string' ? `${detail.code}: ${detail.message}` : detail.message
        if (typeof detail.code === 'string') return detail.code
      }
      return undefined
    }
    message = describe(payload.error) || describe(payload.detail) || describe(payload.code) || message
  } catch {
    // Keep the HTTP fallback when the response is not JSON.
  }
  return new HttpError(message, response.status, stage, retryable)
}

/** Authenticated binary transport with manifest-bound integrity verification. */
export async function getVerifiedBinary(path: string, sha256: string, size: number, signal?: AbortSignal, timeoutMs?: number): Promise<Blob> {
  return boundedRequest(path, { signal }, async response => {
    const bytes = await response.arrayBuffer()
    const actual = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), b => b.toString(16).padStart(2, '0')).join('')
    if (bytes.byteLength !== size || actual !== sha256 || response.headers.get('X-Content-SHA256') !== sha256) throw new HttpError('REGISTRY_FILE_INTEGRITY_MISMATCH: Registry file integrity verification failed.', response.status, 'download', false)
    return new Blob([bytes], { type: 'application/octet-stream' })
  }, timeoutMs)
}

/** Local bundles have a server-verified archive digest, without Registry headers. */
export async function getVerifiedLocalBundle(path: string, sha256: string, signal?: AbortSignal): Promise<Blob> {
  return boundedRequest(path, { signal }, async response => {
    const bytes = await response.arrayBuffer()
    const actual = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), b => b.toString(16).padStart(2, '0')).join('')
    if (actual !== sha256) throw new HttpError('LOCAL_BUNDLE_INTEGRITY_MISMATCH', response.status, 'download', false)
    return new Blob([bytes], { type: 'application/zip' })
  }, 120000)
}

async function mainResponseError(response: Response): Promise<Error> {
  let message = `Studio API request failed (${response.status})`
  try {
    const payload = await response.json() as { error?: string; detail?: string }
    message = payload.error || payload.detail || message
  } catch {
    // Keep the HTTP fallback when the response is not JSON.
  }
  return new Error(message)
}
