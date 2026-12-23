import { seal } from './core/sealedBox.js'

export class ApiError extends Error {
  constructor(status, message) {
    super(message)
    this.status = status
  }
}

/** All HTTP calls: POST with JSON. Throws an ApiError with text fit for the operator. */
export async function api(path, body = {}, timeoutMs = 60_000) {
  let response
  try {
    response = await fetch(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      credentials: 'same-origin',
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(timeoutMs), // a dead network path gives no error by itself
    })
  } catch {
    throw new ApiError(0, 'The ground station cannot be reached.')
  }
  const data = await response.json().catch(() => null)
  if (!response.ok) throw new ApiError(response.status, data?.error || `The ground station answered with error ${response.status}.`)
  return data
}

/** The same for a call that carries a password: the body is encrypted for the server, also on plain HTTP. */
export async function sealedApi(path, body) {
  const { publicKey, challenge } = await api('/api/key')
  return api(path, { sealed: seal(publicKey, path, { ...body, challenge }) })
}

/** Address of a WebSocket on the ground station, secure when the page is. */
export function socketUrl(path, query) {
  const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws'
  const params = Object.entries(query).map(([key, value]) => `${key}=${encodeURIComponent(value)}`)
  return `${scheme}://${window.location.host}${path}?${params.join('&')}`
}

export async function fetchUser() {
  const user = await api('/api/user/me')
  return { ...user, role: user.role.toLowerCase() }
}
