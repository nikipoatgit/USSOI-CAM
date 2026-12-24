import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { expect, it } from 'vitest'
import { ShellClient } from '../src/core/ShellClient.js'
import { isFailure, resultText } from '../src/core/adminLogs.js'
import { ShellMessageSchema } from '../src/gen/ussoi/v1/ussoi_pb.js'

function setUp() {
  const socket = { readyState: 0, sent: [], send: (m) => socket.sent.push(fromBinary(ShellMessageSchema, m).payload), close: () => (socket.closed = true) }
  const seen = []
  const client = new ShellClient({
    url: 'ws://x',
    onOpen: () => seen.push('open'),
    onData: (bytes) => seen.push(new TextDecoder().decode(bytes)),
    onEnd: (text) => seen.push(`end: ${text}`),
    createSocket: () => socket,
  })
  const receive = (payload) => {
    const bytes = toBinary(ShellMessageSchema, create(ShellMessageSchema, { payload }))
    socket.onmessage({ data: bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) })
  }
  const open = () => {
    socket.readyState = 1
    socket.onopen()
  }
  return { socket, seen, client, receive, open }
}

it('keeps early input until the socket is open, and splits long input', () => {
  const { socket, client, open } = setUp()
  client.resize(80, 24)
  client.type('é'.repeat(3000))
  expect(socket.sent).toEqual([])
  open()
  expect(socket.sent.map((payload) => payload.case)).toEqual(['size', 'data', 'data'])
  const bytes = socket.sent.slice(1).flatMap((payload) => [...payload.value])
  expect(new TextDecoder().decode(new Uint8Array(bytes))).toBe('é'.repeat(3000))
  expect(client.type('x'.repeat(200_000))).toBe(false)
  expect(socket.sent.length).toBe(3)
})

it('ends once, with a reason', () => {
  const { seen, client, socket, receive, open } = setUp()
  open()
  receive({ case: 'data', value: new TextEncoder().encode('$ ') })
  receive({ case: 'exit', value: { code: 0 } })
  socket.onclose({ code: 1000, reason: 'The connection to the phone was lost.' })
  client.type('x')
  expect(seen).toEqual(['open', '$ ', 'end: The shell has ended.'])
  expect(socket.sent).toEqual([])
})

it('gives the reason of the server, and says nothing when closed here', () => {
  const lost = setUp()
  lost.socket.onclose({ code: 1006, reason: '' })
  expect(lost.seen).toEqual(['end: The connection was lost.'])
  const replaced = setUp()
  replaced.socket.onclose({ code: 4409, reason: 'Another shell was opened on this phone.' })
  expect(replaced.seen).toEqual(['end: Another shell was opened on this phone.'])
  const closed = setUp()
  closed.client.close()
  closed.socket.onclose({ code: 1000, reason: '' })
  expect(closed.seen).toEqual([])
})

it('shows typed lines as sent', () => {
  expect([resultText('sent'), resultText('ok'), resultText(null), resultText('Off.')]).toEqual(['Sent', 'OK', 'No answer', 'Off.'])
  expect(['sent', 'ok', null].map(isFailure)).toEqual([false, false, true])
})
