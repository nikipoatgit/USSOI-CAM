/** @file Encrypts what the page with the data of a phone sends and gets, see "Encrypted browsing" in proto/README.md. */

import { gcm } from '@noble/ciphers/aes.js'

const KEY_BYTES = 32
const NONCE_BYTES = 12
/** First byte of a nonce. It keeps the three uses of a key apart. */
const TO_SERVER = 1
const FROM_SERVER = 2
const SAVED = 3

/** A key for one visit. The browser sends it to the server inside a sealed call. Never log or store it. */
export const newKey = () => crypto.getRandomValues(new Uint8Array(KEY_BYTES))

function nonce(use, number) {
  const bytes = new Uint8Array(NONCE_BYTES)
  bytes[0] = use
  new DataView(bytes.buffer).setBigUint64(4, BigInt(number))
  return bytes
}

/**
 * The browser end of one socket, used once. The number of a frame is its nonce, so a frame that is changed, left out,
 * repeated or sent back does not open. In JavaScript for the same reason as sealedBox.js.
 */
export class FrameCipher {
  #key
  #sent = 0
  #received = 0

  /** @param {Uint8Array} key from newKey() */
  constructor(key) {
    this.#key = key
  }

  /**
   * Encrypts the next frame to the server. Frames must be sent in the order of these calls.
   * @param {Uint8Array} message
   * @returns {Uint8Array}
   */
  seal(message) {
    return gcm(this.#key, nonce(TO_SERVER, this.#sent++)).encrypt(message)
  }

  /**
   * Decrypts the next frame from the server.
   * @param {Uint8Array} frame
   * @returns {Uint8Array}
   * @throws {Error} when it is not exactly the next one. The socket must then be closed
   */
  open(frame) {
    return gcm(this.#key, nonce(FROM_SERVER, this.#received++)).decrypt(frame)
  }
}

/**
 * Opens a saved answer, which comes outside of the socket.
 * @param {Uint8Array} key the key of the visit
 * @param {Uint8Array} box the nonce, then the encrypted message
 * @returns {Uint8Array}
 * @throws {Error} when it was not made with this key
 */
export function openSaved(key, box) {
  if (box[0] !== SAVED) throw new Error('This is not a saved answer.')
  return gcm(key, box.subarray(0, NONCE_BYTES)).decrypt(box.subarray(NONCE_BYTES))
}
