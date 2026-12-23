import { expect, it } from 'vitest'
import { addressesIn, describe, urlOf } from '../src/core/turnAddress.js'

it('reads the addresses of a pasted provider answer', () => {
  const pasted = '{"iceServers":[{"urls":["stun:stun.example.com:3478"]},{"urls":["turn:turn.example.com:3478?transport=udp",'
    + '"turn:turn.example.com:80?transport=tcp","turns:turn.example.com:443?transport=tcp"],"username":"u","credential":"c"}]}'
  const found = addressesIn(pasted)
  expect(found).toEqual([
    { host: 'turn.example.com:3478', transport: 'udp' },
    { host: 'turn.example.com:80', transport: 'tcp' },
    { host: 'turn.example.com:443', transport: 'tls' },
  ])
  expect(found.map(urlOf)[2]).toBe('turns:turn.example.com:443?transport=tcp')
  expect(addressesIn('turn.example.com:3478')).toEqual([])
})

it('names address and transport', () => {
  expect(describe('turn:[::1]:3478')).toBe('[::1]:3478 UDP')
  expect(describe('turns:a:443?transport=tcp')).toBe('a:443 TLS')
})
