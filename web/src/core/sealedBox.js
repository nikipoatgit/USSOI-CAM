import { gcm } from '@noble/ciphers/aes.js'
import { hkdf } from '@noble/hashes/hkdf.js'
import { sha256 } from '@noble/hashes/sha2.js'
import { ml_kem768_x25519 as xWing } from '@noble/post-quantum/hybrid.js'

const INFO = new TextEncoder().encode('USSOI sealed box v1')

const fromBase64 = (text) => Uint8Array.from(atob(text), (c) => c.charCodeAt(0))
const toBase64 = (bytes) => btoa(Array.from(bytes, (b) => String.fromCharCode(b)).join(''))

/**
 * Encrypts an object so that only the server can read it, as described in proto/README.md. In JavaScript, because
 * browsers offer their own cryptography only on HTTPS and localhost, and a ground station on a LAN has neither.
 */
export function seal(publicKey, purpose, value) {
  const { cipherText, sharedSecret } = xWing.encapsulate(fromBase64(publicKey))
  const material = hkdf(sha256, sharedSecret, undefined, INFO, 44)
  const cipher = gcm(material.subarray(0, 32), material.subarray(32), new TextEncoder().encode(purpose))
  const encrypted = cipher.encrypt(new TextEncoder().encode(JSON.stringify(value)))
  const sealed = new Uint8Array(cipherText.length + encrypted.length)
  sealed.set(cipherText)
  sealed.set(encrypted, cipherText.length)
  return toBase64(sealed)
}
