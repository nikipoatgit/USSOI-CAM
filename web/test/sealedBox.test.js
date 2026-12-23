import { readFileSync } from 'node:fs'
import { gcm } from '@noble/ciphers/aes.js'
import { hkdf } from '@noble/hashes/hkdf.js'
import { sha256 } from '@noble/hashes/sha2.js'
import { ml_kem768_x25519 as xWing } from '@noble/post-quantum/hybrid.js'
import { describe, expect, it } from 'vitest'
import { newKeyPair, open as openBox, seal } from '../src/core/sealedBox.js'

// The message that server and Android test too.
const properties = (name) => Object.fromEntries(readFileSync(new URL(`../../proto/${name}`, import.meta.url), 'utf8')
  .split('\n').filter((line) => line && !line.startsWith('#'))
  .map((line) => [line.slice(0, line.indexOf('=')), line.slice(line.indexOf('=') + 1)]))
const shared = properties('sealed-box-test.properties')
const ice = properties('sealed-ice-test.properties')
const bytes = (base64) => Uint8Array.from(atob(base64), (c) => c.charCodeAt(0))

function open(sealed, purpose) {
  const { secretKey } = xWing.keygen(bytes(shared.seed))
  const box = bytes(sealed)
  const info = new TextEncoder().encode('USSOI sealed box v1')
  const material = hkdf(sha256, xWing.decapsulate(box.subarray(0, 1120), secretKey), undefined, info, 44)
  return new TextDecoder().decode(gcm(material.subarray(0, 32), material.subarray(32), new TextEncoder().encode(purpose))
    .decrypt(box.subarray(1120)))
}

describe('sealed box', () => {
  it('opens the message that all sides test', () => {
    expect(open(shared.sealed, shared.purpose)).toBe(shared.message)
  })

  it('seals for one path, differently each time', () => {
    const value = { password: 'pässword', challenge: 'c' }
    const sealed = seal(shared.publicKey, '/api/a', value)
    expect(JSON.parse(open(sealed, '/api/a'))).toEqual(value)
    expect(() => open(sealed, '/api/b')).toThrow()
    expect(seal(shared.publicKey, '/api/a', value)).not.toBe(sealed)
  })

  it.each([
    ['browser', ice.browserPurpose, ice.browserSealed, ice.phonePurpose],
    ['phone', ice.phonePurpose, ice.phoneSealed, ice.browserPurpose],
  ])('opens the ICE servers for the %s only with its purpose', (_, purpose, sealed, other) => {
    const { publicKey, secretKey } = xWing.keygen(bytes(ice.seed))
    expect(publicKey).toEqual(bytes(ice.publicKey))
    expect(openBox(secretKey, purpose, bytes(sealed))).toEqual(bytes(ice.message))
    expect(() => openBox(secretKey, other, bytes(sealed))).toThrow()
    expect(() => openBox(newKeyPair().secretKey, purpose, bytes(sealed))).toThrow()
  })

  it.each([0, 100, 1120, 1135])('refuses a box of %i bytes', (length) => {
    expect(() => openBox(newKeyPair().secretKey, 'p', new Uint8Array(length))).toThrow()
  })
})
