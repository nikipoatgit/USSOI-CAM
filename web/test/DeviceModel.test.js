import { create, toBinary } from '@bufbuild/protobuf'
import { describe, expect, it } from 'vitest'
import { DeviceModel } from '../src/core/DeviceModel.js'
import { EnvelopeSchema, StreamState_Phase as Phase } from '../src/gen/ussoi/v1/ussoi_pb.js'

describe('DeviceModel', () => {
  it('uses the ICE servers of a repeated greeting', () => {
    const socket = { send() {}, close() {} }
    const model = new DeviceModel({ url: 'ws://x', createSocket: () => socket })
    const hello = (username) => {
      const value = { peerId: 'me', iceServers: [{ urls: ['turn:t'], username, credential: 'c' }] }
      const envelope = create(EnvelopeSchema, { protocolVersion: 3, body: { case: 'serverHello', value } })
      socket.onmessage({ data: toBinary(EnvelopeSchema, envelope) })
    }
    model.start()
    hello('old')
    expect(model.session.iceServers[0].username).toBe('old')
    hello('new')
    expect(model.session.iceServers[0].username).toBe('new')
    model.stop()
  })
  it('gives the session the state of a phone only while it is online', () => {
    const socket = { send() {}, close() {} }
    const model = new DeviceModel({ url: 'ws://x', createSocket: () => socket })
    const hello = (deviceOnline) => {
      const value = { peerId: 'me', deviceOnline, deviceState: { stream: { phase: Phase.OFF } } }
      const envelope = create(EnvelopeSchema, { protocolVersion: 3, body: { case: 'serverHello', value } })
      socket.onmessage({ data: toBinary(EnvelopeSchema, envelope) })
    }
    model.start()
    hello(false)
    expect(model.session.phonePhase).toBe(Phase.UNSPECIFIED)
    hello(true)
    expect(model.session.phonePhase).toBe(Phase.OFF)
    model.stop()
  })
  it('marks a failed command as retried once it is sent again', async () => {
    const model = new DeviceModel({ url: 'ws://x', createSocket: () => ({ send() {}, close() {} }) })
    await model.command('Reading', 'getInfo')
    await model.command('Pausing', 'getInfo')
    await model.command('Reading', 'getInfo')
    expect(model.getView().events.map((event) => [event.command, Boolean(event.retried)])).toEqual([['Reading', true], ['Pausing', false], ['Reading', false]])
  })
})
