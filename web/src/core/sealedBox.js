import { gcm } from '@noble/ciphers/aes.js'
import { hkdf } from '@noble/hashes/hkdf.js'
import { sha256 } from '@noble/hashes/sha2.js'
import { ml_kem768_x25519 as xWing } from '@noble/post-quantum/hybrid.js'

const INFO = new TextEncoder().encode('USSOI sealed box v1')
const { cipherText: CIPHERTEXT_LENGTH } = xWing.lengths

const fromBase64 = (text) => Uint8Array.from(atob(text), (c) => c.charCodeAt(0))
const toBase64 = (bytes) => btoa(Array.from(bytes, (b) => String.fromCharCode(b)).join(''))

function cipher(sharedSecret, purpose) {
  const material = hkdf(sha256, sharedSecret, undefined, INFO, 44)
  return gcm(material.subarray(0, 32), material.subarray(32), new TextEncoder().encode(purpose))
}

/**
 * Encrypts an object so that only the server can read it, as described in proto/README.md. In JavaScript, because
 * browsers offer their own cryptography only on HTTPS and localhost, and a ground station on a LAN has neither.
 */
export function seal(publicKey, purpose, value) {
  const { cipherText, sharedSecret } = xWing.encapsulate(fromBase64(publicKey))
  const encrypted = cipher(sharedSecret, purpose).encrypt(new TextEncoder().encode(JSON.stringify(value)))
  const sealed = new Uint8Array(cipherText.length + encrypted.length)
  sealed.set(cipherText)
  sealed.set(encrypted, cipherText.length)
  return toBase64(sealed)
}

/** For a box that the server sends to this browser: `{ publicKey, secretKey }`, as bytes. */
export const newKeyPair = () => xWing.keygen()

/** The bytes inside such a box. Throws when it was not made for this key and purpose. */
export function open(secretKey, purpose, box) {
  const sharedSecret = xWing.decapsulate(box.subarray(0, CIPHERTEXT_LENGTH), secretKey)
  return cipher(sharedSecret, purpose).decrypt(box.subarray(CIPHERTEXT_LENGTH))
}
