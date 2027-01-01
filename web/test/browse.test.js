import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { gcm } from '@noble/ciphers/aes.js'
import { readFileSync } from 'node:fs'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { BrowseClient } from '../src/core/BrowseClient.js'
import { FrameCipher, openSaved } from '../src/core/FrameCipher.js'
import { accessProblem, callWord, enterFolder, findContacts, nextMenuIndex, mergeNewestFirst, parseSavedData, sortEntries, syncNew, mergeListedNotifications } from '../src/core/browseUtils.js'
import { BrowseAccess_State as Access, BrowseMessageSchema, BrowseResponseSchema, Call_Type as CallType, ErrorCode } from '../src/gen/ussoi/v1/ussoi_pb.js'

beforeEach(() => vi.useFakeTimers())
afterEach(() => vi.useRealTimers())

const KEY = Uint8Array.from({ length: 32 }, (_, i) => i)
/** What the server does: its nonces have 2 for its own frames and 1 for those of the browser. */
const cipher = (use, number) => gcm(KEY, Uint8Array.of(use, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, number))

function setUp() {
  let asked = 0
  let sent = 0
  const socket = { readyState: 1, sent: [], send: (m) => socket.sent.push(fromBinary(BrowseMessageSchema, cipher(1, asked++).decrypt(m)).payload.value), close: () => (socket.closed = true) }
  const ends = []
  const client = new BrowseClient({ url: 'ws://x', key: KEY, onEnd: (text) => ends.push(text), createSocket: () => socket })
  const receive = (payload, value) => {
    const bytes = toBinary(BrowseMessageSchema, create(BrowseMessageSchema, { payload: { case: payload, value } }))
    socket.onmessage({ data: cipher(2, sent++).encrypt(bytes).slice().buffer })
  }
  const respond = (id, isLast, result, value) => receive('response', { id, isLast, result: { case: result, value } })
  return { socket, client, ends, receive, respond }
}

const READY = { files: Access.READY, messages: Access.READY, notifications: Access.READY, contacts: Access.READY }
const note = (id, title, isActive = true) => ({ id: BigInt(id), title, timestampMs: BigInt(id * 1000), isActive })

it('collects responses until the last one, also for two requests at once', async () => {
  const { socket, client, respond } = setUp()
  const folder = client.request('listFolder', { path: '/a' })
  const messages = client.request('syncMessages', { afterId: 9n })
  expect(socket.sent.map(({ id, query }) => [id, query.case])).toEqual([[1, 'listFolder'], [2, 'syncMessages']])
  expect(socket.sent[1].query.value.afterId).toBe(9n)
  respond(1, false, 'folder', { entries: [{ name: 'x' }] })
  respond(2, true, 'messages', { messages: [{ text: 'hi' }], hasMore: true })
  respond(7, true, 'folder', { entries: [{ name: 'nobody asked' }] })
  respond(1, true, 'folder', { entries: [{ name: 'y' }] })
  expect((await folder).entries.map((entry) => entry.name)).toEqual(['x', 'y'])
  expect(await messages).toMatchObject({ entries: [{ text: 'hi' }], hasMore: true })
})

it('accepts a last response without content', async () => {
  const { client, respond } = setUp()
  const folder = client.request('listFolder', { path: '' })
  respond(1, true, undefined)
  expect(await folder).toMatchObject({ entries: [], hasMore: false })
})

it('fails a request with the text of the phone, or when it stays silent', async () => {
  const { client, respond } = setUp()
  const refused = expect(client.request('listContacts')).rejects.toThrow('Contacts are off.')
  respond(1, true, 'error', { code: ErrorCode.ANDROID_PERMISSION, message: 'Contacts are off.' })
  await refused
  const silent = expect(client.request('listContacts')).rejects.toThrow('did not answer')
  vi.advanceTimersByTime(30_000)
  await silent
})

it('ends once with the reason, and every request fails', async () => {
  const { socket, client, ends } = setUp()
  const waiting = expect(client.request('listContacts')).rejects.toThrow('The connection to the phone was lost.')
  socket.onclose({ code: 1000, reason: 'The connection to the phone was lost.' })
  socket.onclose({ code: 1000, reason: 'again' })
  await waiting
  expect(ends).toEqual(['The connection to the phone was lost.'])
  await expect(client.request('listContacts')).rejects.toThrow('lost')
})

