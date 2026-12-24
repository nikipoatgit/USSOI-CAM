import { noteServerVersion } from './core/release.js'
import { seal } from './core/sealedBox.js'

/** A failed HTTP call. The message is text to show to the operator. */
export class ApiError extends Error {
  /**
   * @param {number} status HTTP status, or 0 when the server gave no answer
   * @param {string} message text for the operator
   */
  constructor(status, message) {
    super(message)
    this.status = status
  }
}

/**
 * Makes an HTTP call to the server. All calls are POST with JSON and send the session cookie.
 *
 * @param {string} path for example `/api/auth/me`
 * @param {object} [body] request fields
 * @param {number} [timeoutMs] how long to wait for the server, in milliseconds
 * @returns {Promise<any>} the parsed JSON answer, or null when the answer is not JSON
 * @throws {ApiError} with text fit for the operator
 */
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
  noteServerVersion(response.headers.get('X-USSOI-Version'))
  const data = await response.json().catch(() => null)
  if (!response.ok) throw new ApiError(response.status, data?.error || `The ground station answered with error ${response.status}.`)
  return data
}

/**
 * The same as `api` for a call that carries a password. The body is encrypted for the server, also on plain HTTP.
 * Each call first asks for the server's public key and for a challenge that is good for one use.
 *
 * @param {string} path the API path, which is also bound into the encryption
 * @param {object} body request fields, including the password
 * @returns {Promise<any>} the parsed JSON answer
 * @throws {ApiError} with text fit for the operator
 */
export async function sealedApi(path, body) {
  const { publicKey, challenge } = await api('/api/auth/public-key')
  return api(path, { sealed: seal(publicKey, path, { ...body, challenge }) })
}

/**
 * Address of a WebSocket on the server that sent this page. It is secure when the page is.
 *
 * @param {string} path for example `/ws/browser/control`
 * @param {Object<string, string>} query parameters, not yet encoded
 * @returns {string} a `ws:` or `wss:` URL
 */
export function socketUrl(path, query) {
  const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws'
  const params = Object.entries(query).map(([key, value]) => `${key}=${encodeURIComponent(value)}`)
  return `${scheme}://${window.location.host}${path}?${params.join('&')}`
}

/**
 * Reads who is signed in.
 *
 * @returns {Promise<{userId: string, name: string, role: string}>} `role` is viewer, operator or admin, in lower case
 * @throws {ApiError} with status 401 when nobody is signed in
 */
export async function fetchUser() {
  const user = await api('/api/auth/me')
  return { ...user, role: user.role.toLowerCase() }
}
