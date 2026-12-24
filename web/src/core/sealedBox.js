/** @file Encrypts calls that carry a password, and opens the ICE servers of a stream. */

import { gcm } from '@noble/ciphers/aes.js'
import { hkdf } from '@noble/hashes/hkdf.js'
import { sha256 } from '@noble/hashes/sha2.js'
import { ml_kem768_x25519 as xWing } from '@noble/post-quantum/hybrid.js'

/** Binds the keys to this use. The same text is in the server and the phone app. */
const INFO = new TextEncoder().encode('USSOI sealed box v1')
/** Bytes of the X-Wing ciphertext at the start of a box. */
const { cipherText: CIPHERTEXT_LENGTH } = xWing.lengths

const fromBase64 = (text) => Uint8Array.from(atob(text), (c) => c.charCodeAt(0))
const toBase64 = (bytes) => btoa(Array.from(bytes, (b) => String.fromCharCode(b)).join(''))

/** AES-256-GCM for one box. Key and nonce come from the shared secret, and `purpose` is the additional data. */
function cipher(sharedSecret, purpose) {
  const material = hkdf(sha256, sharedSecret, undefined, INFO, 44)
  return gcm(material.subarray(0, 32), material.subarray(32), new TextEncoder().encode(purpose))
}

/**
 * Encrypts an object so that only the server can read it, as described in proto/README.md. In JavaScript, because
 * browsers offer their own cryptography only on HTTPS and localhost, and a ground station on a LAN has neither.
 * @param {string} publicKey the server's key from `/api/auth/public-key`, in base64
 * @param {string} purpose the API path of the call. The box opens only for this path
 * @param {object} value sent as JSON
 * @returns {string} the box in base64
 */
export function seal(publicKey, purpose, value) {
  const { cipherText, sharedSecret } = xWing.encapsulate(fromBase64(publicKey))
  const encrypted = cipher(sharedSecret, purpose).encrypt(new TextEncoder().encode(JSON.stringify(value)))
  const sealed = new Uint8Array(cipherText.length + encrypted.length)
  sealed.set(cipherText)
  sealed.set(encrypted, cipherText.length)
  return toBase64(sealed)
}

/**
 * Makes a key pair for a box that the server sends to this browser. Never log or store the secret key.
 * @returns {{publicKey: Uint8Array, secretKey: Uint8Array}}
 */
export const newKeyPair = () => xWing.keygen()

/**
 * Opens a box that the server made for this browser.
 * @param {Uint8Array} secretKey from newKeyPair()
 * @param {string} purpose the same text that the server used
 * @param {Uint8Array} box
 * @returns {Uint8Array} the bytes inside
 * @throws {Error} when it was not made for this key and purpose
 */
export function openBox(secretKey, purpose, box) {
  const sharedSecret = xWing.decapsulate(box.subarray(0, CIPHERTEXT_LENGTH), secretKey)
  return cipher(sharedSecret, purpose).decrypt(box.subarray(CIPHERTEXT_LENGTH))
}