it('says nothing when closed here', async () => {
  const { socket, client, ends } = setUp()
  const waiting = expect(client.request('listContacts')).rejects.toThrow()
  client.close()
  socket.onclose({ code: 1000, reason: '' })
  await waiting
  expect([socket.closed, ends]).toEqual([true, []])
})

it('tells what the phone allows and passes notifications on', () => {
  const { client, receive } = setUp()
  const seen = vi.fn()
  const notes = []
  client.subscribe(seen)
  const stop = client.onNotification((n) => notes.push(n.title))
  expect(client.getSnapshot()).toBe(null)
  receive('access', { ...READY, notifications: Access.OFF })
  expect(client.getSnapshot()).toMatchObject({ files: Access.READY, notifications: Access.OFF })
  receive('notification', note(1, 'one'))
  stop()
  receive('notification', note(2, 'two'))
  expect([seen.mock.calls.length, notes]).toEqual([1, ['one']])
})

it('sends the known fingerprint and learns that nothing changed', async () => {
  const { socket, client, receive } = setUp()
  const folder = client.request('listFolder', { path: '/a' }, Uint8Array.of(1, 2))
  expect([...socket.sent[0].knownFingerprint]).toEqual([1, 2])
  receive('response', { id: 1, isLast: true, unchanged: true, fingerprint: Uint8Array.of(1, 2) })
  expect(await folder).toMatchObject({ entries: [], unchanged: true })
})

it('reads what the server saved', () => {
  const bytes = toBinary(BrowseResponseSchema, create(BrowseResponseSchema, { fingerprint: Uint8Array.of(7), result: { case: 'contacts', value: { contacts: [{ name: 'Jürgen' }] } } }))
  const sealed = (message) => btoa(String.fromCharCode(3, ...new Uint8Array(11), ...cipher(3, 0).encrypt(message)))
  const saved = parseSavedData({ response: sealed(bytes), savedAt: 5, hasMore: true, lastId: 9 }, KEY)
  expect(saved).toMatchObject({ entries: [{ name: 'Jürgen' }], savedAt: 5, hasMore: true, lastId: 9n, lastTimestamp: 0n })
  expect([...saved.fingerprint]).toEqual([7])
  expect(parseSavedData({ response: sealed(new Uint8Array()), savedAt: 0, hasMore: false }, KEY).entries).toEqual([])
})

it('joins saved, listed and live notifications', () => {
  const known = mergeNewestFirst([note(1, 'old'), note(2, 'saved as showing')], [note(2, 'live wins'), note(3, 'dismissed meanwhile')])
  expect(known.map((n) => n.title)).toEqual(['dismissed meanwhile', 'live wins', 'old'])
  const joined = mergeListedNotifications(known, { entries: [note(4, 'new'), note(3, 'older copy')], activeIds: [4n, 2n] })
  expect(joined.map((n) => [n.title, n.isActive])).toEqual([['new', true], ['dismissed meanwhile', false], ['live wins', true], ['old', false]])
})

it('gets new messages part by part after the last saved one', async () => {
  const parts = [{ entries: [{ id: 6n, timestampMs: 60n }, { id: 7n, timestampMs: 70n }], hasMore: true }, { entries: [{ id: 9n, timestampMs: 90n }], hasMore: false }]
  const asked = []
  const client = { request: async (query, value) => { asked.push([query, value.afterId, value.afterTimestampMs]); return parts[asked.length - 1] } }
  const counts = []
  await syncNew(client, 'syncMessages', { lastId: 5n, lastTimestamp: 50n }, (count) => counts.push(count))
  expect(asked).toEqual([['syncMessages', 5n, 50n], ['syncMessages', 7n, 70n]])
  expect(counts).toEqual([2, 3])
  asked.length = 0
  await syncNew(client, 'syncMessages', { lastId: 0n, lastTimestamp: 0n }, () => false)
  expect(asked.length).toBe(1)
})

