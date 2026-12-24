import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { BrowseClient, MAX_NOTIFICATIONS } from '../src/core/BrowseClient.js'
import { accessProblem, enter, findContacts, menuStep, sortEntries } from '../src/core/browse.js'
import { BrowseAccess_State as Access, BrowseMessageSchema, ErrorCode } from '../src/gen/ussoi/v1/ussoi_pb.js'

beforeEach(() => vi.useFakeTimers())
afterEach(() => vi.useRealTimers())

function setUp() {
  const socket = { readyState: 1, sent: [], send: (m) => socket.sent.push(fromBinary(BrowseMessageSchema, m).kind.value), close: () => (socket.closed = true) }
  const ends = []
  const client = new BrowseClient({ url: 'ws://x', onEnd: (text) => ends.push(text), createSocket: () => socket })
  const receive = (kind, value) => {
    const bytes = toBinary(BrowseMessageSchema, create(BrowseMessageSchema, { kind: { case: kind, value } }))
    socket.onmessage({ data: bytes.slice().buffer })
  }
  const reply = (id, last, what, value) => receive('reply', { id, last, what: { case: what, value } })
  return { socket, client, ends, receive, reply }
}

const READY = { files: Access.READY, messages: Access.READY, notifications: Access.READY, contacts: Access.READY }
const note = (id, title, showing = true) => ({ id: BigInt(id), title, atMs: BigInt(id * 1000), showing })

it('collects replies until the last one, also for two requests at once', async () => {
  const { socket, client, reply } = setUp()
  const folder = client.request('listFolder', { path: '/a' })
  const messages = client.request('listMessages', { conversationId: 5n, beforeId: 9n })
  expect(socket.sent.map(({ id, what }) => [id, what.case])).toEqual([[1, 'listFolder'], [2, 'listMessages']])
  expect(socket.sent[1].what.value.beforeId).toBe(9n)
  reply(1, false, 'folder', { entries: [{ name: 'x' }] })
  reply(2, true, 'messages', { messages: [{ text: 'hi' }], more: true })
  reply(7, true, 'folder', { entries: [{ name: 'nobody asked' }] })
  reply(1, true, 'folder', { entries: [{ name: 'y' }] })
  expect((await folder).entries.map((entry) => entry.name)).toEqual(['x', 'y'])
  expect(await messages).toMatchObject({ entries: [{ text: 'hi' }], more: true })
})

it('accepts a last reply without content', async () => {
  const { client, reply } = setUp()
  const folder = client.request('listFolder', { path: '' })
  reply(1, true, undefined)
  expect(await folder).toEqual({ entries: [], more: false })
})

it('fails a request with the text of the phone, or when it stays silent', async () => {
  const { client, reply } = setUp()
  const refused = expect(client.request('listContacts')).rejects.toThrow('Contacts are off.')
  reply(1, true, 'error', { code: ErrorCode.PERMISSION, message: 'Contacts are off.' })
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

it('keeps notifications up to date, newest first', async () => {
  const { socket, client, receive, reply } = setUp()
  receive('access', READY)
  const loaded = client.watchNotifications()
  client.watchNotifications()
  expect(socket.sent.length).toBe(1)
  receive('notification', note(2, 'changed meanwhile', false))
  reply(1, true, 'notifications', { notifications: [note(2, 'old'), note(1, 'first')] })
  await loaded
  receive('notification', note(3, 'new'))
  const titles = () => client.getSnapshot().notifications.map((n) => n.title)
  expect(titles()).toEqual(['new', 'changed meanwhile', 'first'])
  for (let id = 10; id < 10 + MAX_NOTIFICATIONS; id++) receive('notification', note(id, `n${id}`))
  expect([titles().length, titles().at(-1)]).toEqual([MAX_NOTIFICATIONS, 'n10'])
})

it('forgets notifications when they are turned off, and asks again later', async () => {
  const { socket, client, receive, reply } = setUp()
  const seen = vi.fn()
  client.subscribe(seen)
  expect(client.getSnapshot().access).toBe(null)
  receive('access', READY)
  const loaded = client.watchNotifications()
  reply(1, true, 'notifications', { notifications: [note(1, 'secret')] })
  await loaded
  receive('access', { ...READY, notifications: Access.OFF })
  expect(client.getSnapshot()).toMatchObject({ access: { notifications: Access.OFF }, notifications: [] })
  expect(seen).toHaveBeenCalledTimes(3)
  receive('access', READY)
  client.watchNotifications().catch(() => {})
  expect(socket.sent.length).toBe(2)
  client.close()
})

it('says what to do on the phone', () => {
  expect(accessProblem('Files', Access.READY)).toBe(null)
  expect(accessProblem('Files', Access.OFF)).toBe('Files are off on this phone. Turn on Files in the settings of the app.')
  expect(accessProblem('Contacts', Access.NO_PERMISSION)).toContain('Android does not allow access to contacts yet')
})

it('puts folders first and sorts names like people do', () => {
  const entry = (name, isFolder = false) => ({ name, isFolder })
  const sorted = sortEntries([entry('IMG_10'), entry('b', true), entry('img_9'), entry('A', true)])
  expect(sorted.map((e) => e.name)).toEqual(['A', 'b', 'img_9', 'IMG_10'])
})

it('goes into a folder and back up the trail', () => {
  const root = { name: 'Storages', path: '' }
  const down = enter(enter([root], { name: 'Internal', path: '/s', isFolder: true }), { name: 'DCIM', path: '/s/DCIM' })
  expect(down.map((step) => step.name)).toEqual(['Storages', 'Internal', 'DCIM'])
  expect(enter(down, down[1])).toEqual(down.slice(0, 2))
  expect(enter(down, root)).toEqual([root])
})

it('moves through a menu with the keys', () => {
  expect([menuStep('ArrowDown', 1, 2), menuStep('ArrowUp', 0, 2), menuStep('Home', 1, 2), menuStep('End', 0, 2), menuStep('a', 0, 2)]).toEqual([0, 1, 0, 1, null])
})

it('finds contacts by name, address and number', () => {
  const asha = { name: 'Asha', numbers: ['+91 98-765'], emails: ['a@example.com'] }
  const ben = { name: 'Ben 7', numbers: [], emails: [] }
  const find = (text) => findContacts([asha, ben], text).map((c) => c.name)
  expect([find(' '), find('ASH'), find('example'), find('98765'), find('zz')]).toEqual([['Asha', 'Ben 7'], ['Asha'], ['Asha'], ['Asha'], []])
})
