import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ControlClient, Link } from '../src/core/ControlClient.js'
import { EnvelopeSchema, ErrorCode } from '../src/gen/ussoi/v1/ussoi_pb.js'

class FakeSocket {
  sent = []
  closed = false
  send(bytes) { this.sent.push(fromBinary(EnvelopeSchema, bytes)) }
  close() { this.closed = true }
  receive(envelope) {
    this.onmessage({ data: toBinary(EnvelopeSchema, create(EnvelopeSchema, { protocolVersion: 3, ...envelope })) })
  }
  hello() { this.receive({ body: { case: 'serverHello', value: { peerId: 'me' } } }) }
}

let sockets, client, states, messages
beforeEach(() => {
  vi.useFakeTimers()
  sockets = []
  states = []
  messages = []
  client = new ControlClient({
    url: 'ws://x',
    onMessage: (b) => messages.push(b.case),
    onState: (s) => states.push(s),
    createSocket: () => sockets[sockets.push(new FakeSocket()) - 1],
  })
  client.start()
})
afterEach(() => vi.useRealTimers())

const respond = (requestId, result) => sockets.at(-1).receive({ requestId, body: { case: 'response', value: { result } } })

describe('ControlClient', () => {
  it('is ready only after ServerHello', async () => {
    await expect(client.request('getDeviceInfo')).rejects.toThrow(/Not connected/)
    expect(client.signal('offerSdp', 'x')).toBe(false)
    sockets[0].hello()
    expect(states).toEqual([Link.CONNECTING, Link.READY])
    expect(messages).toEqual(['serverHello'])
  })

  it('matches responses to requests by id', async () => {
    sockets[0].hello()
    const info = client.request('getDeviceInfo')
    const stop = client.request('stopStream')
    const [a, b] = sockets[0].sent
    expect(a.protocolVersion).toBe(3)
    expect(a.requestId).not.toBe(b.requestId)
    respond('unknown', { case: 'ok', value: {} })
    respond(b.requestId, { case: 'error', value: { code: ErrorCode.INVALID_STATE, message: 'nothing to stop' } })
    respond(a.requestId, { case: 'deviceInfo', value: { ramFreeBytes: 5n } })
    await expect(info).resolves.toMatchObject({ ramFreeBytes: 5n })
    await expect(stop).rejects.toMatchObject({ code: ErrorCode.INVALID_STATE, message: 'nothing to stop', requestId: b.requestId })
  })

  it('gives the message of an Ok', async () => {
    sockets[0].hello()
    const start = client.request('startStream')
    respond(sockets[0].sent[0].requestId, { case: 'ok', value: { sealedIceServers: Uint8Array.of(1, 2) } })
    await expect(start).resolves.toMatchObject({ sealedIceServers: Uint8Array.of(1, 2) })
  })

  it('times out after 12 s and treats the link as dead', async () => {
    sockets[0].hello()
    const request = client.request('getDeviceInfo')
    const failed = expect(request).rejects.toMatchObject({ code: ErrorCode.TIMEOUT })
    vi.advanceTimersByTime(11_999)
    expect(client.state).toBe(Link.READY)
    vi.advanceTimersByTime(1)
    await failed
    expect(client.state).toBe(Link.WAITING_RETRY)
    expect(sockets[0].closed).toBe(true)
  })

  it('tests a silent link and reconnects when nothing answers', () => {
    sockets[0].hello()
    vi.advanceTimersByTime(14_000)
    sockets[0].receive({ body: { case: 'telemetry', value: {} } })
    vi.advanceTimersByTime(14_999)
    expect(sockets[0].sent).toEqual([])
    vi.advanceTimersByTime(1)
    expect(sockets[0].sent[0].body.value.command.case).toBe('getDeviceInfo')
    respond(sockets[0].sent[0].requestId, { case: 'error', value: { code: ErrorCode.DEVICE_OFFLINE, message: 'offline' } })
    vi.advanceTimersByTime(15_000)
    expect(client.state).toBe(Link.READY)
    expect(sockets[0].sent.length).toBe(2)
    vi.advanceTimersByTime(12_000)
    expect(client.state).toBe(Link.WAITING_RETRY)
    vi.advanceTimersByTime(1000)
    expect(sockets.length).toBe(2)
  })

  it('rejects open requests on a drop and reconnects with growing, capped delays', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(1)
    sockets[0].hello()
    const request = client.request('getDeviceInfo')
    sockets[0].onclose({ code: 1006 })
    await expect(request).rejects.toThrow(/lost/)
    for (const delay of [500, 1000, 2000, 4000, 8000, 10_000, 10_000]) {
      const before = sockets.length
      vi.advanceTimersByTime(delay - 1)
      expect(sockets.length).toBe(before)
      vi.advanceTimersByTime(1)
      expect(sockets.length).toBe(before + 1)
      sockets.at(-1).onclose({ code: 1006 })
    }
  })

  it('retries when no greeting comes', () => {
    vi.advanceTimersByTime(10_000)
    expect(client.state).toBe(Link.WAITING_RETRY)
  })

  it.each([4401, 4404, 4409, 4426])('does not reconnect after %i', (code) => {
    sockets[0].hello()
    sockets[0].onclose({ code })
    vi.advanceTimersByTime(60_000)
    expect(client.state).toBe(Link.ENDED)
    expect(client.endCode).toBe(code)
    expect(client.endReason).toBeTruthy()
    expect(sockets.length).toBe(1)
  })

  it.each([4408, 1012])('reconnects after %i', (code) => {
    sockets[0].hello()
    sockets[0].onclose({ code })
    vi.advanceTimersByTime(1000)
    expect(sockets.length).toBe(2)
  })

  it('ends on another protocol version and survives garbage', () => {
    sockets[0].onmessage({ data: Uint8Array.of(255, 255, 255) })
    expect(client.state).toBe(Link.CONNECTING)
    sockets[0].receive({ protocolVersion: 4, body: { case: 'serverHello', value: {} } })
    expect(client.state).toBe(Link.ENDED)
    expect(client.endCode).toBe(4426)
  })

  it('takes messages of a phone with an older app', () => {
    sockets[0].hello()
    sockets[0].receive({ protocolVersion: 2, body: { case: 'telemetry', value: {} } })
    expect(client.state).toBe(Link.READY)
    expect(messages).toEqual(['serverHello', 'telemetry'])
  })

  it('can stop while waiting and start again', () => {
    sockets[0].onclose({ code: 1006 })
    client.stop()
    vi.advanceTimersByTime(60_000)
    expect(sockets.length).toBe(1)
    client.start()
    expect(sockets.length).toBe(2)
  })
})
