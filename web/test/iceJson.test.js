import { describe as describeAddress } from '../src/core/turnAddress.js'
import { describe as group, expect, it } from 'vitest'
import { namesFor, parseIceServers } from '../src/core/iceJson.js'
import { describe, urlOf } from '../src/core/turnAddress.js'

const parse = (value) => parseIceServers(JSON.stringify(value))
const turn = { urls: ['turn:t.example.com:3478?transport=udp', 'turns:t.example.com:443?transport=tcp'], username: 'u', credential: 'c' }
const home = { urls: turn.urls, username: 'u', password: 'c' }
const stun = { urls: ['stun:s.example.com:3478'] }

group('pasted JSON', () => {
  it('reads every standard shape', () => {
    for (const shape of [{ iceServers: [turn] }, [turn], turn, { iceServers: turn }, { v: { iceServers: turn }, s: 'ok' }]) expect(parse(shape)).toEqual([home])
    expect(parse({ username: 'u', password: 'c', ttl: 9, uris: turn.urls })).toEqual([home])
    expect(parse({ username: 'u', password: 'c', ice_servers: [{ url: 'turn:a', urls: 'turn:a', username: 'u', credential: 'c' }] })[0].urls).toEqual(['turn:a'])
    expect(parse({ url: 'stun:a' })).toEqual([{ urls: ['stun:a'], username: '', password: '' }])
  })
  it('mixes STUN and TURN, and keeps different logins apart', () => {
    expect(parse({ iceServers: [stun, turn] })).toEqual([{ ...home, urls: [...stun.urls, ...turn.urls] }])
    const found = parse([turn, { urls: 'turn:b', username: 'x', credential: 'y' }, stun, turn])
    expect(found.map((s) => s.urls.length)).toEqual([3, 1])
    expect(namesFor('Home', 2)).toEqual(['Home', 'Home 2'])
    expect(namesFor('x'.repeat(32), 2)[1].length).toBeLessThanOrEqual(32)
  })
  it('does not mind a copied command prompt', () => {
    expect(parseIceServers(`${JSON.stringify({ iceServers: [turn] })}me@pc:~$ `)).toEqual([home])
  })
  it('says what is wrong', () => {
    const wrong = (value, text) => expect(() => (typeof value === 'string' ? parseIceServers(value) : parse(value))).toThrow(text)
    wrong('hello', 'not valid JSON')
    wrong('{"iceServers":[{"urls":', 'not valid JSON')
    wrong({ hello: 1 }, 'no "iceServers"')
    wrong({ iceServers: [] }, 'no STUN or TURN server')
    wrong({ iceServers: [{ urls: [] }] }, 'no address')
    wrong({ iceServers: ['turn:a'] }, 'not an object')
    wrong({ urls: 'https://a' }, '"https://a" is not a STUN or TURN address')
    wrong({ urls: 'stun:a?transport=udp' }, 'is not a STUN or TURN address')
    wrong({ urls: ['turn:a', 7], username: 'u', credential: 'c' }, '7 is not')
    wrong({ urls: 'turn:a', username: 'u' }, 'no "username" or no "credential"')
    wrong({ ...turn, credentialType: 'oauth' }, 'user name and password')
    wrong({ ...turn, urls: Array.from({ length: 11 }, (_, i) => `turn:a${i}`) }, 'more than 10')
  })
})

it('names typed addresses', () => {
  expect(urlOf({ host: ' a:443 ', kind: 'tls' })).toBe('turns:a:443?transport=tcp')
  expect(urlOf({ host: 'a:3478', kind: 'any' })).toBe('turn:a:3478')
  expect(['turn:[::1]:3478', 'turn:a?transport=tcp', 'turns:a', 'stun:a:19302'].map(describe)).toEqual(['[::1]:3478 TURN UDP/TCP', 'a TURN TCP', 'a TURN TLS', 'a:19302 STUN'])
})

it('shows an odd address of the config file as it is', () => {
  expect(describeAddress('turn:host:3478?transport=')).toBe('turn:host:3478?transport=')
})
