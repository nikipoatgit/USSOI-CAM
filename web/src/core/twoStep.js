/** @file The secret of a two-step login. It is made here and goes to the server encrypted, together with a first code. */

const BASE32 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'

/** A new secret of 160 bits, as authenticator apps write it. */
export const newSecret = () => [...crypto.getRandomValues(new Uint8Array(32))].map((byte) => BASE32[byte % 32]).join('')

/** What the QR code says to the authenticator app. */
export function setupUri(secret, userId, host) {
  const label = encodeURIComponent(`USSOI ${host}:${userId}`)
  return `otpauth://totp/${label}?secret=${secret}&issuer=${encodeURIComponent(`USSOI ${host}`)}`
}

/** The secret in groups of four, for typing. */
export const readable = (secret) => secret.match(/.{1,4}/g).join(' ')
