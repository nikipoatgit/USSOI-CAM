/** @file Alerts of this browser while no page is open (Web Push). They are for all phones that the user may see. */

import { api } from '../api.js'

/** How things stand with alerts in this browser. */
export const Push = { INSECURE: 'insecure', UNSUPPORTED: 'unsupported', BLOCKED: 'blocked', OFF: 'off', ON: 'on' }

const fromBase64Url = (text) => Uint8Array.from(atob(text.replaceAll('-', '+').replaceAll('_', '/')), (char) => char.charCodeAt(0))
const toBase64Url = (buffer) =>
  btoa(String.fromCharCode(...new Uint8Array(buffer)))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replace(/=+$/, '')

/** Why this browser can never get alerts here, or null. */
function obstacle() {
  if (!window.isSecureContext) return Push.INSECURE // browsers allow it only over HTTPS and on this computer itself
  return 'serviceWorker' in navigator && 'PushManager' in window && 'Notification' in window ? null : Push.UNSUPPORTED
}

const subscriptionNow = async () => (await navigator.serviceWorker.getRegistration('/'))?.pushManager.getSubscription()

async function tellServer(subscription) {
  await api('/api/alerts/subscribe', {
    endpoint: subscription.endpoint,
    publicKey: toBase64Url(subscription.getKey('p256dh')),
    auth: toBase64Url(subscription.getKey('auth')),
  })
}

/**
 * Reads the state. If alerts are on, the server is told again, because it may have forgotten this browser, for example
 * after a new password. They then belong to the user who is signed in now.
 * @returns {Promise<string>} a value of `Push`
 */
export async function pushState() {
  const problem = obstacle()
  if (problem) return problem
  if (Notification.permission === 'denied') return Push.BLOCKED
  const subscription = await subscriptionNow()
  if (!subscription) return Push.OFF
  await tellServer(subscription)
  return Push.ON
}

/**
 * Asks the user and switches alerts on. Call it from a click.
 * @returns {Promise<string>} the new state
 */
export async function enablePush() {
  if ((await Notification.requestPermission()) !== 'granted') return Notification.permission === 'denied' ? Push.BLOCKED : Push.OFF
  const { publicKey } = await api('/api/alerts/push-key')
  await navigator.serviceWorker.register('/sw.js')
  const { pushManager } = await navigator.serviceWorker.ready
  // One for the key of an earlier server at this address is of no use.
  await (await pushManager.getSubscription())?.unsubscribe()
  await tellServer(await pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: fromBase64Url(publicKey) }))
  return Push.ON
}

/** Switches alerts off. Also on Sign out. @returns {Promise<string>} the new state */
export async function disablePush() {
  if (obstacle()) return obstacle()
  const subscription = await subscriptionNow()
  if (subscription) {
    await subscription.unsubscribe()
    await api('/api/alerts/unsubscribe', { endpoint: subscription.endpoint })
  }
  return Push.OFF
}
