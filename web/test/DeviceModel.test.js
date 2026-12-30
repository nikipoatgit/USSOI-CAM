import { create, fromBinary, toBinary } from '@bufbuild/protobuf'
import { describe, expect, it } from 'vitest'
import { DeviceModel } from '../src/core/DeviceModel.js'
import { Session } from '../src/core/StreamSession.js'
import { EnvelopeSchema, StreamMode, StreamState_Phase as Phase } from '../src/gen/ussoi/v1/ussoi_pb.js'

describe('DeviceModel', () => {
  it('takes the TURN servers of a repeated greeting without touching the stream', () => {
    const socket = { send() {}, close() {} }
    const model = new DeviceModel({ url: 'ws://x', createSocket: () => socket })
    const hello = (...turnServers) => {
      const value = { peerId: 'me', deviceOnline: true, deviceState: { stream: { phase: Phase.LIVE, ownerPeerId: 'me' } }, turnServers }
      const envelope = create(EnvelopeSchema, { protocolVersion: 3, body: { case: 'serverHello', value } })
      socket.onmessage({ data: toBinary(EnvelopeSchema, envelope) })
    }
    model.start()
    hello({ id: '1', name: 'Office' })
    expect(model.getView().turnServers).toEqual([{ id: '1', name: 'Office' }])
    model.session.start({ mode: StreamMode.WEBRTC, turnSelection: '1' })
    const { attempt } = model.session
    hello({ id: '2', name: 'Home' })
    expect(model.getView().turnServers).toEqual([{ id: '2', name: 'Home' }])
    expect(model.session.attempt).toBe(attempt)
    expect(model.getView().session.state).toBe(Session.REQUESTING)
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
    await model.command('Reading', 'getDeviceInfo')
    await model.command('Pausing', 'getDeviceInfo')
    await model.command('Reading', 'getDeviceInfo')
    expect(model.getView().events.map((event) => [event.command, Boolean(event.retried)])).toEqual([['Reading', true], ['Pausing', false], ['Reading', false]])
  })
  it('shows a view as wanted until the phone reports it, and sends only the newest of fast ones', async () => {
    const requests = []
    const socket = {
      send(data) {
        const { requestId, body } = fromBinary(EnvelopeSchema, data)
        requests.push({ requestId, view: body.value.command.value.view.cameraIds })
      },
      close() {},
    }
    const model = new DeviceModel({ url: 'ws://x', createSocket: () => socket })
    const push = (body, requestId = '') => socket.onmessage({ data: toBinary(EnvelopeSchema, create(EnvelopeSchema, { protocolVersion: 3, requestId, body })) })
    const shows = (phase, ...cameraIds) => push({ case: 'deviceState', value: { stream: { phase, ownerPeerId: 'me', view: { cameraIds } } } })
    const answer = async () => {
      push({ case: 'response', value: { result: { case: 'ok', value: {} } } }, requests.at(-1).requestId)
      for (let i = 0; i < 20; i++) await Promise.resolve()
    }
    model.start()
    push({ case: 'serverHello', value: { peerId: 'me', deviceOnline: true } })
    shows(Phase.LIVE, 'a')
    for (const id of ['b', 'c', 'd']) model.changeView({ cameraIds: [id], layout: 1 })
    await answer()
    shows(Phase.LIVE, 'b')
    expect(model.getView().wantedView.cameraIds).toEqual(['d'])
    await answer()
    expect(model.getView().wantedView.cameraIds).toEqual(['d'])
    shows(Phase.LIVE, 'd')
    expect(model.getView().wantedView).toBeNull()
    expect(requests.map((request) => request.view)).toEqual([['b'], ['d']])
    model.changeView({ cameraIds: ['a'], layout: 1 })
    shows(Phase.OFF)
    expect(model.getView().wantedView).toBeNull()
    model.stop()
  })
})
