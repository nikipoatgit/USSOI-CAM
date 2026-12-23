export class ApiError extends Error {
  constructor(status, message) {
    super(message)
    this.status = status
  }
}

/** All HTTP calls: POST with JSON. Throws an ApiError with text fit for the operator. */
export async function api(path, body = {}) {
  let response
  try {
    response = await fetch(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      credentials: 'same-origin',
      body: JSON.stringify(body),
    })
  } catch {
    throw new ApiError(0, 'The ground station cannot be reached.')
  }
  const data = await response.json().catch(() => null)
  if (!response.ok) throw new ApiError(response.status, data?.error || `The ground station answered with error ${response.status}.`)
  return data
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