it('says what to do on the phone', () => {
  expect(accessProblem('Files', Access.READY)).toBe(null)
  expect(accessProblem('Files', Access.OFF)).toBe('Files are off on this phone. Turn on Files in the settings of the app.')
  expect(accessProblem('Calls', Access.UNSPECIFIED)).toBe('This version of the phone app cannot show calls. Update the app.')
  expect(accessProblem('Contacts', Access.NO_PERMISSION)).toContain('Android does not allow access to contacts yet')
})

it('puts folders first and sorts names like people do', () => {
  const entry = (name, isFolder = false) => ({ name, isFolder })
  const sorted = sortEntries([entry('IMG_10'), entry('b', true), entry('img_9'), entry('A', true)])
  expect(sorted.map((e) => e.name)).toEqual(['A', 'b', 'img_9', 'IMG_10'])
})

it('goes into a folder and back up the trail', () => {
  const root = { name: 'Storages', path: '' }
  const down = enterFolder(enterFolder([root], { name: 'Internal', path: '/s', isFolder: true }), { name: 'DCIM', path: '/s/DCIM' })
  expect(down.map((step) => step.name)).toEqual(['Storages', 'Internal', 'DCIM'])
  expect(enterFolder(down, down[1])).toEqual(down.slice(0, 2))
  expect(enterFolder(down, root)).toEqual([root])
})

it('moves through a menu with the keys', () => {
  expect([nextMenuIndex('ArrowDown', 1, 2), nextMenuIndex('ArrowUp', 0, 2), nextMenuIndex('Home', 1, 2), nextMenuIndex('End', 0, 2), nextMenuIndex('a', 0, 2)]).toEqual([0, 1, 0, 1, null])
})

it('finds contacts by name, address and number', () => {
  const asha = { name: 'Asha', phoneNumbers: ['+91 98-765'], emails: ['a@example.com'] }
  const ben = { name: 'Ben 7', phoneNumbers: [], emails: [] }
  const find = (text) => findContacts([asha, ben], text).map((c) => c.name)
  expect([find(' '), find('ASH'), find('example'), find('98765'), find('zz')]).toEqual([['Asha', 'Ben 7'], ['Asha'], ['Asha'], ['Asha'], []])
})

it('says what happened with a call', () => {
  expect(callWord({ type: CallType.MISSED, durationS: 0 })).toBe('Missed')
  expect(callWord({ type: CallType.OUTGOING, durationS: 0 })).toBe('Made, not answered')
  expect(callWord({ type: CallType.OUTGOING, durationS: 9 })).toBe('Made')
  expect(callWord({ type: 99, durationS: 9 })).toBe('Call')
})

it('encrypts like the server and the phone, and takes frames only in order', () => {
  const lines = readFileSync(new URL('../../proto/browse-frames-test.properties', import.meta.url), 'utf8').split('\n')
  const shared = Object.fromEntries(lines.filter((line) => /^\w+=/.test(line)).map((line) => [line.slice(0, line.indexOf('=')), line.slice(line.indexOf('=') + 1)]))
  const bytes = (name) => Uint8Array.from(atob(shared[name]), (c) => c.charCodeAt(0))
  const text = (value) => new TextDecoder().decode(value)
  const client = new FrameCipher(bytes('key'))
  expect([client.seal(new TextEncoder().encode(shared.toServerText0)), client.seal(new TextEncoder().encode(shared.toServerText1))]).toEqual([bytes('toServerFrame0'), bytes('toServerFrame1')])
  expect(text(client.open(bytes('fromServerFrame0')))).toBe(shared.fromServerText0)
  expect(() => client.open(bytes('fromServerFrame0'))).toThrow()
  expect(text(openSaved(bytes('key'), bytes('savedBox')))).toBe(shared.savedText)
  expect(() => openSaved(KEY, bytes('savedBox'))).toThrow()
})

it('ends when a message cannot be decrypted', () => {
  const { socket, ends } = setUp()
  socket.onmessage({ data: toBinary(BrowseMessageSchema, create(BrowseMessageSchema, { payload: { case: 'access', value: READY } })).slice().buffer })
  expect(ends).toEqual(['A message could not be decrypted. Open it again.'])
  expect(socket.closed).toBe(true)
})
